package app.rho.ui.components.widget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.abs

const val DEFAULT_MAX_WEBVIEW_SLOTS = 3
private const val WIDGET_SNAPSHOT_CACHE_MAX_BYTES = 16 * 1024 * 1024 // 16 MiB
private const val WIDGET_SNAPSHOT_MAX_HEIGHT_PX = 2400
private const val WIDGET_STATE_CACHE_MAX_ENTRIES = 64
private const val WIDGET_STATE_MAX_BYTES = 16 * 1024

data class CachedWidgetSnapshot(
    val imageBitmap: ImageBitmap,
    val widthPx: Int,
    val heightPx: Int,
    val contentHeightDp: Int,
    val byteCount: Int,
)

internal data class AcquiredWidgetWebView(
    val webView: WidgetTouchWebView,
    val slotId: Int,
    val bindGeneration: Int,
    val alreadyLoaded: Boolean,
)

/**
 * Custom WebView that cooperates with a parent Compose `LazyColumn` so dragging range sliders
 * or interactive canvases never gets hijacked by vertical list scrolling, while vertical drags
 * on passive areas still scroll the conversation naturally.
 */
@SuppressLint("ViewConstructor")
internal class WidgetTouchWebView(context: Context) : WebView(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var jsTouchLocked = false
    private var gestureLockDecided = false

    fun setJsTouchLock(locked: Boolean) {
        jsTouchLocked = locked
        if (locked) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                gestureLockDecided = false
                if (jsTouchLocked) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (jsTouchLocked) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                } else if (!gestureLockDecided) {
                    val dx = abs(ev.x - downX)
                    val dy = abs(ev.y - downY)
                    if (dx > touchSlop || dy > touchSlop) {
                        gestureLockDecided = true
                        if (dx > dy * 1.15f) {
                            parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                jsTouchLocked = false
                gestureLockDecided = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return super.dispatchTouchEvent(ev)
    }
}

internal interface WidgetWebViewCallbacks {
    fun onHeightCssPx(heightCssPx: Int)
    fun onScriptError(message: String)
    fun onStateJson(stateJson: String)
    fun onPageReady()
    fun onSnapshotCaptured()
}

private class SlotWidgetBridge(
    private val mainHandler: Handler,
    private val onTouchLock: (Boolean) -> Unit,
    private val callbacksProvider: () -> WidgetWebViewCallbacks?,
) {
    @JavascriptInterface
    fun onHeight(heightCssPx: Int) {
        if (heightCssPx <= 0) return
        mainHandler.post { callbacksProvider()?.onHeightCssPx(heightCssPx) }
    }

    @JavascriptInterface
    fun onTouchLock(locked: Boolean) {
        mainHandler.post { onTouchLock(locked) }
    }

    @JavascriptInterface
    fun onError(message: String) {
        mainHandler.post { callbacksProvider()?.onScriptError(message) }
    }

    @JavascriptInterface
    fun onStateChange(stateJson: String) {
        mainHandler.post { callbacksProvider()?.onStateJson(stateJson) }
    }
}

internal class WebViewSlot(val id: Int) {
    var webView: WidgetTouchWebView? = null
    var boundWidgetKey: String? = null
    var loadTag: String? = null
    var pageLoadedOnce: Boolean = false
    var bindGeneration: Int = 0
    var attached: Boolean = false
    var callbacks: WidgetWebViewCallbacks? = null
    var snapshotKey: String? = null
    var heightDp: Int = 220
    var lastUsedSeq: Long = 0L
}

/**
 * Fixed-capacity LRU pool of reusable [WidgetTouchWebView] instances (default 3 slots),
 * backed by an in-memory LRU snapshot cache and an async WebP disk cache.
 *
 * - Lazily creates at most [maxSlots] WebView instances for the entire chat lifetime and
 *   never destroys/recreates them on scroll or widget switching.
 * - Offscreen slots stay warm in memory (`onPause()`d to burn 0% CPU) so scrolling back
 *   re-attaches with 0ms reload and intact DOM/interaction state.
 * - Only when a new widget arrives beyond [maxSlots] is the least-recently-used slot
 *   rebound (saving its snapshot first) and loaded inside the same existing WebView.
 */
@Stable
class WidgetWebViewPool(
    context: Context? = null,
    internal val maxSlots: Int = DEFAULT_MAX_WEBVIEW_SLOTS,
) {
    private val appContext = context?.applicationContext
    private val diskCache = appContext?.let { WidgetSnapshotDiskCache(it) }
    private val mainHandler: Handler? = if (appContext != null) Handler(Looper.getMainLooper()) else null

    var activeWidgetKeys by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Incremented whenever a snapshot is written so inactive cards re-read their cached image. */
    var snapshotVersion by mutableIntStateOf(0)
        private set

    /** Incremented when candidate cards mount/unmount so viewport sync re-evaluates immediately. */
    var candidateVersion by mutableIntStateOf(0)
        private set

    internal val slots = mutableListOf<WebViewSlot>()
    private val registeredCandidates = LinkedHashMap<String, Boolean>() // widgetKey -> keepLive
    private var useClock: Long = 0L
    private var lastExplicitKey: String? = null
    private var isForeground: Boolean = true

    private val snapshotCache = ByteBoundedLruCache<String, CachedWidgetSnapshot>(
        maxBytes = WIDGET_SNAPSHOT_CACHE_MAX_BYTES,
        sizeOf = { it.byteCount.coerceAtLeast(1) },
    )

    private val widgetStates = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > WIDGET_STATE_CACHE_MAX_ENTRIES
    }

    fun isWidgetActive(widgetKey: String): Boolean = widgetKey in activeWidgetKeys

    fun isRegisteredCandidate(widgetKey: String): Boolean = registeredCandidates.containsKey(widgetKey)

    fun registerCandidate(widgetKey: String, keepLive: Boolean = true) {
        val prev = registeredCandidates.put(widgetKey, keepLive)
        if (prev != keepLive) {
            candidateVersion++
        }
    }

    fun unregisterCandidate(widgetKey: String) {
        if (registeredCandidates.remove(widgetKey) != null) {
            candidateVersion++
        }
    }

    fun getState(key: String): String? = synchronized(widgetStates) { widgetStates[key] }

    fun saveState(key: String, stateJson: String) {
        if (stateJson.length > WIDGET_STATE_MAX_BYTES) return
        synchronized(widgetStates) {
            widgetStates[key] = stateJson
        }
    }

    fun clearState(key: String) {
        synchronized(widgetStates) {
            widgetStates.remove(key)
        }
    }

    fun getSnapshot(snapshotKey: String): CachedWidgetSnapshot? = snapshotCache.get(snapshotKey)

    suspend fun loadDiskSnapshotIfMissing(snapshotKey: String): CachedWidgetSnapshot? {
        snapshotCache.get(snapshotKey)?.let { return it }
        val loaded = diskCache?.read(snapshotKey) ?: return null
        snapshotCache.put(snapshotKey, loaded)
        return loaded
    }

    fun invalidateSnapshot(snapshotKey: String) {
        snapshotCache.remove(snapshotKey)
        diskCache?.deleteAsync(snapshotKey)
        snapshotVersion++
    }

    /**
     * Synchronizes active slots to cover the currently visible widget/animated-SVG keys
     * after scrolling settles. Keeps up to [maxSlots] widgets live simultaneously while
     * preserving offscreen slots warm-paused in LRU order.
     */
    fun syncVisibleWidgets(visibleKeys: List<String>) {
        val uniqueVisible = visibleKeys.distinct().filter { registeredCandidates.containsKey(it) }
        if (uniqueVisible.isEmpty()) {
            captureSnapshotsForDeactivating(activeWidgetKeys)
            if (activeWidgetKeys.isNotEmpty()) {
                activeWidgetKeys = emptySet()
            }
            pauseUnattachedSlots()
            return
        }

        val desired = selectDesiredVisibleKeys(uniqueVisible)
        captureSnapshotsForDeactivating(activeWidgetKeys - desired)
        for (key in desired) {
            ensureSlotFor(key, protectedKeys = desired)
        }
        if (activeWidgetKeys != desired) {
            activeWidgetKeys = desired
        }
        pauseUnattachedSlots()
    }

    private fun captureSnapshotsForDeactivating(keys: Set<String>) {
        for (key in keys) {
            val slot = findSlotByWidget(key) ?: continue
            val wv = slot.webView ?: continue
            val snapKey = slot.snapshotKey ?: continue
            if (slot.attached && slot.pageLoadedOnce) {
                captureAndStore(snapKey, wv, slot.heightDp, persistToDisk = true)
            }
        }
    }

    /**
     * Immediately activates a single widget (e.g. just finished streaming or user tapped a
     * snapshot before scroll-settle debounce), preserving other currently live widgets up to [maxSlots].
     */
    fun requestActivate(widgetKey: String) {
        lastExplicitKey = widgetKey
        val protected = LinkedHashSet<String>(maxSlots + 1).apply {
            add(widgetKey)
            for (existing in activeWidgetKeys) {
                if (size >= maxSlots) break
                add(existing)
            }
        }
        val evictedKey = ensureSlotFor(widgetKey, protectedKeys = protected)
        val nextActive = LinkedHashSet<String>(activeWidgetKeys)
        if (evictedKey != null && evictedKey != widgetKey) {
            nextActive.remove(evictedKey)
        }
        nextActive.add(widgetKey)
        while (nextActive.size > maxSlots) {
            val victim = nextActive
                .filter { it != widgetKey }
                .minByOrNull { key -> findSlotByWidget(key)?.lastUsedSeq ?: Long.MIN_VALUE }
                ?: break
            nextActive.remove(victim)
        }
        if (activeWidgetKeys != nextActive) {
            activeWidgetKeys = nextActive
        }
    }

    /** Releases a one-shot static SVG fallback from active live rendering once its snapshot is stored. */
    fun releaseOneShotWidget(widgetKey: String) {
        if (registeredCandidates[widgetKey] != false) return
        unregisterCandidate(widgetKey)
        if (widgetKey in activeWidgetKeys) {
            activeWidgetKeys = activeWidgetKeys - widgetKey
        }
    }

    /**
     * Pauses all created WebViews when chat is hidden behind an overlay screen or app goes to
     * background, and resumes only currently attached WebViews when returning to foreground.
     */
    fun setForeground(foreground: Boolean) {
        if (isForeground == foreground) return
        isForeground = foreground
        if (!foreground) {
            for (slot in slots) {
                slot.webView?.onPause()
            }
        } else {
            for (slot in slots) {
                val wv = slot.webView ?: continue
                if (slot.attached) {
                    wv.onResume()
                } else {
                    wv.onPause()
                }
            }
        }
    }

    internal fun acquireWebView(
        context: Context,
        widgetKey: String,
        snapshotKey: String,
        heightDp: Int,
        surfaceArgb: Int,
        preparedHtml: String,
        loadKey: String,
        callbacks: WidgetWebViewCallbacks,
    ): AcquiredWidgetWebView {
        val slot = findSlotByWidget(widgetKey) ?: run {
            ensureSlotFor(widgetKey, protectedKeys = activeWidgetKeys + widgetKey)
            findSlotByWidget(widgetKey)!!
        }
        val wv = slot.webView ?: createSlotWebView(context.applicationContext, slot).also {
            slot.webView = it
        }
        (wv.parent as? ViewGroup)?.removeView(wv)
        wv.setJsTouchLock(false)
        wv.setBackgroundColor(surfaceArgb)

        val bindGen = ++slot.bindGeneration
        slot.attached = true
        slot.callbacks = callbacks
        slot.snapshotKey = snapshotKey
        slot.heightDp = heightDp
        slot.lastUsedSeq = ++useClock

        val fullLoadTag = "$widgetKey|$loadKey"
        val alreadyLoaded = slot.loadTag == fullLoadTag && slot.pageLoadedOnce
        if (alreadyLoaded) {
            if (isForeground) {
                wv.onResume()
            } else {
                wv.onPause()
            }
            return AcquiredWidgetWebView(
                webView = wv,
                slotId = slot.id,
                bindGeneration = bindGen,
                alreadyLoaded = true,
            )
        }

        slot.loadTag = fullLoadTag
        slot.pageLoadedOnce = false
        wv.scrollTo(0, 0)
        wv.stopLoading()
        if (isForeground) {
            wv.onResume()
        } else {
            wv.onPause()
        }
        wv.loadDataWithBaseURL(WIDGET_BASE_URL, preparedHtml, "text/html", "UTF-8", null)
        return AcquiredWidgetWebView(
            webView = wv,
            slotId = slot.id,
            bindGeneration = bindGen,
            alreadyLoaded = false,
        )
    }

    internal fun updateBoundState(
        slotId: Int,
        bindGeneration: Int,
        snapshotKey: String,
        heightDp: Int,
        surfaceArgb: Int,
        loadKey: String,
        widgetKey: String,
        preparedHtml: String,
        callbacks: WidgetWebViewCallbacks,
        onReloadStarted: () -> Unit,
    ) {
        val slot = slots.getOrNull(slotId) ?: return
        if (slot.bindGeneration != bindGeneration) return
        val wv = slot.webView ?: return
        slot.callbacks = callbacks
        slot.snapshotKey = snapshotKey
        slot.heightDp = heightDp
        wv.setBackgroundColor(surfaceArgb)

        val fullLoadTag = "$widgetKey|$loadKey"
        if (slot.loadTag != fullLoadTag) {
            slot.loadTag = fullLoadTag
            slot.pageLoadedOnce = false
            wv.setJsTouchLock(false)
            wv.scrollTo(0, 0)
            wv.stopLoading()
            onReloadStarted()
            wv.loadDataWithBaseURL(WIDGET_BASE_URL, preparedHtml, "text/html", "UTF-8", null)
        }
    }

    internal fun captureCurrentSnapshot(widgetKey: String, snapshotKey: String) {
        val slot = findSlotByWidget(widgetKey) ?: return
        val wv = slot.webView ?: return
        if (!slot.attached) return
        captureAndStore(snapshotKey, wv, slot.heightDp, persistToDisk = true)
    }

    internal fun detachWebView(
        slotId: Int,
        bindGeneration: Int,
        widgetKey: String,
        webView: WebView,
    ) {
        val slot = slots.getOrNull(slotId) ?: return
        if (slot.bindGeneration != bindGeneration || slot.webView !== webView) return

        // Capture synchronously while WebView is still laid out; do NOT mutate Compose state
        // (snapshotVersion / activeWidgetKeys) during dispose to avoid LayoutNode crashes.
        val snapKey = slot.snapshotKey
        if (snapKey != null && slot.pageLoadedOnce) {
            captureViaSoftwareDraw(webView)?.let { bmp ->
                snapshotCache.put(
                    snapKey,
                    CachedWidgetSnapshot(
                        imageBitmap = bmp.asImageBitmap(),
                        widthPx = bmp.width,
                        heightPx = bmp.height,
                        contentHeightDp = slot.heightDp,
                        byteCount = bmp.allocationByteCount,
                    ),
                )
                diskCache?.writeAsync(snapKey, bmp, slot.heightDp)
            }
        }

        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.setJsTouchLock(false)
        if (!slot.pageLoadedOnce) {
            webView.stopLoading()
        }
        webView.onPause()
        slot.attached = false
        slot.callbacks = null
        // Intentionally preserve slot.boundWidgetKey, slot.loadTag, and slot.pageLoadedOnce
        // so scrolling back to this widget re-attaches in 0ms with DOM & JS state intact.
    }

    fun release() {
        registeredCandidates.clear()
        activeWidgetKeys = emptySet()
        lastExplicitKey = null
        val toDestroy = slots.toList()
        slots.clear()
        for (slot in toDestroy) {
            slot.callbacks = null
            slot.attached = false
            slot.boundWidgetKey = null
            val wv = slot.webView ?: continue
            slot.webView = null
            try {
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.onPause()
                wv.stopLoading()
                wv.loadUrl("about:blank")
                wv.clearHistory()
                wv.removeAllViews()
                wv.destroy()
            } catch (_: Throwable) {
            }
        }
    }

    private fun selectDesiredVisibleKeys(uniqueVisible: List<String>): Set<String> {
        if (uniqueVisible.size <= maxSlots) {
            return LinkedHashSet(uniqueVisible)
        }
        val selected = LinkedHashSet<String>(maxSlots)
        val explicit = lastExplicitKey
        if (explicit != null && explicit in uniqueVisible) {
            selected.add(explicit)
        }
        // Prefer widgets that already own warm slots to avoid needless slot churn.
        for (key in uniqueVisible) {
            if (selected.size >= maxSlots) break
            if (findSlotByWidget(key) != null) {
                selected.add(key)
            }
        }
        for (key in uniqueVisible) {
            if (selected.size >= maxSlots) break
            selected.add(key)
        }
        return selected
    }

    /**
     * Ensures [widgetKey] owns a slot, returning the evicted widget key if an existing slot
     * had to be reassigned from another widget.
     */
    private fun ensureSlotFor(widgetKey: String, protectedKeys: Set<String>): String? {
        findSlotByWidget(widgetKey)?.let { existing ->
            existing.lastUsedSeq = ++useClock
            return null
        }

        if (slots.size < maxSlots) {
            val fresh = WebViewSlot(id = slots.size).apply {
                boundWidgetKey = widgetKey
                lastUsedSeq = ++useClock
            }
            slots.add(fresh)
            return null
        }

        val victim = pickEvictionCandidate(protectedKeys)
        val evictedKey = victim.boundWidgetKey
        if (victim.attached && victim.webView != null && victim.snapshotKey != null && victim.pageLoadedOnce) {
            captureAndStore(victim.snapshotKey!!, victim.webView!!, victim.heightDp, persistToDisk = true)
        }
        victim.boundWidgetKey = widgetKey
        victim.loadTag = null
        victim.pageLoadedOnce = false
        victim.callbacks = null
        victim.snapshotKey = null
        victim.lastUsedSeq = ++useClock
        return evictedKey
    }

    private fun pickEvictionCandidate(protectedKeys: Set<String>): WebViewSlot {
        slots.firstOrNull { it.boundWidgetKey == null }?.let { return it }
        val unprotected = slots.filter { it.boundWidgetKey !in protectedKeys }
        val poolToPick = unprotected.ifEmpty { slots }
        // Evict offscreen (unattached) warm slots first in strict LRU order, then attached LRU.
        return poolToPick
            .filter { !it.attached }
            .minByOrNull { it.lastUsedSeq }
            ?: poolToPick.minBy { it.lastUsedSeq }
    }

    private fun findSlotByWidget(widgetKey: String): WebViewSlot? =
        slots.firstOrNull { it.boundWidgetKey == widgetKey }

    private fun pauseUnattachedSlots() {
        for (slot in slots) {
            if (!slot.attached) {
                slot.webView?.onPause()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createSlotWebView(appContext: Context, slot: WebViewSlot): WidgetTouchWebView {
        val handler = mainHandler ?: Handler(Looper.getMainLooper())
        return WidgetTouchWebView(appContext).apply {
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                setSupportMultipleWindows(false)
                builtInZoomControls = false
                displayZoomControls = false
                useWideViewPort = true
                loadWithOverviewMode = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            addJavascriptInterface(
                SlotWidgetBridge(
                    mainHandler = handler,
                    onTouchLock = { locked -> setJsTouchLock(locked) },
                    callbacksProvider = { slot.callbacks },
                ),
                WIDGET_JS_BRIDGE_NAME,
            )
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean = !isAllowedWidgetRequestUrl(request?.url?.toString())

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? = interceptWidgetRequest(appContext, request)

                override fun onPageFinished(view: WebView?, url: String?) {
                    val genAtFinish = slot.bindGeneration
                    val keyAtFinish = slot.boundWidgetKey ?: return
                    val wv = view ?: return
                    slot.pageLoadedOnce = true

                    // Wait for Chromium to commit the new page's first visual frame before hiding
                    // the snapshot overlay so reusing a slot never flashes the evicted widget.
                    var readyNotified = false
                    fun notifyReadyOnce() {
                        if (readyNotified || slot.bindGeneration != genAtFinish) return
                        readyNotified = true
                        slot.callbacks?.onPageReady()
                    }
                    wv.postVisualStateCallback(
                        genAtFinish.toLong(),
                        object : WebView.VisualStateCallback() {
                            override fun onComplete(requestId: Long) {
                                notifyReadyOnce()
                            }
                        },
                    )
                    wv.postDelayed({ notifyReadyOnce() }, 180L)

                    wv.postDelayed({
                        if (slot.bindGeneration == genAtFinish && wv.isAttachedToWindow) {
                            val snapKey = slot.snapshotKey ?: return@postDelayed
                            val captured = captureAndStore(snapKey, wv, slot.heightDp, persistToDisk = true)
                            if (captured) {
                                slot.callbacks?.onSnapshotCaptured()
                                releaseOneShotWidget(keyAtFinish)
                            }
                        }
                    }, 350L)
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (request?.isForMainFrame == true) {
                        val genAtError = slot.bindGeneration
                        val keyAtError = slot.boundWidgetKey
                        slot.callbacks?.onScriptError(error?.description?.toString() ?: "页面加载失败")
                        slot.callbacks?.onPageReady()
                        if (keyAtError != null && slot.bindGeneration == genAtError) {
                            releaseOneShotWidget(keyAtError)
                        }
                    }
                }
            }
        }
    }

    private fun captureAndStore(
        snapshotKey: String,
        webView: WebView,
        heightDp: Int,
        persistToDisk: Boolean,
    ): Boolean {
        // Always capture from the WebView itself rather than PixelCopy(window), because
        // window captures bake in overlapping Compose UI (like the floating input bar)
        // and stretch vertically when the WebView extends past the window bounds.
        val bitmap = captureViaSoftwareDraw(webView) ?: return false
        snapshotCache.put(
            snapshotKey,
            CachedWidgetSnapshot(
                imageBitmap = bitmap.asImageBitmap(),
                widthPx = bitmap.width,
                heightPx = bitmap.height,
                contentHeightDp = heightDp,
                byteCount = bitmap.allocationByteCount,
            ),
        )
        if (persistToDisk) {
            diskCache?.writeAsync(snapshotKey, bitmap, heightDp)
        }
        snapshotVersion++
        return true
    }
}

private fun captureViaSoftwareDraw(webView: WebView): Bitmap? = runCatching {
    val w = webView.width
    val h = webView.height
    if (w <= 0 || h <= 0) return null
    val scale = if (h > WIDGET_SNAPSHOT_MAX_HEIGHT_PX) {
        WIDGET_SNAPSHOT_MAX_HEIGHT_PX.toFloat() / h.toFloat()
    } else {
        1f
    }
    val targetW = (w * scale).toInt().coerceAtLeast(1)
    val targetH = (h * scale).toInt().coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    if (scale != 1f) {
        canvas.scale(scale, scale)
    }
    webView.draw(canvas)
    bitmap
}.getOrNull()

private class ByteBoundedLruCache<K, V>(
    private val maxBytes: Int,
    private val sizeOf: (V) -> Int,
) {
    private val map = LinkedHashMap<K, V>(16, 0.75f, true)
    private var currentBytes = 0

    @Synchronized
    fun get(key: K): V? = map[key]

    @Synchronized
    fun put(key: K, value: V) {
        map.remove(key)?.let { prev -> currentBytes -= sizeOf(prev) }
        val entryBytes = sizeOf(value)
        map[key] = value
        currentBytes += entryBytes
        val iter = map.entries.iterator()
        while (currentBytes > maxBytes && iter.hasNext()) {
            val eldest = iter.next()
            currentBytes -= sizeOf(eldest.value)
            iter.remove()
        }
    }

    @Synchronized
    fun remove(key: K) {
        map.remove(key)?.let { prev -> currentBytes -= sizeOf(prev) }
    }
}

val LocalWidgetWebViewPool = staticCompositionLocalOf<WidgetWebViewPool?> { null }
