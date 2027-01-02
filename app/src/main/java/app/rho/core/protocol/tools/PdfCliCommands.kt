package app.rho.core.protocol.tools

import app.rho.shell.core.CliErrorCode as ShellErrorCode
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.commandSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import app.rho.core.protocol.cli.ParsedCliArgs
import app.rho.core.protocol.workspace.WorkspaceFs

private const val DEFAULT_PDF_TEXT_LIMIT = 4_000
private const val MAX_PDF_TEXT_LIMIT = 12_000
private const val DEFAULT_PDF_PAGE_WINDOW = 10
private const val MAX_PDF_RENDER_PAGES = 10

/**
 * Serializes heavy PDFBox parsing and PdfRenderer rasterization on a dedicated I/O lane so
 * concurrent PDF tool calls never race static FontBox state, starve UI/Default pools, or spike memory.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private val PDF_TOOL_DISPATCHER = Dispatchers.IO.limitedParallelism(1)

/**
 * PDF inspection, text extraction, and page rendering commands exposed via `run_command`.
 */
internal fun pdfCliCommands(
    pdfDriver: PdfToolDriver?,
    workspaceFs: WorkspaceFs,
): List<CommandSpec> = listOf(
    commandSpec(
        name = "pdfinfo",
        category = CommandCategory.DOC,
        summary = "Show PDF page count, size, and document metadata",
        usage = "Usage: pdfinfo <file.pdf>",
    ) { ctx ->
        val driver = pdfDriver
            ?: return@commandSpec CommandResult.err("pdfinfo: PDF runtime is not available.", ShellErrorCode.IO_ERROR, 1)
        val targetPath = ctx.args.firstOrNull { !it.startsWith("-") }
            ?: return@commandSpec CommandResult.err("pdfinfo: missing PDF file path.")
        val file = ctx.fs.resolve(targetPath, ctx.cwd)
        if (!file.isFile) {
            return@commandSpec CommandResult.err("pdfinfo: file not found: '$targetPath'", ShellErrorCode.NOT_FOUND, 1)
        }
        val info = withContext(PDF_TOOL_DISPATCHER) { driver.getInfo(file) }
        val rel = ctx.fs.toRelativePath(file)
        val out = buildString {
            appendLine("File: $rel")
            appendLine("Pages: ${info.pageCount}")
            appendLine("Size: ${WorkspaceFs.formatHumanSize(info.fileSizeBytes)} (${info.fileSizeBytes} bytes)")
            info.title?.let { appendLine("Title: $it") }
            info.author?.let { appendLine("Author: $it") }
            info.subject?.let { appendLine("Subject: $it") }
            info.creator?.let { appendLine("Creator: $it") }
        }
        CommandResult.ok(out)
    },
    commandSpec(
        name = "pdftotext",
        category = CommandCategory.DOC,
        summary = "Extract paginated UTF-8 text from a PDF file",
        usage = "Usage: pdftotext <file.pdf> [--pages 1-5] [--offset N] [--limit N]",
    ) { ctx ->
        val driver = pdfDriver
            ?: return@commandSpec CommandResult.err("pdftotext: PDF runtime is not available.", ShellErrorCode.IO_ERROR, 1)
        val parsed = ParsedCliArgs.parse(
            args = ctx.args,
            valueFlags = setOf("pages", "offset", "limit", "f", "l"),
            shortAliases = mapOf("p" to "pages", "o" to "offset", "n" to "limit"),
        ).getOrElse { return@commandSpec CommandResult.err("pdftotext: ${it.message}") }

        val targetPath = parsed.positionals.firstOrNull()
            ?: return@commandSpec CommandResult.err("pdftotext: missing PDF file path.")
        val file = ctx.fs.resolve(targetPath, ctx.cwd)
        if (!file.isFile) {
            return@commandSpec CommandResult.err("pdftotext: file not found: '$targetPath'", ShellErrorCode.NOT_FOUND, 1)
        }

        val offset = parsed.intFlag("offset", default = 0, min = 0).getOrElse {
            return@commandSpec CommandResult.err("pdftotext: ${it.message}")
        }
        val limit = parsed.intFlag("limit", default = DEFAULT_PDF_TEXT_LIMIT, min = 200, max = MAX_PDF_TEXT_LIMIT).getOrElse {
            return@commandSpec CommandResult.err("pdftotext: ${it.message}")
        }

        val pagesSpec = parsed.stringFlag("pages")
        val firstFlag = parsed.stringFlag("f")
        val lastFlag = parsed.stringFlag("l")
        val extracted = withContext(PDF_TOOL_DISPATCHER) {
            driver.extractTextWithRange(
                pdfFile = file,
                resolvePageRange = { totalPages ->
                    resolvePdfPageRange(
                        pagesSpec = pagesSpec,
                        firstFlag = firstFlag,
                        lastFlag = lastFlag,
                        totalPages = totalPages,
                    )
                },
                checkCancelled = { coroutineContext.ensureActive() },
            )
        }.getOrElse { return@commandSpec CommandResult.err("pdftotext: ${it.message}") }

        if (extracted.pageCount <= 0) {
            return@commandSpec CommandResult.ok("(PDF contains 0 pages)\n")
        }

        val totalPages = extracted.pageCount
        val startPage = extracted.startPage
        val endPage = extracted.endPage
        val combined = buildString {
            for ((pageNum, text) in extracted.pages) {
                if (isNotEmpty()) append("\n\n")
                append("--- Page ").append(pageNum).append(" / ").append(totalPages).appendLine(" ---")
                if (text.isBlank()) {
                    append("(no extractable text on this page; may be scanned/image-only)")
                } else {
                    append(text)
                }
            }
        }

        val totalChars = combined.length
        val rel = ctx.fs.toRelativePath(file)
        if (offset >= totalChars) {
            return@commandSpec CommandResult.ok("[End of extracted text for $rel pages $startPage-$endPage (totalChars=$totalChars).]\n")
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
                    "[Truncated at offset=$offset..$end of $totalChars chars (pages $startPage-$endPage/$totalPages). " +
                        "Continue with `pdftotext \"$rel\" --pages $startPage-$endPage --offset $end --limit $limit`.]\n",
                )
            } else if (endPage < totalPages) {
                appendLine()
                append(
                    "[Showing pages $startPage-$endPage of $totalPages. " +
                        "Read next pages with `pdftotext \"$rel\" --pages ${endPage + 1}-${minOf(endPage + 10, totalPages)}`.]\n",
                )
            }
        }
        CommandResult.ok(out)
    },
    commandSpec(
        name = "pdf2img",
        category = CommandCategory.DOC,
        summary = "Render PDF pages to workspace PNG images",
        usage = "Usage: pdf2img <file.pdf> [--pages 1 | 1-3 | 1,3,5] [--dpi 150] [--out-dir pdf_pages]",
    ) { ctx ->
        val driver = pdfDriver
            ?: return@commandSpec CommandResult.err("pdf2img: PDF runtime is not available.", ShellErrorCode.IO_ERROR, 1)
        val parsed = ParsedCliArgs.parse(
            args = ctx.args,
            valueFlags = setOf("pages", "dpi", "out-dir", "out"),
            shortAliases = mapOf("p" to "pages", "d" to "dpi", "o" to "out-dir"),
        ).getOrElse { return@commandSpec CommandResult.err("pdf2img: ${it.message}") }

        val targetPath = parsed.positionals.firstOrNull()
            ?: return@commandSpec CommandResult.err("pdf2img: missing PDF file path.")
        val file = ctx.fs.resolve(targetPath, ctx.cwd)
        if (!file.isFile) {
            return@commandSpec CommandResult.err("pdf2img: file not found: '$targetPath'", ShellErrorCode.NOT_FOUND, 1)
        }

        val pagesFlag = parsed.stringFlag("pages") ?: "1"
        val dpi = parsed.intFlag("dpi", default = 150, min = 72, max = 300).getOrElse {
            return@commandSpec CommandResult.err("pdf2img: ${it.message}")
        }
        val outDirRaw = parsed.stringFlag("out-dir", "out") ?: "pdf_pages"
        val outDirFile = ctx.fs.resolve(outDirRaw, ctx.cwd)
        val outDirRel = ctx.fs.toRelativePath(outDirFile)
        val prefix = file.nameWithoutExtension
            .replace(Regex("""[^a-zA-Z0-9._-]"""), "_")
            .take(40)
            .ifBlank { "page" }

        val batch = withContext(PDF_TOOL_DISPATCHER) {
            driver.renderPagesWithSpec(
                pdfFile = file,
                resolvePages = { totalPages ->
                    parsePdfPageList(pagesFlag, totalPages, maxPages = MAX_PDF_RENDER_PAGES)
                },
                dpi = dpi,
                workspaceFs = workspaceFs,
                outputDirRelative = outDirRel,
                filePrefix = prefix,
                checkCancelled = { coroutineContext.ensureActive() },
            )
        }.getOrElse { return@commandSpec CommandResult.err("pdf2img: ${it.message}") }

        if (batch.totalPages <= 0) {
            return@commandSpec CommandResult.ok("(PDF contains 0 pages)\n")
        }

        val out = buildString {
            appendLine("Rendered ${batch.rendered.size} page(s) from ${ctx.fs.toRelativePath(file)} (${batch.totalPages} pages total):")
            for (item in batch.rendered) {
                appendLine("- page ${item.pageNumber}: ${item.relativePath} (${item.width}x${item.height}, ${WorkspaceFs.formatHumanSize(item.byteSize)})")
            }
        }
        CommandResult.ok(out)
    },
)

private fun resolvePdfPageRange(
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

private fun parsePdfPageList(spec: String, totalPages: Int, maxPages: Int): Result<List<Int>> = runCatching {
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
