package app.rho.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import app.rho.core.protocol.tools.PdfInfoResult
import app.rho.core.protocol.tools.PdfRenderBatchResult
import app.rho.core.protocol.tools.PdfRenderedPage
import app.rho.core.protocol.tools.PdfTextExtractionResult
import app.rho.core.protocol.tools.PdfToolDriver
import app.rho.core.protocol.workspace.WorkspaceFs
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Android [PdfToolDriver] backed by `pdfbox-android` (text & metadata) and Android's native
 * [PdfRenderer] (page rasterization to JPEG/PNG).
 */
internal class AndroidPdfToolDriver(
    private val appContext: Context,
) : PdfToolDriver {

    private val pdfBoxInitLock = Any()
    @Volatile
    private var initialized = false

    private fun ensurePdfBoxReady() {
        if (initialized) return
        synchronized(pdfBoxInitLock) {
            if (!initialized) {
                PDFBoxResourceLoader.init(appContext)
                initialized = true
            }
        }
    }

    override fun getInfo(pdfFile: File): PdfInfoResult {
        ensurePdfBoxReady()
        PDDocument.load(pdfFile).use { doc ->
            val info = doc.documentInformation
            return PdfInfoResult(
                pageCount = doc.numberOfPages,
                title = info?.title?.trim()?.takeIf { it.isNotEmpty() },
                author = info?.author?.trim()?.takeIf { it.isNotEmpty() },
                subject = info?.subject?.trim()?.takeIf { it.isNotEmpty() },
                creator = info?.creator?.trim()?.takeIf { it.isNotEmpty() },
                fileSizeBytes = pdfFile.length(),
            )
        }
    }

    override fun extractText(pdfFile: File, startPage: Int, endPage: Int): List<Pair<Int, String>> {
        ensurePdfBoxReady()
        PDDocument.load(pdfFile).use { doc ->
            return extractPageRangeFromDocument(doc, startPage, endPage, checkCancelled = {})
        }
    }

    override fun extractTextWithRange(
        pdfFile: File,
        resolvePageRange: (totalPages: Int) -> Result<Pair<Int, Int>>,
        checkCancelled: () -> Unit,
    ): Result<PdfTextExtractionResult> {
        checkCancelled()
        ensurePdfBoxReady()
        checkCancelled()
        PDDocument.load(pdfFile).use { doc ->
            val total = doc.numberOfPages
            if (total <= 0) {
                return Result.success(PdfTextExtractionResult(0, 0, 0, emptyList()))
            }
            val (startPage, endPage) = resolvePageRange(total).getOrElse { return Result.failure(it) }
            val pages = extractPageRangeFromDocument(doc, startPage, endPage, checkCancelled)
            return Result.success(
                PdfTextExtractionResult(
                    pageCount = total,
                    startPage = startPage,
                    endPage = endPage,
                    pages = pages,
                )
            )
        }
    }

    private fun extractPageRangeFromDocument(
        doc: PDDocument,
        startPage: Int,
        endPage: Int,
        checkCancelled: () -> Unit,
    ): List<Pair<Int, String>> {
        val total = doc.numberOfPages
        if (total <= 0) return emptyList()
        val clampedStart = startPage.coerceIn(1, total)
        val clampedEnd = endPage.coerceIn(clampedStart, total)
        val stripper = PDFTextStripper().apply {
            sortByPosition = true
        }
        val result = ArrayList<Pair<Int, String>>(clampedEnd - clampedStart + 1)
        for (page in clampedStart..clampedEnd) {
            checkCancelled()
            stripper.startPage = page
            stripper.endPage = page
            val text = stripper.getText(doc).orEmpty().trim()
            result.add(page to text)
        }
        return result
    }

    override fun renderPagesToImages(
        pdfFile: File,
        pages: List<Int>,
        dpi: Int,
        workspaceFs: WorkspaceFs,
        outputDirRelative: String,
        filePrefix: String,
    ): List<PdfRenderedPage> = renderPagesWithSpec(
        pdfFile = pdfFile,
        resolvePages = { Result.success(pages) },
        dpi = dpi,
        workspaceFs = workspaceFs,
        outputDirRelative = outputDirRelative,
        filePrefix = filePrefix,
        checkCancelled = {},
    ).getOrThrow().rendered

    override fun renderPagesWithSpec(
        pdfFile: File,
        resolvePages: (totalPages: Int) -> Result<List<Int>>,
        dpi: Int,
        workspaceFs: WorkspaceFs,
        outputDirRelative: String,
        filePrefix: String,
        checkCancelled: () -> Unit,
    ): Result<PdfRenderBatchResult> {
        checkCancelled()
        val safeDpi = dpi.coerceIn(72, 300)
        val scale = safeDpi / 72f
        val pfd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
        pfd.use { fd ->
            PdfRenderer(fd).use { renderer ->
                val total = renderer.pageCount
                if (total <= 0) return Result.success(PdfRenderBatchResult(0, emptyList()))
                val pages = resolvePages(total).getOrElse { return Result.failure(it) }
                val rendered = ArrayList<PdfRenderedPage>(pages.size)
                workspaceFs.mkdir(outputDirRelative, parents = true)
                for (pageNum in pages) {
                    checkCancelled()
                    if (pageNum !in 1..total) continue
                    renderer.openPage(pageNum - 1).use { page ->
                        val rawW = (page.width * scale).toInt().coerceAtLeast(1)
                        val rawH = (page.height * scale).toInt().coerceAtLeast(1)
                        val longEdge = maxOf(rawW, rawH)
                        val capScale = if (longEdge > MAX_RENDER_LONG_EDGE_PX) {
                            MAX_RENDER_LONG_EDGE_PX.toFloat() / longEdge.toFloat()
                        } else {
                            1f
                        }
                        val width = (rawW * capScale).toInt().coerceAtLeast(1)
                        val height = (rawH * capScale).toInt().coerceAtLeast(1)
                        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        try {
                            Canvas(bitmap).drawColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val out = ByteArrayOutputStream()
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                            val bytes = out.toByteArray()
                            val cleanDir = outputDirRelative.trim('/')
                            val relPath = if (cleanDir.isEmpty()) {
                                "${filePrefix}_p${pageNum}.png"
                            } else {
                                "$cleanDir/${filePrefix}_p${pageNum}.png"
                            }
                            workspaceFs.writeBytes(relPath, bytes)
                            rendered.add(
                                PdfRenderedPage(
                                    pageNumber = pageNum,
                                    relativePath = relPath,
                                    width = width,
                                    height = height,
                                    byteSize = bytes.size.toLong(),
                                )
                            )
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
                return Result.success(PdfRenderBatchResult(totalPages = total, rendered = rendered))
            }
        }
    }

    companion object {
        private const val MAX_RENDER_LONG_EDGE_PX = 2400
    }
}
