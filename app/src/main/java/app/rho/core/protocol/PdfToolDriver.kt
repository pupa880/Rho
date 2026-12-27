package app.rho.core.protocol

import java.io.File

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
}
