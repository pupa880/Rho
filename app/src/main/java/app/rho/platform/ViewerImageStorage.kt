package app.rho.platform

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import app.rho.core.protocol.tools.ImageReader
import coil3.SingletonImageLoader
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.ImageRequest
import app.rho.ui.components.imageReferer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

internal const val VIEWER_ALBUM = "Pictures/Rho"

internal enum class SavedImageFormat(val mime: String, val extension: String) {
    JPEG("image/jpeg", "jpg"),
    PNG("image/png", "png"),
    GIF("image/gif", "gif"),
    WEBP("image/webp", "webp"),
    SVG("image/svg+xml", "svg"),
    AVIF("image/avif", "avif"),
    HEIC("image/heic", "heic"),
    HEIF("image/heif", "heif"),
    BMP("image/bmp", "bmp"),
}

internal fun savedImageFormat(header: ByteArray, mimeType: String?): SavedImageFormat? {
    val detected = ImageReader.sniffImageMime(header)
    if (detected != null) return SavedImageFormat.entries.firstOrNull { it.mime == detected }
    val prefix = header.toString(Charsets.UTF_8).trimStart('\uFEFF', ' ', '\r', '\n', '\t')
    if (prefix.startsWith("BM")) return SavedImageFormat.BMP
    if (prefix.startsWith("<svg") || (prefix.startsWith("<?xml") && prefix.contains("<svg"))) {
        return SavedImageFormat.SVG
    }
    if (header.size >= 12 && String(header, 4, 4, Charsets.US_ASCII) == "ftyp") {
        when (String(header, 8, 4, Charsets.US_ASCII)) {
            "avif", "avis" -> return SavedImageFormat.AVIF
            "heic", "heix", "hevc", "hevx" -> return SavedImageFormat.HEIC
            "mif1", "msf1" -> return SavedImageFormat.HEIF
        }
    }
    val mime = mimeType?.substringBefore(';')?.trim()?.lowercase()
    return SavedImageFormat.entries.firstOrNull { it.mime == mime }
}

/** Use Coil's fetcher and disk cache, before the viewer downsamples or decodes the image. */
internal suspend fun saveViewerImage(context: Context, model: Any, referer: String? = null) = withContext(Dispatchers.IO) {
    val loader = SingletonImageLoader.get(context)
    val request = ImageRequest.Builder(context).data(model).imageReferer(model.toString(), referer).build()
    val options = Options(context, diskCacheKey = request.diskCacheKey, extras = request.extras)
    val mapped = loader.components.map(model, options)
    val fetcher = loader.components.newFetcher(mapped, options, loader)?.first
    val result = fetcher?.fetch() as? SourceFetchResult ?: error("Original image unavailable")
    result.source.use { source ->
        val bytes = source.source()
        bytes.request(1024)
        val header = bytes.peek().readByteArray(minOf(1024L, bytes.buffer.size))
        check(header.isNotEmpty()) { "Empty image" }
        val format = savedImageFormat(header, result.mimeType) ?: error("Unknown image format")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveToMediaStore(context, bytes.inputStream(), format)
        } else {
            saveLegacyImage(context, bytes.inputStream(), format)
        }
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
private fun saveToMediaStore(context: Context, input: InputStream, format: SavedImageFormat) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "Rho_${System.currentTimeMillis()}.${format.extension}")
        put(MediaStore.Images.Media.MIME_TYPE, format.mime)
        put(MediaStore.Images.Media.RELATIVE_PATH, VIEWER_ALBUM)
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
    try {
        checkNotNull(resolver.openOutputStream(uri)).use { input.copyTo(it) }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        check(resolver.update(uri, values, null, null) == 1)
    } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }.onFailure(e::addSuppressed)
        throw e
    }
}

@Suppress("DEPRECATION")
private fun saveLegacyImage(context: Context, input: InputStream, format: SavedImageFormat) {
    val directory = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Rho")
    check(directory.isDirectory || directory.mkdirs())
    val file = File.createTempFile("Rho_", ".${format.extension}", directory)
    try {
        file.outputStream().use { input.copyTo(it) }
        MediaScannerConnection.scanFile(context, arrayOf(file.path), arrayOf(format.mime), null)
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}
