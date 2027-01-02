package app.rho.core.protocol.tools

import java.io.File
import app.rho.core.protocol.workspace.WorkspaceFs

data class PdfInfoResult(
    val pageCount: Int,
    val title: String? = null,
    val author: String? = null,
    val subject: String? = null,
    val creator: String? = null,
    val fileSizeBytes: Long = 0L,
)

data class PdfRenderedPage(
    val pageNumber: Int,
    val relativePath: String,
    val width: Int,
    val height: Int,
    val byteSize: Long,
)

data class PdfTextExtractionResult(
    val pageCount: Int,
    val startPage: Int,
    val endPage: Int,
    val pages: List<Pair<Int, String>>,
)

data class PdfRenderBatchResult(
    val totalPages: Int,
    val rendered: List<PdfRenderedPage>,
)

/**
 * Platform-agnostic PDF inspection, text extraction, and page rendering driver so `core/protocol`
 * remains independent of Android SDK classes and fully unit-testable.
 */
interface PdfToolDriver {
    fun getInfo(pdfFile: File): PdfInfoResult

    /**
     * Extracts text for 1-based inclusive page range `[startPage, endPage]`.
     * Returns ordered `(pageNumber, text)` pairs.
     */
    fun extractText(pdfFile: File, startPage: Int, endPage: Int): List<Pair<Int, String>>

    /**
     * Single-open helper that reads page count, resolves the requested range via [resolvePageRange],
     * and extracts text without parsing the PDF twice.
     */
    fun extractTextWithRange(
        pdfFile: File,
        resolvePageRange: (totalPages: Int) -> Result<Pair<Int, Int>>,
        checkCancelled: () -> Unit = {},
    ): Result<PdfTextExtractionResult> {
        checkCancelled()
        val info = getInfo(pdfFile)
        if (info.pageCount <= 0) {
            return Result.success(PdfTextExtractionResult(0, 0, 0, emptyList()))
        }
        val (startPage, endPage) = resolvePageRange(info.pageCount).getOrElse { return Result.failure(it) }
        checkCancelled()
        val pages = extractText(pdfFile, startPage, endPage)
        return Result.success(
            PdfTextExtractionResult(
                pageCount = info.pageCount,
                startPage = startPage,
                endPage = endPage,
                pages = pages,
            )
        )
    }

    /**
     * Renders 1-based page numbers into PNG/JPEG files inside [workspaceFs] under [outputDirRelative].
     */
    fun renderPagesToImages(
        pdfFile: File,
        pages: List<Int>,
        dpi: Int,
        workspaceFs: WorkspaceFs,
        outputDirRelative: String,
        filePrefix: String,
    ): List<PdfRenderedPage>

    /**
     * Single-open helper that resolves [resolvePages] against the document's page count and renders
     * them in one pass without invoking a separate PDF metadata parser.
     */
    fun renderPagesWithSpec(
        pdfFile: File,
        resolvePages: (totalPages: Int) -> Result<List<Int>>,
        dpi: Int,
        workspaceFs: WorkspaceFs,
        outputDirRelative: String,
        filePrefix: String,
        checkCancelled: () -> Unit = {},
    ): Result<PdfRenderBatchResult> {
        checkCancelled()
        val info = getInfo(pdfFile)
        if (info.pageCount <= 0) {
            return Result.success(PdfRenderBatchResult(0, emptyList()))
        }
        val pages = resolvePages(info.pageCount).getOrElse { return Result.failure(it) }
        checkCancelled()
        val rendered = renderPagesToImages(
            pdfFile = pdfFile,
            pages = pages,
            dpi = dpi,
            workspaceFs = workspaceFs,
            outputDirRelative = outputDirRelative,
            filePrefix = filePrefix,
        )
        return Result.success(PdfRenderBatchResult(totalPages = info.pageCount, rendered = rendered))
    }
}
