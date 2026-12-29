package app.rho.ui.components

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.rho.core.model.Attachment
import app.rho.core.model.Modality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class RecentPhoto(
    val uri: Uri,
    val displayName: String,
    val mimeType: String,
)

/**
 * M3 attachment drawer panel matching the user's reference layout:
 * - Row 1: horizontal scrollable recent gallery thumbnails with circular multi-select indicators
 * - Row 2: 3 equal-width rounded tonal action buttons: 拍照 / 相册 / 文件
 * When the active model does NOT support image input, hides the gallery row, 拍照 and 相册,
 * leaving only 文件 + a concise note.
 */
@Composable
fun AttachmentPanel(
    supportsVision: Boolean,
    selectedAttachments: List<Attachment>,
    onToggleRecentPhoto: (RecentPhoto) -> Unit,
    onTakePhoto: () -> Unit,
    onPickFromGallery: () -> Unit,
    onPickFile: () -> Unit,
    modifier: Modifier = Modifier,
    isRecentPhotoSelected: ((String) -> Boolean)? = null,
) {
    val context = LocalContext.current
    val mediaPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_IMAGES
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    fun checkMediaGranted(): Boolean {
        val full = ContextCompat.checkSelfPermission(context, mediaPermission) == PackageManager.PERMISSION_GRANTED
        val partial = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
        } else {
            false
        }
        return full || partial
    }

    var hasMediaPermission by remember { mutableStateOf(checkMediaGranted()) }
    var recentPhotos by remember(supportsVision, hasMediaPermission) { mutableStateOf<List<RecentPhoto>?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasMediaPermission = checkMediaGranted()
    }

    LaunchedEffect(supportsVision, hasMediaPermission) {
        if (supportsVision && hasMediaPermission) {
            recentPhotos = loadRecentPhotos(context)
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (supportsVision) {
                val galleryStage = when {
                    !hasMediaPermission -> 0
                    recentPhotos == null -> 1
                    !recentPhotos.isNullOrEmpty() -> 2
                    else -> 3
                }
                AnimatedContent(
                    targetState = galleryStage,
                    transitionSpec = {
                        (fadeIn(tween(180, easing = FastOutSlowInEasing)) togetherWith
                            fadeOut(tween(130, easing = FastOutSlowInEasing)))
                            .using(SizeTransform(clip = true) { _, _ -> tween(200, easing = FastOutSlowInEasing) })
                    },
                    label = "attachment_gallery_stage",
                ) { stage ->
                    when (stage) {
                        0 -> Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "授权以快速预览最近照片",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = {
                                    val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                        arrayOf(
                                            Manifest.permission.READ_MEDIA_IMAGES,
                                            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                                        )
                                    } else {
                                        arrayOf(mediaPermission)
                                    }
                                    permissionLauncher.launch(perms)
                                }
                            ) {
                                Text("授权")
                            }
                        }

                        1 -> Box(Modifier.fillMaxWidth().height(92.dp), contentAlignment = Alignment.Center) {
                            LoadingFeedback("正在加载最近照片…")
                        }

                        2 -> LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(recentPhotos.orEmpty(), key = { it.uri.toString() }) { photo ->
                                val photoUriStr = photo.uri.toString()
                                val isSelected = isRecentPhotoSelected?.invoke(photoUriStr)
                                    ?: selectedAttachments.any { it.uri == photoUriStr }
                                RecentPhotoTile(
                                    photo = photo,
                                    selected = isSelected,
                                    onClick = { onToggleRecentPhoto(photo) },
                                )
                            }
                        }

                        else -> Unit
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ActionTile(
                        icon = Icons.Outlined.CameraAlt,
                        label = "拍照",
                        onClick = onTakePhoto,
                        modifier = Modifier.weight(1f),
                    )
                    ActionTile(
                        icon = Icons.Outlined.PhotoLibrary,
                        label = "相册",
                        onClick = onPickFromGallery,
                        modifier = Modifier.weight(1f),
                    )
                    ActionTile(
                        icon = Icons.Outlined.AttachFile,
                        label = "文件",
                        onClick = onPickFile,
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ActionTile(
                        icon = Icons.Outlined.AttachFile,
                        label = "文件",
                        onClick = onPickFile,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "当前模型不支持图片输入",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ActionTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.height(92.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                modifier = Modifier.size(26.dp),
                tint = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun RecentPhotoTile(
    photo: RecentPhoto,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    var thumbnail by remember(photo.uri) { mutableStateOf<Result<ImageBitmap>?>(null) }

    LaunchedEffect(photo.uri) {
        thumbnail = withContext(Dispatchers.IO) {
            runCatching {
                val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.loadThumbnail(photo.uri, Size(240, 240), null)
                } else {
                    context.contentResolver.openInputStream(photo.uri)?.use { stream ->
                        val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                        BitmapFactory.decodeStream(stream, null, opts)
                    }
                }
                requireNotNull(bitmap).asImageBitmap()
            }
        }
    }

    Box(
        modifier = Modifier
            .size(92.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
    ) {
        val thumbStage = when {
            thumbnail == null -> 0
            thumbnail?.isFailure == true -> 1
            else -> 2
        }
        Crossfade(
            targetState = thumbStage,
            animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
            label = "recent_photo_thumb",
        ) { stage ->
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when (stage) {
                    0 -> LoadingFeedback("正在加载缩略图", compact = true)
                    1 -> Icon(
                        Icons.Outlined.BrokenImage,
                        "缩略图加载失败",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> thumbnail?.getOrNull()?.let { bmp ->
                        Image(
                            bitmap = bmp,
                            contentDescription = photo.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        val badgeColor = animateColorAsState(
            targetValue = if (selected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.35f),
            animationSpec = PREVIEW_COLOR_ANIM_SPEC,
            label = "recent_photo_badge_bg",
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(22.dp)
                .clip(CircleShape)
                .drawBehind { drawRect(badgeColor.value) }
                .border(1.5.dp, Color.White, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedVisibility(
                visible = selected,
                enter = scaleIn(initialScale = 0.65f, animationSpec = tween(150, easing = FastOutSlowInEasing)) +
                    fadeIn(tween(130)),
                exit = scaleOut(targetScale = 0.65f, animationSpec = tween(110, easing = FastOutSlowInEasing)) +
                    fadeOut(tween(100)),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = "已选",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

private suspend fun loadRecentPhotos(context: Context, limit: Int = 20): List<RecentPhoto> =
    withContext(Dispatchers.IO) {
        runCatching {
            val out = ArrayList<RecentPhoto>()
            val projection = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.MIME_TYPE,
            )
            val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
                while (cursor.moveToNext() && out.size < limit) {
                    val id = cursor.getLong(idCol)
                    val contentUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    val name = cursor.getString(nameCol) ?: "image_$id.jpg"
                    val mime = cursor.getString(mimeCol) ?: "image/jpeg"
                    out.add(RecentPhoto(contentUri, name, mime))
                }
            }
            out
        }.getOrDefault(emptyList())
    }

fun RecentPhoto.toAttachment(): Attachment = Attachment(
    modality = Modality.IMAGE,
    displayName = displayName,
    mimeType = mimeType,
    uri = uri.toString(),
)
