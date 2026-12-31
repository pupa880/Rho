package app.rho.ui.components.widget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.rho.core.model.WebPreviewNetworkPolicy
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val DEFAULT_MAX_WEBVIEW_SLOTS = 3
private const val WIDGET_SNAPSHOT_CACHE_MAX_BYTES = 16 * 1024 * 1024 // 16 MiB
private const val WIDGET_STATE_CACHE_MAX_ENTRIES = 64
private const val WIDGET_STATE_MAX_BYTES = 16 * 1024
private const val INITIAL_SNAPSHOT_DELAY_MS = 350L
private const val INTERACTION_SNAPSHOT_DELAY_MS = 1200L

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
)

internal interface WidgetWebViewCallbacks {
    fun onHeightCssPx(heightCssPx: Int)
    fun onScriptError(message: String)
    fun onStateJson(stateJson: String)
    fun onPageReady()
}

private class SlotWidgetBridge(
    private val mainHandler: Handler,
    private val onTouchLock: (Boolean) -> Unit,
    private val onEditorFocused: () -> Unit,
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
    fun onEditorFocus() {
        mainHandler.post { onEditorFocused() }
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
    var loadSequence: Long = 0L
    var expectedLoadUrl: String? = null
    var pageLoadedOnce: Boolean = false
    var bindGeneration: Int = 0
    var attached: Boolean = false
    var callbacks: WidgetWebViewCallbacks? = null
    var snapshotKey: String? = null
    var heightDp: Int = 0
    var preparation: Job? = null
    var pendingSnapshot: Job? = null
    var lastUsedSeq: Long = 0L

    fun cancelPendingWork() {
        preparation?.cancel()
        pendingSnapshot?.cancel()
        preparation = null
        pendingSnapshot = null
    }
}

/**
 * Fixed-capacity LRU pool of reusable [WidgetTouchWebView] instances (default 3 slots),
 * backed by an in-memory LRU snapshot cache and an async WebP disk cache.
 *
 * - Lazily creates at most [maxSlots] WebView instances for the entire chat lifetime and
 *   never destroys/recreates them on scroll or widget switching.
 * - Offscreen slots are paused and retain their DOM and interaction state for reuse.
 * - Only when a new widget arrives beyond [maxSlots] is the least-recently-used slot
 *   rebound and loaded inside the same existing WebView.
 */
@Stable
class WidgetWebViewPool(
    context: Context? = null,
    internal val maxSlots: Int = DEFAULT_MAX_WEBVIEW_SLOTS,
) {
    private val work = SupervisorJob()
    private val scope by lazy { CoroutineScope(work + Dispatchers.Main.immediate) }
    private val appContext = context?.applicationContext
    private val diskCache = appContext?.let { WidgetSnapshotDiskCache(it) }
    private val mainHandler: Handler? = if (appContext != null) Handler(Looper.getMainLooper()) else null

    var activeWidgetKeys by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Incremented whenever a snapshot is written so inactive cards observing updates re-read it. */
    private var snapshotVersion by mutableIntStateOf(0)

    /** Incremented when candidate cards mount/unmount so viewport sync re-evaluates immediately. */
    var candidateVersion by mutableIntStateOf(0)
        private set

    // The IME can stay open when focus moves between fields in the same WebView.
    internal var editorFocusVersion by mutableIntStateOf(0)
        private set

    /** Active workspace root for same-origin local media serving inside inline WebViews. */
    @Volatile
    private var workspaceRoot: File? = null

    /** Active external network policy mirrored for WebView IO-thread request interception. */
    @Volatile
    private var activeNetworkPolicy: WebPreviewNetworkPolicy = WebPreviewNetworkPolicy.ASK

    /** Compose-observable policy mirror so live cards update CSP and reload when settings change. */
    var networkPolicy by mutableStateOf(WebPreviewNetworkPolicy.ASK)
        private set

    /** Incremented whenever a per-widget network permission decision changes. */
    var networkDecisionVersion by mutableIntStateOf(0)
        private set

    /** Pending user confirmation dialog when a widget tries to access external HTTP(S) under ASK. */
    var pendingNetworkPrompt by mutableStateOf<WebNetworkPermissionPrompt?>(null)
        private set

    private val networkDecisions = ConcurrentHashMap<String, Boolean>()
    private val widgetTitles = ConcurrentHashMap<String, String>()
    private val queuedPromptHosts = LinkedHashMap<String, LinkedHashSet<String>>()

    internal val slots = mutableListOf<WebViewSlot>()
    private val registeredCandidates = LinkedHashMap<String, Boolean>() // widgetKey -> keepLive
    private var useClock: Long = 0L
    private var lastExplicitKey: String? = null
    private var isForeground: Boolean = true
    private val scrolling = MutableStateFlow(false)

    internal fun setScrolling(active: Boolean) {
        scrolling.value = active
    }

    private val snapshotCache = ByteBoundedLruCache<String, CachedWidgetSnapshot>(
        maxBytes = WIDGET_SNAPSHOT_CACHE_MAX_BYTES,
        sizeOf = { it.byteCount.coerceAtLeast(1) },
    )

    private val widgetStates = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > WIDGET_STATE_CACHE_MAX_ENTRIES
    }

    fun isWidgetActive(widgetKey: String): Boolean = widgetKey in activeWidgetKeys

    fun networkDecisionFor(widgetKey: String): Boolean? = networkDecisions[widgetKey]

    /**
     * Synchronizes active conversation workspace directory and user network policy without
     * destroying warm WebView slots.
     */
    fun updateEnvironment(
        workspaceDir: File?,
        policy: WebPreviewNetworkPolicy,
    ) {
        workspaceRoot = workspaceDir
        if (activeNetworkPolicy != policy) {
            activeNetworkPolicy = policy
            networkPolicy = policy
            networkDecisions.clear()
            queuedPromptHosts.clear()
            pendingNetworkPrompt = null
            val mixedMode = if (policy == WebPreviewNetworkPolicy.BLOCK) {
                WebSettings.MIXED_CONTENT_NEVER_ALLOW
            } else {
                WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            }
            for (slot in slots) {
                slot.webView?.settings?.mixedContentMode = mixedMode
            }
            networkDecisionVersion++
        }
    }

    /** Applies the user's allow/deny decision for the currently displayed network prompt. */
    fun respondToNetworkPrompt(allow: Boolean) {
        val current = pendingNetworkPrompt ?: return
        networkDecisions[current.componentKey] = allow
        queuedPromptHosts.remove(current.componentKey)
        if (allow) {
            findSlotByWidget(current.componentKey)?.snapshotKey?.let(::invalidateSnapshot)
            networkDecisionVersion++
        }
        promoteNextNetworkPrompt()
    }

    private fun recordExternalNetworkAttempt(widgetKey: String, host: String) {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty()) return
        mainHandler?.post {
            if (activeNetworkPolicy != WebPreviewNetworkPolicy.ASK) return@post
            if (networkDecisions.containsKey(widgetKey)) return@post
            val current = pendingNetworkPrompt
            if (current != null && current.componentKey == widgetKey) {
                if (cleanHost !in current.hosts) {
                    pendingNetworkPrompt = current.copy(hosts = current.hosts + cleanHost)
                }
                return@post
            }
            val hostSet = queuedPromptHosts.getOrPut(widgetKey) { LinkedHashSet() }
            hostSet.add(cleanHost)
            if (current == null) {
                promoteNextNetworkPrompt()
            }
        }
    }

    private fun promoteNextNetworkPrompt() {
        val iter = queuedPromptHosts.entries.iterator()
        while (iter.hasNext()) {
            val (key, hosts) = iter.next()
            if (networkDecisions.containsKey(key) || hosts.isEmpty()) {
                iter.remove()
                continue
            }
            pendingNetworkPrompt = WebNetworkPermissionPrompt(
                componentKey = key,
                componentTitle = widgetTitles[key].orEmpty(),
                hosts = hosts.toList(),
            )
            return
        }
        pendingNetworkPrompt = null
    }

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
        val previous = synchronized(widgetStates) { widgetStates.put(key, stateJson) }
        if (previous != stateJson) {
            findSlotByWidget(key)?.let { scheduleSnapshot(it, delayMs = INTERACTION_SNAPSHOT_DELAY_MS) }
        }
    }

    fun clearState(key: String) {
        synchronized(widgetStates) {
            widgetStates.remove(key)
        }
    }

    // A recycled LazyColumn item loses its remember state, but its live DOM may still
    // have the same dimensions and never emit another ResizeObserver notification.
    internal fun restoredHeightDp(widgetKey: String, snapshotKey: String): Int? =
        findSlotByWidget(widgetKey)?.takeIf { it.snapshotKey == snapshotKey && it.pageLoadedOnce }
            ?.heightDp?.takeIf { it > 0 } ?: getSnapshot(snapshotKey)?.contentHeightDp

    fun getSnapshot(snapshotKey: String): CachedWidgetSnapshot? = snapshotCache.get(snapshotKey)

    /**
     * Reads the cached snapshot for [snapshotKey], subscribing to pool snapshot updates ONLY when
     * [observeUpdates] is true (e.g. inactive placeholder or source-overlay transition).
     * Passing `observeUpdates = false` while a live WebView is active guarantees background
     * snapshot captures never recompose active cards during user interaction.
     */
    @Composable
    fun rememberSnapshot(
        snapshotKey: String,
        observeUpdates: Boolean,
        diskFallback: CachedWidgetSnapshot? = null,
    ): CachedWidgetSnapshot? = if (observeUpdates) {
        remember(snapshotVersion, snapshotKey, diskFallback) {
            if (snapshotKey.isNotEmpty()) getSnapshot(snapshotKey) ?: diskFallback else diskFallback
        }
    } else {
        remember(snapshotKey, diskFallback) {
            if (snapshotKey.isNotEmpty()) getSnapshot(snapshotKey) ?: diskFallback else diskFallback
        }
    }

    suspend fun loadDiskSnapshotIfMissing(snapshotKey: String): CachedWidgetSnapshot? {
        snapshotCache.get(snapshotKey)?.let { return it }
        val loaded = diskCache?.read(snapshotKey) ?: return null
        snapshotCache.put(snapshotKey, loaded)
        snapshotVersion++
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
            if (activeWidgetKeys.isNotEmpty()) {
                activeWidgetKeys = emptySet()
            }
            pauseUnattachedSlots()
            return
        }

        val desired = selectDesiredVisibleKeys(uniqueVisible)
        for (key in desired) {
            ensureSlotFor(key, protectedKeys = desired)
        }
        if (activeWidgetKeys != desired) {
            activeWidgetKeys = desired
        }
        pauseUnattachedSlots()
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
        widgetTitle: String = "",
        snapshotKey: String,
        heightDp: Int,
        surfaceArgb: Int,
        page: WidgetPage,
        loadKey: String,
        callbacks: WidgetWebViewCallbacks,
        warmThemeScript: String? = null,
    ): AcquiredWidgetWebView {
        if (widgetTitle.isNotBlank()) {
            widgetTitles[widgetKey] = widgetTitle
        }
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

        slot.cancelPendingWork()
        val bindGen = ++slot.bindGeneration
        slot.attached = true
        slot.callbacks = callbacks
        slot.snapshotKey = snapshotKey
        slot.heightDp = heightDp
        slot.lastUsedSeq = ++useClock

        val fullLoadTag = "$widgetKey|$loadKey"
        val alreadyLoaded = slot.loadTag == fullLoadTag && slot.pageLoadedOnce
        if (isForeground) wv.onResume() else wv.onPause()
        if (alreadyLoaded) {
            // Apply latest theme tokens BEFORE awaiting visual frame so a warm WebView never
            // flashes stale light/dark colors after an offscreen theme switch.
            if (!warmThemeScript.isNullOrEmpty()) {
                wv.evaluateJavascript(warmThemeScript, null)
            }
            // A warm WebView retains the DOM, but its new surface has no pixels yet.
            wv.post {
                if (slot.attached && slot.bindGeneration == bindGen && slot.loadTag == fullLoadTag) {
                    awaitVisualFrame(slot, wv)
                }
            }
        } else {
            loadPage(slot, wv, fullLoadTag, page)
        }
        return AcquiredWidgetWebView(wv, slot.id, bindGen)
    }

    private fun loadPage(slot: WebViewSlot, wv: WidgetTouchWebView, tag: String, page: WidgetPage) {
        slot.cancelPendingWork()
        val seq = ++slot.loadSequence
        val loadUrl = "${WIDGET_BASE_URL}?gen=$seq"
        slot.loadTag = tag
        slot.expectedLoadUrl = loadUrl
        slot.pageLoadedOnce = false
        wv.setJsTouchLock(false)
        wv.scrollTo(0, 0)
        wv.stopLoading()
        slot.preparation = scope.launch {
            val html = withContext(Dispatchers.Default) { page.prepare() }
            if (slot.loadSequence == seq && slot.expectedLoadUrl == loadUrl) {
                wv.loadDataWithBaseURL(loadUrl, html, "text/html", "UTF-8", null)
            }
        }
    }

    internal fun updateBoundState(
        slotId: Int,
        bindGeneration: Int,
        snapshotKey: String,
        heightDp: Int,
        surfaceArgb: Int,
        loadKey: String,
        widgetKey: String,
        page: WidgetPage,
        callbacks: WidgetWebViewCallbacks,
        onReloadStarted: () -> Unit,
    ) {
        val slot = slots.getOrNull(slotId) ?: return
        if (slot.bindGeneration != bindGeneration) return
        val wv = slot.webView ?: return
        slot.callbacks = callbacks
        val resized = slot.heightDp != heightDp || slot.snapshotKey != snapshotKey
        slot.snapshotKey = snapshotKey
        slot.heightDp = heightDp
        if (resized && slot.pageLoadedOnce) {
            scheduleSnapshot(slot, delayMs = INTERACTION_SNAPSHOT_DELAY_MS)
        }
        wv.setBackgroundColor(surfaceArgb)

        val fullLoadTag = "$widgetKey|$loadKey"
        if (slot.loadTag != fullLoadTag) {
            onReloadStarted()
            loadPage(slot, wv, fullLoadTag, page)
        }
    }

    private fun awaitVisualFrame(slot: WebViewSlot, wv: WebView, fresh: Boolean = false) {
        val generation = slot.bindGeneration
        val tag = slot.loadTag
        var ready = false
        fun showPage() {
            if (ready || !slot.attached || slot.bindGeneration != generation || slot.loadTag != tag) return
            ready = true
            slot.callbacks?.onPageReady()
            if (fresh || slot.snapshotKey?.let(::getSnapshot) == null) {
                scheduleSnapshot(slot)
            }
        }
        wv.postVisualStateCallback(generation.toLong(), object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                // Chromium guarantees the *next* draw contains the requested visual state.
                wv.postOnAnimation { wv.postOnAnimation { showPage() } }
            }
        })
        wv.postDelayed({ showPage() }, 350L)
    }

    // Never draw a software bitmap during lazy item disposal. Apart from blocking the
    // scroll frame, an offscreen WebView may already have discarded its canvas layer.
    private fun scheduleSnapshot(slot: WebViewSlot, delayMs: Long = INITIAL_SNAPSHOT_DELAY_MS) {
        slot.pendingSnapshot?.cancel()
        slot.pendingSnapshot = scope.launch {
            delay(delayMs)
            scrolling.first { !it }
            val wv = slot.webView ?: return@launch
            val key = slot.boundWidgetKey ?: return@launch
            val snapshotKey = slot.snapshotKey ?: return@launch
            if (!slot.attached || !slot.pageLoadedOnce || !wv.isShown) return@launch
            val height = slot.heightDp
            val bitmap = captureWidgetPreview(wv) ?: return@launch
            storeSnapshot(snapshotKey, bitmap, height)
            releaseOneShotWidget(key)
        }
    }

    internal fun detachWebView(
        slotId: Int,
        bindGeneration: Int,
        webView: WebView,
    ) {
        val slot = slots.getOrNull(slotId) ?: return
        if (slot.bindGeneration != bindGeneration || slot.webView !== webView) return

        if (!slot.attached) return
        slot.cancelPendingWork()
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
        work.cancel()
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
        victim.cancelPendingWork()
        // Invalidate the evicted host's bindGeneration and detach immediately so late
        // updateBoundState / onPageFinished callbacks from the old widget cannot leak into the new one.
        victim.bindGeneration++
        victim.attached = false
        victim.webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.setJsTouchLock(false)
            wv.stopLoading()
            wv.onPause()
        }
        victim.heightDp = 0
        victim.boundWidgetKey = widgetKey
        victim.loadTag = null
        victim.expectedLoadUrl = null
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
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = if (activeNetworkPolicy == WebPreviewNetworkPolicy.BLOCK) {
                    WebSettings.MIXED_CONTENT_NEVER_ALLOW
                } else {
                    WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                }
            }
            addJavascriptInterface(
                SlotWidgetBridge(
                    mainHandler = handler,
                    onTouchLock = { locked -> setJsTouchLock(locked) },
                    onEditorFocused = { if (slot.attached && hasFocus()) editorFocusVersion++ },
                    callbacksProvider = { slot.callbacks },
                ),
                WIDGET_JS_BRIDGE_NAME,
            )
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean = handleWidgetUrlLoading(appContext, request)

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                    val key = slot.boundWidgetKey
                    val decision = key?.let { networkDecisions[it] }
                    return interceptWidgetRequest(
                        context = appContext,
                        request = request,
                        workspaceRoot = workspaceRoot,
                        networkPolicy = activeNetworkPolicy,
                        sessionDecision = decision,
                        onExternalNetworkAttempt = key?.let { k ->
                            { host -> recordExternalNetworkAttempt(k, host) }
                        },
                    )
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    val wv = view ?: return
                    if (!slot.attached || slot.boundWidgetKey == null || slot.preparation?.isActive == true) return
                    val expectedUrl = slot.expectedLoadUrl
                    if (expectedUrl != null && url != null && url != expectedUrl) return
                    slot.pageLoadedOnce = true
                    awaitVisualFrame(slot, wv, fresh = true)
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

    private fun storeSnapshot(snapshotKey: String, bitmap: Bitmap, heightDp: Int) {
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
        diskCache?.writeAsync(snapshotKey, bitmap, heightDp)
        snapshotVersion++
    }
}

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
