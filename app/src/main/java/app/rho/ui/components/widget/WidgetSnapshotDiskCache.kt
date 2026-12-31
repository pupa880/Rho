package app.rho.ui.components.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Bump whenever host CSS/template layout changes so stale snapshots auto-invalidate. */
internal const val WIDGET_TEMPLATE_VERSION: String = "v4"
private const val DISK_CACHE_DIR_NAME = "widget_snapshots"
private const val DISK_CACHE_MAX_BYTES = 32L * 1024L * 1024L // 32 MiB
private const val WEBP_QUALITY = 88

/**
 * Deterministic snapshot key incorporating content, theme polarity, host surface color,
 * bucketed viewport width, and host template version so snapshots survive restarts without
 * cross-theme/surface/layout artifacts.
 */
internal fun buildWidgetSnapshotKey(
    code: String,
    isDark: Boolean,
    widthDp: Int,
    templateVersion: String = WIDGET_TEMPLATE_VERSION,
    bgHex: String = "",
): String {
    val widthBucket = ((widthDp.coerceAtLeast(160)) / 32) * 32
    val raw = "$templateVersion|${if (isDark) "d" else "l"}|$bgHex|$widthBucket|$code"
    val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
    return buildString(digest.size * 2) {
        for (b in digest) {
            append(HEX_CHARS[(b.toInt() ushr 4) and 0xF])
            append(HEX_CHARS[b.toInt() and 0xF])
        }
    }
}

private val HEX_CHARS = "0123456789abcdef".toCharArray()

/**
 * Asynchronous disk cache storing rendered `rho-widget` snapshots as lossy WebP images
 * plus a tiny height sidecar under `cacheDir/widget_snapshots/`.
 * All disk I/O runs off the main thread; writes and LRU evictions are serialized.
 */
internal class WidgetSnapshotDiskCache(context: Context) {

    private val cacheDir = File(context.cacheDir, DISK_CACHE_DIR_NAME)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val ioDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val writeScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    suspend fun read(key: String): CachedWidgetSnapshot? = withContext(Dispatchers.IO) {
        runCatching {
            val imageFile = imageFileFor(key)
            val heightFile = heightFileFor(key)
            if (!imageFile.isFile || !heightFile.isFile) return@withContext null
            val heightDp = heightFile.readText(Charsets.UTF_8).trim().toIntOrNull()
                ?.takeIf { it > 0 } ?: return@withContext null
            val bitmap = BitmapFactory.decodeFile(imageFile.absolutePath) ?: return@withContext null
            val now = System.currentTimeMillis()
            imageFile.setLastModified(now)
            heightFile.setLastModified(now)
            CachedWidgetSnapshot(
                imageBitmap = bitmap.asImageBitmap(),
                widthPx = bitmap.width,
                heightPx = bitmap.height,
                contentHeightDp = heightDp,
                byteCount = bitmap.allocationByteCount,
            )
        }.getOrNull()
    }

    fun writeAsync(key: String, bitmap: Bitmap, contentHeightDp: Int) {
        if (contentHeightDp <= 0 || bitmap.isRecycled) return
        writeScope.launch {
            runCatching {
                if (!cacheDir.exists()) cacheDir.mkdirs()
                val tmpImg = File(cacheDir, "$key.webp.tmp")
                val outImg = imageFileFor(key)
                FileOutputStream(tmpImg).use { fos ->
                    @Suppress("DEPRECATION")
                    val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        Bitmap.CompressFormat.WEBP
                    }
                    check(bitmap.compress(fmt, WEBP_QUALITY, fos)) { "WebP compress failed" }
                }
                if (!tmpImg.renameTo(outImg)) {
                    outImg.delete()
                    tmpImg.renameTo(outImg)
                }

                val tmpHeight = File(cacheDir, "$key.h.tmp")
                val outHeight = heightFileFor(key)
                tmpHeight.writeText(contentHeightDp.toString(), Charsets.UTF_8)
                if (!tmpHeight.renameTo(outHeight)) {
                    outHeight.delete()
                    tmpHeight.renameTo(outHeight)
                }

                evictIfNeededLocked()
            }
        }
    }

    fun deleteAsync(key: String) {
        writeScope.launch {
            runCatching {
                imageFileFor(key).delete()
                heightFileFor(key).delete()
            }
        }
    }

    private fun imageFileFor(key: String): File = File(cacheDir, "$key.webp")
    private fun heightFileFor(key: String): File = File(cacheDir, "$key.h")

    private fun evictIfNeededLocked() {
        val files = cacheDir.listFiles() ?: return
        var totalBytes = 0L
        for (f in files) {
            if (f.isFile) totalBytes += f.length()
        }
        if (totalBytes <= DISK_CACHE_MAX_BYTES) return

        val ordered = files
            .filter { it.isFile && it.name.endsWith(".webp") }
            .sortedBy { it.lastModified() }
        for (img in ordered) {
            if (totalBytes <= DISK_CACHE_MAX_BYTES) break
            val heightFile = File(cacheDir, img.name.removeSuffix(".webp") + ".h")
            totalBytes -= img.length()
            img.delete()
            if (heightFile.exists()) {
                totalBytes -= heightFile.length()
                heightFile.delete()
            }
        }
    }
}
