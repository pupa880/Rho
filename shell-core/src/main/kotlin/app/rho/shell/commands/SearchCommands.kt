package app.rho.shell.commands

import app.rho.shell.core.CliErrorCode
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.GitIgnoreMatcher
import app.rho.shell.core.ParsedArgs
import app.rho.shell.core.VirtualFs
import app.rho.shell.core.commandSpec
import app.rho.shell.core.splitLinesPreserveEmpty
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import java.util.Locale

private val RG_TYPE_MAP = mapOf(
    "kt" to setOf("kt", "kts"),
    "kotlin" to setOf("kt", "kts"),
    "java" to setOf("java"),
    "py" to setOf("py", "pyi"),
    "js" to setOf("js", "mjs", "cjs", "jsx"),
    "ts" to setOf("ts", "mts", "cts", "tsx"),
    "json" to setOf("json", "jsonl"),
    "yaml" to setOf("yaml", "yml"),
    "toml" to setOf("toml"),
    "xml" to setOf("xml", "xhtml", "svg"),
    "html" to setOf("html", "htm"),
    "css" to setOf("css", "scss"),
    "md" to setOf("md", "markdown"),
    "sh" to setOf("sh", "bash", "zsh"),
    "txt" to setOf("txt", "log"),
    "csv" to setOf("csv", "tsv"),
    "sql" to setOf("sql"),
    "go" to setOf("go"),
    "rust" to setOf("rs"),
    "c" to setOf("c", "h"),
    "cpp" to setOf("cpp", "cc", "cxx", "hpp"),
)

internal fun searchCommands(): List<CommandSpec> = listOf(
    commandSpec(
        name = "rg",
        category = CommandCategory.SEARCH,
        summary = "Modern recursive regex search (alternative to grep)",
        usage = "Usage: rg [-i|-S] [-F] [-w] [-v] [-U] [-l] [-c] [-o] [-n|-N] [-m N] [-r REPL] [--json] [--no-ignore] [--max-depth N] [-A|-B|-C N] [-g GLOB] [-t TYPE] [-e PAT] [PATTERN] [PATH...]",
    ) { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf(
                "h", "help", "i", "ignore-case", "s", "case-sensitive", "S", "smart-case",
                "F", "fixed-strings", "w", "word-regexp", "v", "invert-match",
                "n", "line-number", "N", "no-line-number", "l", "files-with-matches",
                "c", "count", "o", "only-matching", "hidden", "no-ignore", "u",
                "q", "quiet", "I", "no-filename", "H", "with-filename",
                "json", "U", "multiline",
            ),
            valueFlags = setOf("e", "regexp", "m", "max-count", "d", "max-depth", "r", "replace", "A", "B", "C", "g", "glob", "t", "type", "T", "type-not"),
            shortAliases = mapOf(
                "i" to "ignore-case", "s" to "case-sensitive", "S" to "smart-case",
                "F" to "fixed-strings", "w" to "word-regexp", "v" to "invert-match",
                "n" to "line-number", "N" to "no-line-number", "l" to "files-with-matches",
                "c" to "count", "o" to "only-matching", "q" to "quiet", "u" to "no-ignore",
                "I" to "no-filename", "H" to "with-filename", "U" to "multiline",
                "e" to "regexp", "m" to "max-count", "d" to "max-depth", "r" to "replace",
                "g" to "glob", "t" to "type", "T" to "type-not",
            ),
        ).getOrElse { return@commandSpec CommandResult.err("rg: ${it.message}") }

        val patterns = parsed.all("regexp").toMutableList()
        val paths: List<String> = if (patterns.isEmpty()) {
            val first = parsed.positionals.firstOrNull()
                ?: return@commandSpec CommandResult.err("rg: missing search pattern")
            patterns.add(first)
            parsed.positionals.drop(1)
        } else {
            parsed.positionals
        }

        val ignoreCase = when {
            parsed.has("ignore-case") -> true
            parsed.has("case-sensitive") -> false
            parsed.has("smart-case") -> patterns.all { pat -> pat.none { it.isUpperCase() } }
            else -> false
        }
        val fixed = parsed.has("fixed-strings")
        val word = parsed.has("word-regexp")
        val invert = parsed.has("invert-match")
        val filesOnly = parsed.has("files-with-matches")
        val countOnly = parsed.has("count")
        val onlyMatching = parsed.has("only-matching")
        val quiet = parsed.has("quiet")
        val jsonMode = parsed.has("json")
        val multiline = parsed.has("multiline")
        val replaceStr = parsed.string("replace")
        val includeHidden = parsed.has("hidden")
        val useGitIgnore = !parsed.has("no-ignore")
        val gitIgnore = if (useGitIgnore) GitIgnoreMatcher(ctx.fs) else null
        val maxDepth = parsed.int("max-depth", default = Int.MAX_VALUE, min = 1).getOrElse { Int.MAX_VALUE }
        val maxCount = parsed.string("max-count")?.toIntOrNull()?.coerceAtLeast(1)
        val ctxAll = parsed.int("C", default = 0, min = 0, max = 50).getOrElse { 0 }
        val beforeCtx = parsed.int("B", default = ctxAll, min = 0, max = 50).getOrElse { ctxAll }
        val afterCtx = parsed.int("A", default = ctxAll, min = 0, max = 50).getOrElse { ctxAll }

        val rxOpts = buildSet {
            if (ignoreCase) add(RegexOption.IGNORE_CASE)
            if (multiline) { add(RegexOption.MULTILINE); add(RegexOption.DOT_MATCHES_ALL) }
        }
        val regexes = patterns.map { p ->
            val base = if (fixed) Regex.escape(p) else p
            val full = if (word) "\\b(?:$base)\\b" else base
            runCatching { Regex(full, rxOpts) }.getOrElse {
                return@commandSpec CommandResult.err("rg: invalid regex '$p': ${it.message}")
            }
        }

        val includeGlobs = ArrayList<Regex>()
        val excludeGlobs = ArrayList<Regex>()
        for (g in parsed.all("glob")) {
            if (g.startsWith("!")) excludeGlobs.add(VirtualFs.globToRegex(g.substring(1), ignoreCase = true))
            else includeGlobs.add(VirtualFs.globToRegex(g, ignoreCase = true))
        }
        val includeExts = parsed.all("type").flatMap { RG_TYPE_MAP[it.lowercase(Locale.ROOT)] ?: setOf(it.lowercase(Locale.ROOT)) }.toSet()
        val excludeExts = parsed.all("type-not").flatMap { RG_TYPE_MAP[it.lowercase(Locale.ROOT)] ?: setOf(it.lowercase(Locale.ROOT)) }.toSet()

        fun applyReplace(line: String): String {
            val repl = replaceStr ?: return line
            var result = line
            for (rx in regexes) result = rx.replace(result) { m -> expandRgReplace(repl, m) }
            return result
        }

        fun matchText(
            label: String?,
            text: String,
            showFilename: Boolean,
            showLineNum: Boolean,
            out: StringBuilder,
        ): Int {
            if (multiline && !invert) {
                var hits = 0
                for (rx in regexes) {
                    for (m in rx.findAll(text)) {
                        if (maxCount != null && hits >= maxCount) break
                        hits++
                        if (quiet) return hits
                        val lineNo = text.substring(0, m.range.first).count { it == '\n' } + 1
                        if (filesOnly) { if (label != null) out.appendLine(label); return hits }
                        if (jsonMode) {
                            out.appendLine(buildJsonObject {
                                put("type", JsonPrimitive("match"))
                                put("path", JsonPrimitive(label.orEmpty()))
                                put("line_number", JsonPrimitive(lineNo))
                                put("text", JsonPrimitive(m.value))
                            }.toString())
                        } else if (!countOnly) {
                            val rendered = if (replaceStr != null) expandRgReplace(replaceStr, m) else m.value
                            out.appendLine("${buildPrefix(label, lineNo, showFilename, showLineNum, ':')}$rendered")
                        }
                    }
                }
                if (countOnly && hits > 0) out.appendLine(if (showFilename && label != null) "$label:$hits" else "$hits")
                return hits
            }

            val lines = splitLinesPreserveEmpty(text)
            val matched = LinkedHashSet<Int>()
            val onlyOut = ArrayList<String>()
            var count = 0

            for (idx in lines.indices) {
                if (maxCount != null && count >= maxCount) break
                val line = lines[idx]
                val hit = regexes.any { it.containsMatchIn(line) }
                if (if (invert) !hit else hit) {
                    count++
                    matched.add(idx)
                    if (onlyMatching && !invert) {
                        for (rx in regexes) {
                            for (m in rx.findAll(line)) {
                                val pref = buildPrefix(label, idx + 1, showFilename, showLineNum, ':')
                                val v = if (replaceStr != null) expandRgReplace(replaceStr, m) else m.value
                                onlyOut.add("$pref$v")
                            }
                        }
                    }
                }
            }
            if (count == 0) return 0
            if (quiet) return count
            if (filesOnly) {
                if (label != null) out.appendLine(label)
                return count
            }
            if (jsonMode) {
                for (idx in matched.sorted()) {
                    out.appendLine(buildJsonObject {
                        put("type", JsonPrimitive("match"))
                        put("path", JsonPrimitive(label.orEmpty()))
                        put("line_number", JsonPrimitive(idx + 1))
                        put("text", JsonPrimitive(applyReplace(lines[idx])))
                    }.toString())
                }
                return count
            }
            if (countOnly) {
                out.appendLine(if (showFilename && label != null) "$label:$count" else "$count")
                return count
            }
            if (onlyMatching && !invert) {
                onlyOut.forEach { out.appendLine(it) }
                return count
            }
            val displayIndices = LinkedHashSet<Int>()
            for (mi in matched) {
                for (k in (mi - beforeCtx).coerceAtLeast(0)..(mi + afterCtx).coerceAtMost(lines.lastIndex)) {
                    displayIndices.add(k)
                }
            }
            var prev = -2
            for (idx in displayIndices.sorted()) {
                if ((beforeCtx > 0 || afterCtx > 0) && prev >= 0 && idx > prev + 1) out.appendLine("--")
                val sep = if (idx in matched) ':' else '-'
                val content = if (idx in matched) applyReplace(lines[idx]) else lines[idx]
                out.appendLine("${buildPrefix(label, idx + 1, showFilename, showLineNum, sep)}$content")
                prev = idx
            }
            return count
        }

        val out = StringBuilder()
        var totalMatches = 0

        if (paths.isEmpty() && ctx.stdin.isNotEmpty()) {
            val showNum = parsed.has("line-number") && !parsed.has("no-line-number")
            totalMatches += matchText(null, ctx.stdin, showFilename = false, showLineNum = showNum, out = out)
        } else {
            val targets = paths.ifEmpty { listOf(".") }
            val cwdFile = ctx.fs.resolve(".", ctx.cwd)
            val collected = ArrayList<Pair<String?, String?>>()
            for (t in targets) {
                if (t == "-") {
                    collected.add(null to null)
                    continue
                }
                val resolved = ctx.fs.resolve(t, ctx.cwd)
                if (!resolved.exists()) {
                    return@commandSpec CommandResult.err("rg: '$t': No such file or directory", CliErrorCode.NOT_FOUND, 2)
                }
                if (resolved.isFile) {
                    val rel = runCatching { resolved.relativeTo(cwdFile).path.replace(File.separatorChar, '/') }.getOrNull() ?: ctx.fs.toRelativePath(resolved)
                    collected.add(rel to rel)
                } else {
                    fun walk(dir: File, depth: Int) {
                        if (depth > maxDepth) return
                        dir.listFiles().orEmpty()
                            .filter { includeHidden || !it.name.startsWith('.') }
                            .sortedBy { it.name.lowercase(Locale.ROOT) }
                            .forEach { child ->
                                if (child.name == ".git" && useGitIgnore) return@forEach
                                if (gitIgnore != null && gitIgnore.isIgnored(child, child.isDirectory)) return@forEach
                                if (child.isDirectory) {
                                    walk(child, depth + 1)
                                } else {
                                    val rel = runCatching { child.relativeTo(cwdFile).path.replace(File.separatorChar, '/') }
                                        .getOrNull()?.takeIf { it.isNotEmpty() } ?: ctx.fs.toRelativePath(child)
                                    val ext = child.extension.lowercase(Locale.ROOT)
                                    if (includeExts.isNotEmpty() && ext !in includeExts) return@forEach
                                    if (excludeExts.isNotEmpty() && ext in excludeExts) return@forEach
                                    if (includeGlobs.isNotEmpty() && includeGlobs.none { it.matches(child.name) || it.matches(rel) }) return@forEach
                                    if (excludeGlobs.any { it.matches(child.name) || it.matches(rel) }) return@forEach
                                    collected.add(rel to rel)
                                }
                            }
                    }
                    walk(resolved, 1)
                }
            }

            val showFilename = when {
                parsed.has("with-filename") -> true
                parsed.has("no-filename") -> false
                else -> collected.size > 1 || targets.any { it != "-" && ctx.fs.resolve(it, ctx.cwd).isDirectory }
            }
            val showLineNum = !parsed.has("no-line-number")

            for ((label, relPath) in collected) {
                if (quiet && totalMatches > 0) break
                val text = if (relPath == null) {
                    ctx.stdin
                } else {
                    val file = ctx.fs.resolve(relPath, ctx.cwd)
                    if (file.length() > ctx.config.maxFileBytes) continue
                    val bytes = runCatching { file.readBytes() }.getOrNull() ?: continue
                    if (VirtualFs.isLikelyBinary(bytes)) continue
                    runCatching { VirtualFs.decodeUtf8OrThrow(bytes, relPath) }.getOrNull() ?: continue
                }
                totalMatches += matchText(label, text, showFilename, showLineNum, out)
            }
        }

        CommandResult(
            stdout = if (quiet) "" else out.toString(),
            exitCode = if (totalMatches > 0) 0 else 1,
        )
    },
)

private fun buildPrefix(label: String?, lineNum: Int, showFile: Boolean, showNum: Boolean, sep: Char): String = buildString {
    if (showFile && label != null) { append(label); append(sep) }
    if (showNum) { append(lineNum); append(sep) }
}

private fun expandRgReplace(template: String, match: MatchResult): String {
    val sb = StringBuilder(template.length)
    var i = 0
    while (i < template.length) {
        if (template[i] == '$' && i + 1 < template.length) {
            val next = template[i + 1]
            if (next.isDigit()) {
                sb.append(match.groupValues.getOrNull(next - '0').orEmpty())
                i += 2; continue
            }
            if (next == '$') { sb.append('$'); i += 2; continue }
        }
        sb.append(template[i++])
    }
    return sb.toString()
}
