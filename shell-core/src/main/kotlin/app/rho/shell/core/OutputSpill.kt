package app.rho.shell.core

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Configuration for automatic spill-to-file when final shell output exceeds [ShellConfig.maxOutputChars].
 */
data class OutputSpillConfig(
    val enabled: Boolean = true,
    val dirName: String = ".tmp",
    val maxFiles: Int = 20,
    val maxTotalBytes: Long = 20L * 1024L * 1024L,
    val headRatio: Double = 0.7,
)

internal data class SpillOutcome(
    val text: String,
    val truncated: Boolean,
    val spilledPath: String?,
)

internal object OutputSpill {
    private val seq = AtomicInteger(0)

    fun processStdout(
        text: String,
        maxChars: Int,
        fs: VirtualFs,
        config: OutputSpillConfig,
        sourceFileRelPath: String?,
        nowMs: Long,
    ): SpillOutcome {
        if (text.length <= maxChars) return SpillOutcome(text, truncated = false, spilledPath = null)

        val headBudget = (maxChars * config.headRatio.coerceIn(0.2, 0.95)).toInt()
        val tailBudget = (maxChars - headBudget).coerceAtLeast(0)

        val headEnd = snapHeadEnd(text, headBudget)
        val tailStart = if (tailBudget > 0) snapTailStart(text, tailBudget, minIndex = headEnd) else text.length

        val head = text.substring(0, headEnd)
        val tail = if (tailStart < text.length) text.substring(tailStart) else ""

        val totalChars = text.length
        val totalLines = countLines(text)
        val headLines = countLines(head)
        val omittedChars = (tailStart - headEnd).coerceAtLeast(0)
        val tailStartLine = if (tail.isEmpty()) totalLines + 1 else (totalLines - countLines(tail) + 1).coerceAtLeast(headLines + 1)
        val singleLineHuge = totalLines <= 2

        val savedPath: String?
        val referencePath: String?
        var spillNote: String? = null

        if (sourceFileRelPath != null) {
            savedPath = null
            referencePath = "/" + sourceFileRelPath.trimStart('/')
        } else if (config.enabled) {
            val written = runCatching { writeAndPrune(text, fs, config, nowMs) }
            if (written.isSuccess) {
                savedPath = written.getOrNull()
                referencePath = savedPath
            } else {
                savedPath = null
                referencePath = null
                spillNote = "spill failed: ${written.exceptionOrNull()?.message ?: "write error"}"
            }
        } else {
            savedPath = null
            referencePath = null
        }

        val looksLikeJson = text.trimStart().let { it.startsWith('{') || it.startsWith('[') }
        val notice = buildString {
            append("\n\n... [output truncated: showing ")
            append(head.length + tail.length)
            append(" / ")
            append(totalChars)
            append(" chars (omitted ")
            append(omittedChars)
            append(" chars")
            if (!singleLineHuge && tailStartLine > headLines + 1) {
                append(", lines ")
                append(headLines + 1)
                append("..")
                append(tailStartLine - 1)
            }
            append(")")
            if (referencePath != null) {
                val originLabel = if (savedPath != null) "Full output saved to" else "Source file:"
                append(". ")
                append(originLabel)
                append(" ")
                append(referencePath)
                append(". Inspect with: ")
                val hints = buildList {
                    if (singleLineHuge) {
                        if (looksLikeJson) add("jq '.' $referencePath")
                        add("tail -c +${head.length + 1} $referencePath")
                    } else {
                        val nextEnd = minOf(headLines + 200, totalLines)
                        add("bat -r ${headLines + 1}:$nextEnd $referencePath")
                        add("tail -n +${headLines + 1} $referencePath")
                        add("rg <pattern> $referencePath")
                        if (looksLikeJson) add("jq '.' $referencePath")
                    }
                }
                append(hints.joinToString(" | "))
            } else if (spillNote != null) {
                append(". (")
                append(spillNote)
                append(")")
            }
            append("]")
            if (tail.isNotEmpty()) append("\n\n") else append('\n')
        }

        return SpillOutcome(
            text = head + notice + tail,
            truncated = true,
            spilledPath = savedPath,
        )
    }

    /**
     * Truncates stderr with a separate budget, prioritizing the tail (latest error/summary lines).
     */
    fun processStderr(text: String, maxChars: Int): Pair<String, Boolean> {
        if (text.length <= maxChars) return text to false
        val tailStart = snapTailStart(text, maxChars, minIndex = 0)
        val tail = text.substring(tailStart)
        val omitted = tailStart
        val prefix = "... [stderr truncated: omitted earlier $omitted chars; showing last ${tail.length} / ${text.length} chars]\n"
        return (prefix + tail) to true
    }

    private fun writeAndPrune(
        text: String,
        fs: VirtualFs,
        config: OutputSpillConfig,
        nowMs: Long,
    ): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size.toLong() > fs.maxFileBytes) {
            throw IllegalStateException("exceeds maxFileBytes (${VirtualFs.formatHumanSize(fs.maxFileBytes)})")
        }
        val dirName = config.dirName.trim('/').ifBlank { ".tmp" }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
        val id = (seq.incrementAndGet() and 0xFFFF).toString().padStart(2, '0')
        val relPath = "$dirName/out_${ts}_$id.txt"
        fs.writeBytes(relPath, bytes, cwdRelative = "", append = false)
        pruneSpillDir(fs.resolve(dirName, ""), config.maxFiles, config.maxTotalBytes)
        return "/$relPath"
    }

    private fun pruneSpillDir(dir: File, maxFiles: Int, maxTotalBytes: Long) {
        if (!dir.isDirectory) return
        val files = dir.listFiles().orEmpty()
            .filter { it.isFile && it.name.startsWith("out_") && it.name.endsWith(".txt") }
            .sortedBy { it.lastModified() }
            .toMutableList()

        var totalBytes = files.sumOf { it.length() }
        while (files.isNotEmpty() && (files.size > maxFiles.coerceAtLeast(1) || totalBytes > maxTotalBytes.coerceAtLeast(0L))) {
            val oldest = files.removeAt(0)
            totalBytes -= oldest.length()
            oldest.delete()
        }
    }

    private fun snapHeadEnd(text: String, budget: Int): Int {
        val clamped = budget.coerceIn(0, text.length)
        if (clamped >= text.length) return text.length
        val minSnap = (clamped * 0.8).toInt()
        val nl = text.lastIndexOf('\n', startIndex = clamped - 1)
        return if (nl >= minSnap) nl + 1 else clamped
    }

    private fun snapTailStart(text: String, budget: Int, minIndex: Int): Int {
        val raw = (text.length - budget).coerceAtLeast(minIndex)
        if (raw <= minIndex || raw >= text.length) return raw
        val maxSnap = (raw + budget * 0.2).toInt().coerceAtMost(text.length)
        val nl = text.indexOf('\n', startIndex = raw)
        return if (nl in raw until maxSnap) nl + 1 else raw
    }

    private fun countLines(s: String): Int {
        if (s.isEmpty()) return 0
        var n = 0
        for (ch in s) if (ch == '\n') n++
        if (!s.endsWith('\n')) n++
        return n
    }
}
