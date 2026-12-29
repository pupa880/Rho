package app.rho.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import coil3.request.ImageRequest
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

private const val MAX_FULL_IMAGE_EDGE_PX = 2560
private const val MIN_ZOOM_SCALE = 1f
private const val MAX_ZOOM_SCALE = 5f
private const val MIN_RUBBER_SCALE = 0.75f
private const val MAX_RUBBER_SCALE = 5.5f
private const val DOUBLE_TAP_ZOOM_SCALE = 2.5f
private const val ZOOMED_THRESHOLD = 1.02f

/**
 * Source-agnostic item consumed by [ImageViewerDialog] so user attachments, tool-returned images,
 * and Markdown images (HTTP/HTTPS, Base64, GIF, SVG) all share one full-screen viewer backed by Coil 3.
 */
@Immutable
data class ImageViewerItem(
    val uri: String,
    val title: String = "",
    val subtitle: String? = null,
    /** The original remote URL when the viewer displays a cached local tool image. */
    val originalUrl: String? = null,
    val referer: String? = null,
)

@Immutable
data class ImageViewerRequest(
    val items: List<ImageViewerItem>,
    val initialIndex: Int = 0,
)

private class ViewerPageState(val item: ImageViewerItem) {
    var imageReady by mutableStateOf(false)
}

@Composable
fun ImageViewerDialog(
    request: ImageViewerRequest,
    onDismiss: () -> Unit,
) {
    if (request.items.isEmpty()) return
    val safeInitial = request.initialIndex.coerceIn(0, request.items.lastIndex)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dismissDistancePx = remember(density) { with(density) { 140.dp.toPx() } }

    val openProgress = remember { Animatable(0f) }
    var isClosing by remember { mutableStateOf(false) }
    var showChrome by remember { mutableStateOf(true) }
    var activeScale by remember { mutableFloatStateOf(1f) }
    var resetSignal by remember { mutableIntStateOf(0) }
    var copySignal by remember { mutableIntStateOf(0) }
    val dragDismissProgress = remember { mutableFloatStateOf(0f) }
    val isDragBelowChromeThreshold by remember { derivedStateOf { dragDismissProgress.floatValue < 0.15f } }
    val lastZoomLabelHolder = remember { arrayOf("2.5×") }

    val saveAction = rememberViewerSaveAction()
    val pages = remember(request.items) { request.items.map(::ViewerPageState) }
    val pagerState = rememberPagerState(
        initialPage = safeInitial,
        pageCount = { request.items.size },
    )

    LaunchedEffect(Unit) {
        openProgress.animateTo(1f, tween(durationMillis = 200, easing = FastOutSlowInEasing))
    }

    val requestClose: () -> Unit = {
        if (!isClosing) {
            isClosing = true
            scope.launch {
                openProgress.animateTo(0f, tween(durationMillis = 160, easing = FastOutSlowInEasing))
                onDismiss()
            }
        }
    }

    LaunchedEffect(pagerState.currentPage) {
        activeScale = 1f
        dragDismissProgress.floatValue = 0f
    }

    Dialog(
        onDismissRequest = requestClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnClickOutside = false,
            dismissOnBackPress = true,
        ),
    ) {
        BackHandler(enabled = !isClosing) { requestClose() }

        val currentItem = request.items.getOrNull(pagerState.currentPage) ?: request.items.first()
        val hasCaption = currentItem.title.isNotBlank() || !currentItem.subtitle.isNullOrBlank()
        val isZoomed = activeScale > ZOOMED_THRESHOLD
        if (isZoomed) {
            lastZoomLabelHolder[0] = "${String.format(Locale.US, "%.1f", activeScale)}×"
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = openProgress.value },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val bgAlpha = (1f - dragDismissProgress.floatValue * 0.7f).coerceIn(0f, 1f)
                        drawRect(Color.Black.copy(alpha = bgAlpha))
                    },
            )

            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                userScrollEnabled = !isZoomed,
                pageSpacing = 16.dp,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val enterScale = 0.94f + 0.06f * openProgress.value
                        scaleX = enterScale
                        scaleY = enterScale
                    },
            ) { page ->
                val isCurrentPage = page == pagerState.currentPage
                ZoomableImagePage(
                    pageState = pages[page],
                    isActivePage = isCurrentPage,
                    resetSignal = if (isCurrentPage) resetSignal else 0,
                    dismissDistancePx = dismissDistancePx,
                    onSingleTap = { showChrome = !showChrome },
                    onScaleChanged = { nextScale ->
                        if (isCurrentPage) activeScale = nextScale
                    },
                    onDismissDragProgress = { progress ->
                        if (isCurrentPage) dragDismissProgress.floatValue = progress
                    },
                    onRequestDismiss = requestClose,
                )
            }

            AnimatedVisibility(
                visible = showChrome && isDragBelowChromeThreshold,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(150)),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Black.copy(alpha = 0.62f), Color.Transparent),
                            ),
                        )
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = requestClose) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "关闭",
                            tint = Color.White,
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (request.items.size > 1) {
                            "${pagerState.currentPage + 1} / ${request.items.size}"
                        } else {
                            currentItem.title
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    ViewerLinkButton(currentItem) { copySignal++ }
                    AnimatedVisibility(
                        visible = pages.getOrNull(pagerState.currentPage)?.imageReady == true,
                        enter = fadeIn(tween(120)),
                        exit = fadeOut(tween(100)),
                    ) {
                        ViewerSaveButton(saveAction, currentItem)
                    }
                    AnimatedVisibility(
                        visible = isZoomed,
                        enter = horizontalBadgeEnter(expandFrom = Alignment.End),
                        exit = horizontalBadgeExit(shrinkTowards = Alignment.End),
                    ) {
                        Surface(
                            color = Color.White.copy(alpha = 0.18f),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .padding(end = 4.dp)
                                .clickable { resetSignal += 1 },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = if (isZoomed) {
                                        "${String.format(Locale.US, "%.1f", activeScale)}×"
                                    } else {
                                        lastZoomLabelHolder[0]
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White,
                                )
                                Icon(
                                    imageVector = Icons.Outlined.RestartAlt,
                                    contentDescription = "重置缩放",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }

            ViewerCopyToast(copySignal, Modifier.align(Alignment.TopCenter))

            AnimatedVisibility(
                visible = showChrome && hasCaption && isDragBelowChromeThreshold &&
                    (request.items.size > 1 || !currentItem.subtitle.isNullOrBlank()),
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(150)),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f)),
                            ),
                        )
                        .navigationBarsPadding()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (request.items.size > 1 && currentItem.title.isNotBlank()) {
                        Text(
                            text = currentItem.title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    currentItem.subtitle?.takeIf { it.isNotBlank() }?.let { sub ->
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.8f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomableImagePage(
    pageState: ViewerPageState,
    isActivePage: Boolean,
    resetSignal: Int,
    dismissDistancePx: Float,
    onSingleTap: () -> Unit,
    onScaleChanged: (Float) -> Unit,
    onDismissDragProgress: (Float) -> Unit,
    onRequestDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val item = pageState.item
    val request = remember(context, item.uri, item.referer) {
        ImageRequest.Builder(context)
            .data(toCoilImageModel(item.uri))
            .imageReferer(item.uri, item.referer)
            .size(MAX_FULL_IMAGE_EDGE_PX)
            .build()
    }

    var loadedSize by remember(item.uri) { mutableStateOf(IntSize.Zero) }
    val imageReady = pageState.imageReady
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    val scaleAnim = remember(item.uri) { Animatable(MIN_ZOOM_SCALE) }
    val offsetAnim = remember(item.uri) { Animatable(Offset.Zero, Offset.VectorConverter) }
    val dismissOffsetY = remember(item.uri) { Animatable(0f) }

    fun clampOffset(rawOffset: Offset, targetScale: Float): Offset {
        if (containerSize.width <= 0 || containerSize.height <= 0 || targetScale <= MIN_ZOOM_SCALE) {
            return Offset.Zero
        }
        val fitted = computeFittedSize(
            imgWidth = loadedSize.width,
            imgHeight = loadedSize.height,
            containerWidth = containerSize.width,
            containerHeight = containerSize.height,
        )
        val maxX = ((fitted.width * targetScale - containerSize.width) / 2f).coerceAtLeast(0f)
        val maxY = ((fitted.height * targetScale - containerSize.height) / 2f).coerceAtLeast(0f)
        return Offset(
            x = rawOffset.x.coerceIn(-maxX, maxX),
            y = rawOffset.y.coerceIn(-maxY, maxY),
        )
    }

    LaunchedEffect(isActivePage) {
        if (!isActivePage && (scaleAnim.value != MIN_ZOOM_SCALE || offsetAnim.value != Offset.Zero)) {
            scaleAnim.snapTo(MIN_ZOOM_SCALE)
            offsetAnim.snapTo(Offset.Zero)
            dismissOffsetY.snapTo(0f)
        }
    }

    LaunchedEffect(resetSignal) {
        if (resetSignal > 0 && isActivePage) {
            onScaleChanged(MIN_ZOOM_SCALE)
            launch {
                scaleAnim.animateTo(MIN_ZOOM_SCALE, spring(stiffness = Spring.StiffnessMediumLow))
            }
            launch {
                offsetAnim.animateTo(Offset.Zero, spring(stiffness = Spring.StiffnessMediumLow))
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
            .pointerInput(item.uri, imageReady, containerSize, loadedSize, dismissDistancePx) {
                detectTapGestures(
                    onTap = { onSingleTap() },
                    onDoubleTap = { tapOffset ->
                        if (!imageReady) return@detectTapGestures
                        val curScale = scaleAnim.value
                        if (curScale > ZOOMED_THRESHOLD) {
                            onScaleChanged(MIN_ZOOM_SCALE)
                            scope.launch {
                                launch { scaleAnim.animateTo(MIN_ZOOM_SCALE, spring(stiffness = Spring.StiffnessMediumLow)) }
                                launch { offsetAnim.animateTo(Offset.Zero, spring(stiffness = Spring.StiffnessMediumLow)) }
                            }
                        } else {
                            val targetScale = DOUBLE_TAP_ZOOM_SCALE
                            val center = Offset(containerSize.width / 2f, containerSize.height / 2f)
                            val tapFromCenter = tapOffset - center
                            val ratio = targetScale / curScale
                            val clamped = clampOffset((offsetAnim.value - tapFromCenter) * ratio + tapFromCenter, targetScale)
                            scope.launch {
                                onScaleChanged(targetScale)
                                launch { scaleAnim.animateTo(targetScale, spring(stiffness = Spring.StiffnessMediumLow)) }
                                launch { offsetAnim.animateTo(clamped, spring(stiffness = Spring.StiffnessMediumLow)) }
                            }
                        }
                    },
                )
            }
            .pointerInput(item.uri, imageReady, containerSize, loadedSize, dismissDistancePx) {
                if (!imageReady) return@pointerInput
                val touchSlop = viewConfiguration.touchSlop
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var pinchActive = false
                    var panActive = false
                    var dismissDragActive = false
                    var accumulatedPan = Offset.Zero

                    while (true) {
                        val event = awaitPointerEvent()
                        val pressedChanges = event.changes.filter { it.pressed }
                        if (pressedChanges.isEmpty()) break

                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()
                        val centroid = event.calculateCentroid(useCurrent = false)

                        if (pressedChanges.size >= 2) {
                            pinchActive = true
                            dismissDragActive = false
                            val prevScale = scaleAnim.value
                            val nextScale = (prevScale * zoomChange).coerceIn(MIN_RUBBER_SCALE, MAX_RUBBER_SCALE)
                            val appliedZoom = if (prevScale > 0f) nextScale / prevScale else 1f
                            val center = Offset(containerSize.width / 2f, containerSize.height / 2f)
                            val centroidFromCenter = centroid - center
                            val rawOffset = (offsetAnim.value - centroidFromCenter) * appliedZoom +
                                centroidFromCenter + panChange
                            val clamped = if (nextScale >= MIN_ZOOM_SCALE) clampOffset(rawOffset, nextScale) else Offset.Zero
                            scope.launch {
                                scaleAnim.snapTo(nextScale)
                                offsetAnim.snapTo(clamped)
                                if (dismissOffsetY.value != 0f) {
                                    dismissOffsetY.snapTo(0f)
                                    onDismissDragProgress(0f)
                                }
                            }
                            onScaleChanged(nextScale)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (!pinchActive) {
                            accumulatedPan += panChange
                            val curScale = scaleAnim.value
                            if (curScale > ZOOMED_THRESHOLD) {
                                if (!panActive && accumulatedPan.getDistance() > touchSlop) panActive = true
                                if (panActive) {
                                    val clamped = clampOffset(offsetAnim.value + panChange, curScale)
                                    scope.launch { offsetAnim.snapTo(clamped) }
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            } else {
                                if (!dismissDragActive &&
                                    abs(accumulatedPan.y) > touchSlop &&
                                    abs(accumulatedPan.y) > abs(accumulatedPan.x) * 1.25f
                                ) {
                                    dismissDragActive = true
                                }
                                if (dismissDragActive) {
                                    val nextY = dismissOffsetY.value + panChange.y
                                    val progress = (abs(nextY) / (dismissDistancePx * 1.8f)).coerceIn(0f, 1f)
                                    scope.launch { dismissOffsetY.snapTo(nextY) }
                                    onDismissDragProgress(progress)
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            }
                        }
                    }

                    if (pinchActive || panActive) {
                        val settledScale = scaleAnim.value.coerceIn(MIN_ZOOM_SCALE, MAX_ZOOM_SCALE)
                        val settledOffset = clampOffset(offsetAnim.value, settledScale)
                        if (settledScale != scaleAnim.value || settledOffset != offsetAnim.value) {
                            scope.launch {
                                launch { scaleAnim.animateTo(settledScale, spring(stiffness = Spring.StiffnessMediumLow)) }
                                launch { offsetAnim.animateTo(settledOffset, spring(stiffness = Spring.StiffnessMediumLow)) }
                            }
                        }
                        onScaleChanged(settledScale)
                    } else if (dismissDragActive) {
                        if (abs(dismissOffsetY.value) >= dismissDistancePx) {
                            onRequestDismiss()
                        } else {
                            scope.launch {
                                dismissOffsetY.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
                            }
                            onDismissDragProgress(0f)
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        SubcomposeAsyncImage(
            model = request,
            contentDescription = item.title.ifBlank { "图片" },
            contentScale = ContentScale.Fit,
            onSuccess = { state ->
                val img = state.result.image
                if (img.width > 0 && img.height > 0) {
                    loadedSize = IntSize(img.width, img.height)
                }
                pageState.imageReady = true
            },
            onLoading = { pageState.imageReady = false },
            onError = { pageState.imageReady = false },
            loading = {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        color = Color.White.copy(alpha = 0.85f),
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(30.dp),
                    )
                }
            },
            error = {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.BrokenImage,
                        contentDescription = "图片加载失败",
                        tint = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.size(40.dp),
                    )
                    Text(
                        text = "无法加载图片",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                }
            },
            success = {
                SubcomposeAsyncImageContent(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val dragY = dismissOffsetY.value
                            val dismissScale = (1f - (abs(dragY) / (dismissDistancePx * 6f))).coerceIn(0.82f, 1f)
                            scaleX = scaleAnim.value * dismissScale
                            scaleY = scaleAnim.value * dismissScale
                            translationX = offsetAnim.value.x
                            translationY = offsetAnim.value.y + dragY
                        },
                )
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private fun computeFittedSize(
    imgWidth: Int,
    imgHeight: Int,
    containerWidth: Int,
    containerHeight: Int,
): Size {
    if (imgWidth <= 0 || imgHeight <= 0 || containerWidth <= 0 || containerHeight <= 0) {
        return Size(containerWidth.toFloat(), containerHeight.toFloat())
    }
    val imgRatio = imgWidth.toFloat() / imgHeight.toFloat()
    val containerRatio = containerWidth.toFloat() / containerHeight.toFloat()
    return if (imgRatio > containerRatio) {
        Size(containerWidth.toFloat(), containerWidth.toFloat() / imgRatio)
    } else {
        Size(containerHeight.toFloat() * imgRatio, containerHeight.toFloat())
    }
}
