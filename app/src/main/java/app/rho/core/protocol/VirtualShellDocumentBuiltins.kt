package app.rho.core.protocol

import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/**
 * Document and archive built-ins for Rho's session workspace:
 * - `pdfinfo`: inspect PDF page count and metadata
 * - `pdftotext`: paginated UTF-8 text extraction with explicit recovery hints
 * - `pdf2img`: render PDF pages to workspace PNG files
 * - `unzip`: list (`-l`), print single entry (`-p`), or extract (`-d`) ZIP/DOCX/XLSX archives
 */
internal object VirtualShellDocumentBuiltins {

    private val NAMES = setOf("pdfinfo", "pdftotext", "pdf2img", "unzip")

    fun isBuiltin(name: String): Boolean = name in NAMES

    fun execute(
        name: String,
        args: List<String>,
        workspace: ShellWorkspaceContext,
    ): ShellStepResult = try {
        when (name) {
            "pdfinfo" -> execPdfInfo(args, workspace)
            "pdftotext" -> execPdfToText(args, workspace)
            "pdf2img" -> execPdf2Img(args, workspace)
            "unzip" -> execUnzip(args, workspace)
            else -> VirtualShellBuiltins.err("Unknown document command `$name`.")
        }
    } catch (e: SecurityException) {
        VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.PERMISSION_DENIED, "$name: ${e.message ?: "Access denied."}")
    } catch (e: NoSuchFileException) {
        VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.NOT_FOUND, "$name: ${e.reason ?: e.message ?: "File not found."}")
    } catch (e: IllegalArgumentException) {
        VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.INVALID_ARGS, "$name: ${e.message ?: "Invalid arguments."}")
    } catch (e: IllegalStateException) {
        VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.INVALID_ARGS, "$name: ${e.message ?: "Limit exceeded."}")
    } catch (e: Exception) {
        VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.UPSTREAM_ERROR, "$name: ${e.message ?: e.javaClass.simpleName}")
    }

    private fun execPdfInfo(args: List<String>, workspace: ShellWorkspaceContext): ShellStepResult {
        if (isCliHelpInvocation(args)) {
            return ShellStepResult(
                stdout = "Usage: pdfinfo <file.pdf>\nShow PDF page count, file size, and document metadata.\n",
                exitCode = 0,
            )
        }
        val driver = workspace.pdfDriver
            ?: return VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.UPSTREAM_ERROR, "pdfinfo: PDF runtime is not available.")
        val targetPath = args.firstOrNull { !it.startsWith("-") }
            ?: return VirtualShellBuiltins.err("pdfinfo: missing PDF file path.")
        val file = workspace.fs.resolve(targetPath, workspace.cwdRelative)
        if (!file.isFile) {
            return VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.NOT_FOUND, "pdfinfo: file not found: `$targetPath`.")
        }
        val info = driver.getInfo(file)
        val rel = workspace.fs.toRelativePath(file)
        val sb = StringBuilder()
        sb.appendLine("File: $rel")
        sb.appendLine("Pages: ${info.pageCount}")
        sb.appendLine("Size: ${WorkspaceFs.formatHumanSize(info.fileSizeBytes)} (${info.fileSizeBytes} bytes)")
        info.title?.let { sb.appendLine("Title: $it") }
        info.author?.let { sb.appendLine("Author: $it") }
        info.subject?.let { sb.appendLine("Subject: $it") }
        info.creator?.let { sb.appendLine("Creator: $it") }
        return ShellStepResult(stdout = sb.toString(), exitCode = 0)
    }

    private fun execPdfToText(args: List<String>, workspace: ShellWorkspaceContext): ShellStepResult {
        if (isCliHelpInvocation(args)) {
            return ShellStepResult(
                stdout = "Usage: pdftotext <file.pdf> [--pages 1-5] [--offset N] [--limit N]\n" +
                    "Extract UTF-8 text per page with default 4000-char slicing (max 12000).\n",
                exitCode = 0,
            )
        }
        val driver = workspace.pdfDriver
            ?: return VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.UPSTREAM_ERROR, "pdftotext: PDF runtime is not available.")
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("pages", "offset", "limit", "f", "l"),
            shortAliases = mapOf("p" to "pages", "o" to "offset", "n" to "limit"),
        ).getOrElse { return VirtualShellBuiltins.err("pdftotext: ${it.message}") }
        if (parsed.wantsHelp) {
            return execPdfToText(listOf("-h"), workspace)
        }
        val targetPath = parsed.positionals.firstOrNull()
            ?: return VirtualShellBuiltins.err("pdftotext: missing PDF file path.")
        val file = workspace.fs.resolve(targetPath, workspace.cwdRelative)
        if (!file.isFile) {
            return VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.NOT_FOUND, "pdftotext: file not found: `$targetPath`.")
        }
        val info = driver.getInfo(file)
        if (info.pageCount <= 0) {
            return ShellStepResult(stdout = "(PDF contains 0 pages)\n", exitCode = 0)
        }

        val (startPage, endPage) = resolvePageRange(
            pagesSpec = parsed.stringFlag("pages"),
            firstFlag = parsed.stringFlag("f"),
            lastFlag = parsed.stringFlag("l"),
            totalPages = info.pageCount,
        ).getOrElse { return VirtualShellBuiltins.err("pdftotext: ${it.message}") }

        val offset = parsed.intFlag("offset", default = 0, min = 0).getOrElse {
            return VirtualShellBuiltins.err("pdftotext: ${it.message}")
        }
        val limit = parsed.intFlag("limit", default = DEFAULT_PDF_TEXT_LIMIT, min = 200, max = MAX_PDF_TEXT_LIMIT).getOrElse {
            return VirtualShellBuiltins.err("pdftotext: ${it.message}")
        }

        val pageTexts = driver.extractText(file, startPage, endPage)
        val combined = buildString {
            for ((pageNum, text) in pageTexts) {
                if (isNotEmpty()) append("\n\n")
                append("--- Page ").append(pageNum).append(" / ").append(info.pageCount).appendLine(" ---")
                if (text.isBlank()) {
                    append("(no extractable text on this page; may be scanned/image-only)")
                } else {
                    append(text)
                }
            }
        }

        val totalChars = combined.length
        val rel = workspace.fs.toRelativePath(file)
        if (offset >= totalChars) {
            return ShellStepResult(
                stdout = "[End of extracted text for $rel pages $startPage-$endPage (totalChars=$totalChars).]\n",
                exitCode = 0,
            )
        }

        val end = minOf(offset + limit, totalChars)
        val slice = combined.substring(offset, end)
        val hasMore = end < totalChars
        val out = buildString {
            append(slice)
            if (!slice.endsWith('\n')) append('\n')
            if (hasMore) {
                appendLine()
                append(
                    "[Truncated at offset=$offset..$end of $totalChars chars (pages $startPage-$endPage/${info.pageCount}). " +
                        "Continue with `pdftotext \"$rel\" --pages $startPage-$endPage --offset $end --limit $limit`.]",
                )
                append('\n')
            } else if (endPage < info.pageCount) {
                appendLine()
                append(
                    "[Showing pages $startPage-$endPage of ${info.pageCount}. " +
                        "Read next pages with `pdftotext \"$rel\" --pages ${endPage + 1}-${minOf(endPage + 10, info.pageCount)}`.]",
                )
                append('\n')
            }
        }
        return ShellStepResult(stdout = out, exitCode = 0)
    }

    private fun execPdf2Img(args: List<String>, workspace: ShellWorkspaceContext): ShellStepResult {
        if (isCliHelpInvocation(args)) {
            return ShellStepResult(
                stdout = "Usage: pdf2img <file.pdf> [--pages 1 | 1-3 | 1,3,5] [--dpi 150] [--out-dir pdf_pages]\n" +
                    "Render up to 10 PDF pages into PNG images inside the workspace.\n",
                exitCode = 0,
            )
        }
        val driver = workspace.pdfDriver
            ?: return VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.UPSTREAM_ERROR, "pdf2img: PDF runtime is not available.")
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("pages", "dpi", "out-dir", "out"),
            shortAliases = mapOf("p" to "pages", "d" to "dpi", "o" to "out-dir"),
        ).getOrElse { return VirtualShellBuiltins.err("pdf2img: ${it.message}") }
        if (parsed.wantsHelp) return execPdf2Img(listOf("-h"), workspace)

        val targetPath = parsed.positionals.firstOrNull()
            ?: return VirtualShellBuiltins.err("pdf2img: missing PDF file path.")
        val file = workspace.fs.resolve(targetPath, workspace.cwdRelative)
        if (!file.isFile) {
            return VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.NOT_FOUND, "pdf2img: file not found: `$targetPath`.")
        }
        val info = driver.getInfo(file)
        if (info.pageCount <= 0) {
            return ShellStepResult(stdout = "(PDF contains 0 pages)\n", exitCode = 0)
        }

        val pages = parsePageList(parsed.stringFlag("pages") ?: "1", info.pageCount, maxPages = MAX_PDF_RENDER_PAGES)
            .getOrElse { return VirtualShellBuiltins.err("pdf2img: ${it.message}") }
        val dpi = parsed.intFlag("dpi", default = 150, min = 72, max = 300).getOrElse {
            return VirtualShellBuiltins.err("pdf2img: ${it.message}")
        }
        val outDirRaw = parsed.stringFlag("out-dir", "out") ?: "pdf_pages"
        val outDirFile = workspace.fs.resolve(outDirRaw, workspace.cwdRelative)
        val outDirRel = workspace.fs.toRelativePath(outDirFile)
        val prefix = file.nameWithoutExtension
            .replace(Regex("""[^a-zA-Z0-9._-]"""), "_")
            .take(40)
            .ifBlank { "page" }

        val rendered = driver.renderPagesToImages(
            pdfFile = file,
            pages = pages,
            dpi = dpi,
            workspaceFs = workspace.fs,
            outputDirRelative = outDirRel,
            filePrefix = prefix,
        )
        val sb = StringBuilder()
        sb.appendLine("Rendered ${rendered.size} page(s) from ${workspace.fs.toRelativePath(file)} (${info.pageCount} pages total):")
        for (item in rendered) {
            sb.appendLine("- page ${item.pageNumber}: ${item.relativePath} (${item.width}x${item.height}, ${WorkspaceFs.formatHumanSize(item.byteSize)})")
        }
        return ShellStepResult(stdout = sb.toString(), exitCode = 0)
    }

    private fun execUnzip(args: List<String>, workspace: ShellWorkspaceContext): ShellStepResult {
        if (isCliHelpInvocation(args)) {
            return ShellStepResult(
                stdout = "Usage:\n" +
                    "  unzip -l <archive>               List archive entries\n" +
                    "  unzip -p <archive> <entry>       Print a UTF-8 text entry to stdout\n" +
                    "  unzip <archive> [-d <dir>]       Extract entries into workspace directory\n",
                exitCode = 0,
            )
        }
        var listOnly = false
        var pipeEntry = false
        var destDir: String? = null
        val positionals = ArrayList<String>()
        var i = 0
        while (i < args.size) {
            when (val a = args[i]) {
                "-l" -> listOnly = true
                "-p" -> pipeEntry = true
                "-o", "-q" -> Unit
                "-d" -> destDir = args.getOrNull(++i) ?: return VirtualShellBuiltins.err("unzip: -d requires a directory.")
                else -> if (a.startsWith("-") && a != "--") {
                    return VirtualShellBuiltins.err("unzip: unsupported flag `$a`.")
                } else if (a != "--") {
                    positionals.add(a)
                }
            }
            i++
        }
        val archivePath = positionals.firstOrNull()
            ?: return VirtualShellBuiltins.err("unzip: missing archive file path.")
        val archiveFile = workspace.fs.resolve(archivePath, workspace.cwdRelative)
        if (!archiveFile.isFile) {
            return VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.NOT_FOUND, "unzip: file not found: `$archivePath`.")
        }

        if (listOnly) {
            val sb = StringBuilder()
            var count = 0
            var totalBytes = 0L
            ZipInputStream(archiveFile.inputStream().buffered()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val size = entry.size.coerceAtLeast(0L)
                    if (!entry.isDirectory) {
                        count++
                        totalBytes += size
                    }
                    sb.appendLine("${size.toString().padStart(10)}  ${entry.name}")
                    zis.closeEntry()
                }
            }
            sb.appendLine("Total: $count file(s), ${WorkspaceFs.formatHumanSize(totalBytes)}")
            return ShellStepResult(stdout = sb.toString(), exitCode = 0)
        }

        if (pipeEntry) {
            val entryName = positionals.getOrNull(1)
                ?: return VirtualShellBuiltins.err("unzip -p: specify an entry name to extract.")
            ZipInputStream(archiveFile.inputStream().buffered()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (!entry.isDirectory && entry.name == entryName) {
                        val bytes = readCapped(zis, MAX_UNZIP_ENTRY_BYTES)
                        val text = WorkspaceFs.decodeUtf8OrThrow(bytes, entryName)
                        return ShellStepResult(stdout = text, exitCode = 0)
                    }
                    zis.closeEntry()
                }
            }
            return VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.NOT_FOUND, "unzip: entry not found: `$entryName`.")
        }

        val targetBaseRel = if (destDir != null) {
            workspace.fs.toRelativePath(workspace.fs.mkdir(destDir, workspace.cwdRelative, parents = true))
        } else {
            workspace.cwdRelative
        }
        val filterNames = positionals.drop(1).toSet()
        var extractedCount = 0
        var extractedBytes = 0L
        ZipInputStream(archiveFile.inputStream().buffered()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val normalized = normalizeZipEntryName(entry.name)
                if (normalized == null || (filterNames.isNotEmpty() && entry.name !in filterNames && normalized !in filterNames)) {
                    zis.closeEntry()
                    continue
                }
                if (entry.isDirectory) {
                    workspace.fs.mkdir(normalized, targetBaseRel, parents = true)
                    zis.closeEntry()
                    continue
                }
                if (extractedCount >= MAX_UNZIP_FILES) {
                    throw IllegalStateException("Archive exceeds max extractable files ($MAX_UNZIP_FILES).")
                }
                val bytes = readCapped(zis, minOf(MAX_UNZIP_ENTRY_BYTES, MAX_UNZIP_TOTAL_BYTES - extractedBytes))
                extractedBytes += bytes.size
                if (extractedBytes > MAX_UNZIP_TOTAL_BYTES) {
                    throw IllegalStateException("Archive exceeds max extracted size (${WorkspaceFs.formatHumanSize(MAX_UNZIP_TOTAL_BYTES)}).")
                }
                workspace.fs.writeBytes(normalized, bytes, targetBaseRel)
                extractedCount++
                zis.closeEntry()
            }
        }
        val destLabel = targetBaseRel.ifEmpty { "/" }
        return ShellStepResult(
            stdout = "Extracted $extractedCount file(s) (${WorkspaceFs.formatHumanSize(extractedBytes)}) into $destLabel\n",
            exitCode = 0,
        )
    }

    private fun resolvePageRange(
        pagesSpec: String?,
        firstFlag: String?,
        lastFlag: String?,
        totalPages: Int,
    ): Result<Pair<Int, Int>> = runCatching {
        if (!pagesSpec.isNullOrBlank()) {
            val cleaned = pagesSpec.trim()
            val dash = cleaned.indexOf('-')
            if (dash < 0) {
                val p = cleaned.toIntOrNull()?.takeIf { it in 1..totalPages }
                    ?: throw IllegalArgumentException("invalid page `$pagesSpec` (valid 1..$totalPages).")
                return@runCatching p to p
            }
            val start = cleaned.substring(0, dash).ifBlank { "1" }.toIntOrNull()?.takeIf { it >= 1 }
                ?: throw IllegalArgumentException("invalid start page in `$pagesSpec`.")
            val end = cleaned.substring(dash + 1).ifBlank { totalPages.toString() }.toIntOrNull()?.takeIf { it >= start }
                ?: throw IllegalArgumentException("invalid end page in `$pagesSpec`.")
            return@runCatching start.coerceAtMost(totalPages) to end.coerceAtMost(totalPages)
        }
        val start = firstFlag?.toIntOrNull()?.coerceIn(1, totalPages) ?: 1
        val end = lastFlag?.toIntOrNull()?.coerceIn(start, totalPages) ?: minOf(start + DEFAULT_PDF_PAGE_WINDOW - 1, totalPages)
        start to end
    }

    private fun parsePageList(spec: String, totalPages: Int, maxPages: Int): Result<List<Int>> = runCatching {
        val pages = LinkedHashSet<Int>()
        for (part in spec.split(',')) {
            val trimmed = part.trim()
            if (trimmed.isEmpty()) continue
            val dash = trimmed.indexOf('-')
            if (dash < 0) {
                val p = trimmed.toIntOrNull()?.takeIf { it in 1..totalPages }
                    ?: throw IllegalArgumentException("invalid page `$trimmed` (valid 1..$totalPages).")
                pages.add(p)
            } else {
                val start = trimmed.substring(0, dash).toIntOrNull()?.takeIf { it in 1..totalPages }
                    ?: throw IllegalArgumentException("invalid page range `$trimmed`.")
                val end = trimmed.substring(dash + 1).toIntOrNull()?.takeIf { it in start..totalPages }
                    ?: throw IllegalArgumentException("invalid page range `$trimmed`.")
                for (p in start..end) {
                    pages.add(p)
                    if (pages.size > maxPages) {
                        throw IllegalArgumentException("at most $maxPages pages can be rendered per call.")
                    }
                }
            }
            if (pages.size > maxPages) {
                throw IllegalArgumentException("at most $maxPages pages can be rendered per call.")
            }
        }
        if (pages.isEmpty()) throw IllegalArgumentException("no valid page numbers specified.")
        pages.toList()
    }

    private fun normalizeZipEntryName(raw: String): String? {
        val cleaned = raw.replace('\\', '/').trimStart('/')
        if (cleaned.isEmpty()) return null
        val segments = cleaned.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.isEmpty() || segments.any { it == ".." }) return null
        return segments.joinToString("/")
    }

    private fun readCapped(input: ZipInputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) {
                throw IllegalStateException("Archive entry exceeds size limit (${WorkspaceFs.formatHumanSize(maxBytes)}).")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private const val DEFAULT_PDF_TEXT_LIMIT = 4_000
    private const val MAX_PDF_TEXT_LIMIT = 12_000
    private const val DEFAULT_PDF_PAGE_WINDOW = 10
    private const val MAX_PDF_RENDER_PAGES = 10
    private const val MAX_UNZIP_ENTRY_BYTES = 20L * 1024L * 1024L
    private const val MAX_UNZIP_TOTAL_BYTES = 50L * 1024L * 1024L
    private const val MAX_UNZIP_FILES = 200
}
