package app.rho.core.protocol.tools

import java.io.File

data class ImageBounds(
    val width: Int,
    val height: Int,
    val mimeType: String,
    val formatName: String,
)

data class ImageRect(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
)

enum class ImageOutputFormat(
    val mimeType: String,
    val extension: String,
    val formatName: String,
) {
    JPEG("image/jpeg", "jpg", "JPEG"),
    PNG("image/png", "png", "PNG"),
    WEBP("image/webp", "webp", "WEBP");

    companion object {
        fun fromExtensionOrMime(pathOrExt: String?, fallbackMime: String? = null): ImageOutputFormat {
            val ext = pathOrExt?.substringAfterLast('.', "")?.lowercase().orEmpty()
            return when (ext) {
                "png" -> PNG
                "webp" -> WEBP
                "jpg", "jpeg", "jfif" -> JPEG
                else -> when (fallbackMime?.lowercase()?.substringBefore(';')?.trim()) {
                    "image/png" -> PNG
                    "image/webp" -> WEBP
                    else -> JPEG
                }
            }
        }
    }
}

data class ImageTransformRequest(
    /** Optional crop rectangle in source image coordinates (applied first, via region decode when possible). */
    val crop: ImageRect? = null,
    /** Exact target width/height after crop (null preserves aspect ratio or original size). */
    val targetWidth: Int? = null,
    val targetHeight: Int? = null,
    /** Optional maximum long-edge constraint applied when exact target dimensions are not set. */
    val maxLongEdgePx: Int? = null,
    /** Clockwise rotation in degrees (0 = none). */
    val rotateDegrees: Float = 0f,
    /** Vertical flip (`-flip`). */
    val flipVertical: Boolean = false,
    /** Horizontal flip (`-flop`). */
    val flopHorizontal: Boolean = false,
    val outputFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
    val quality: Int = 88,
)

data class EncodedImageResult(
    val bytes: ByteArray,
    val mimeType: String,
    val width: Int,
    val height: Int,
)

/**
 * Platform-agnostic image inspection and region-aware transformation driver so `core/protocol`
 * stays free of Android SDK classes while supporting zero-OOM long-image slicing (`read_image`)
 * and ImageMagick-compatible CLI commands (`magick` / `identify` / `convert`).
 */
interface ImageToolDriver {
    fun probeBounds(bytes: ByteArray, fallbackMime: String = "image/jpeg"): ImageBounds?

    fun probeFileBounds(file: File): ImageBounds?

    fun transform(bytes: ByteArray, request: ImageTransformRequest): EncodedImageResult?

    fun transformFile(file: File, request: ImageTransformRequest): EncodedImageResult?
}
