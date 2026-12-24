package app.rho.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.rho.ui.data.VIEWER_ALBUM
import app.rho.ui.data.saveViewerImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun ImageViewerItem.copyableImageLink(): String? {
    val raw = (originalUrl ?: uri).trim()
    if (!raw.startsWith("https://", true) && !raw.startsWith("http://", true)) return null
    // Validate without serializing the parsed URL. Signed queries and fragments must stay intact.
    return raw.takeIf { it.toHttpUrlOrNull() != null }
}

@Composable
internal fun ViewerLinkButton(item: ImageViewerItem, onCopied: () -> Unit) {
    val url = remember(item) { item.copyableImageLink() }
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    AnimatedVisibility(visible = url != null, enter = fadeIn(tween(120)), exit = fadeOut(tween(100))) {
        IconButton(
            enabled = url != null,
            onClick = {
                if (url != null) {
                    try {
                        clipboard.copyPlainText(url)
                        onCopied()
                    } catch (_: Exception) {
                        Toast.makeText(context, "复制图片链接失败，请重试", Toast.LENGTH_SHORT).show()
                    }
                }
            },
        ) {
            Icon(Icons.Outlined.Link, contentDescription = "复制图片链接", tint = Color.White)
        }
    }
}

/** Android 13+ shows a clipboard preview over standard bottom Toasts. */
@Composable
internal fun ViewerCopyToast(signal: Int, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var visible by remember { mutableStateOf(false) }
    val message = "已复制图片链接"
    LaunchedEffect(signal) {
        if (signal == 0) return@LaunchedEffect
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            return@LaunchedEffect
        }
        visible = true
        delay(1800)
        visible = false
    }
    AnimatedVisibility(
        visible = visible,
        modifier = modifier.statusBarsPadding().padding(top = 72.dp),
        enter = fadeIn(tween(120)),
        exit = fadeOut(tween(150)),
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            shadowElevation = 3.dp,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Text(message, Modifier.padding(horizontal = 18.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

internal class ViewerSaveAction(val saving: Boolean, val save: (ImageViewerItem) -> Unit)

/** Keep the selected source across page changes and permission prompts, even if the toolbar hides. */
@Composable
internal fun rememberViewerSaveAction(): ViewerSaveAction {
    val context = LocalContext.current.applicationContext
    val scope = LocalLifecycleOwner.current.lifecycleScope
    var pending by remember { mutableStateOf<ImageViewerItem?>(null) }

    fun save(source: ImageViewerItem) {
        scope.launch {
            val message = try {
                saveViewerImage(context, toCoilImageModel(source.uri), source.referer)
                "图片已保存到 $VIEWER_ALBUM"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                "图片保存失败，请检查网络或存储空间后重试"
            } finally {
                pending = null
            }
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val source = pending ?: return@rememberLauncherForActivityResult
        if (granted) {
            save(source)
        } else {
            pending = null
            Toast.makeText(context, "未获得存储权限，图片未保存", Toast.LENGTH_SHORT).show()
        }
    }
    return ViewerSaveAction(saving = pending != null) { source ->
        if (pending == null) {
            pending = source
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
            ) {
                permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            } else {
                save(source)
            }
        }
    }
}

@Composable
internal fun ViewerSaveButton(action: ViewerSaveAction, source: ImageViewerItem) {
    IconButton(onClick = { action.save(source) }, enabled = !action.saving) {
        Crossfade(action.saving, animationSpec = tween(120), label = "saveImage") { saving ->
            if (saving) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp).semantics { contentDescription = "正在保存图片" },
                    strokeWidth = 2.dp,
                    color = Color.White,
                )
            } else {
                Icon(Icons.Outlined.Download, contentDescription = "保存到本地", tint = Color.White)
            }
        }
    }
}
