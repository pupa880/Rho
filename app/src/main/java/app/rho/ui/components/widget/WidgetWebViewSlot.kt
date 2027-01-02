package app.rho.ui.components.widget

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.ui.graphics.ImageBitmap
import app.rho.core.model.WebPreviewNetworkPolicy
import java.io.File
import kotlinx.coroutines.Job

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

    fun detachAndPause() {
        if (!attached) return
        cancelPendingWork()
        webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.setJsTouchLock(false)
            if (!pageLoadedOnce) {
                wv.stopLoading()
            }
            wv.onPause()
        }
        attached = false
        callbacks = null
        // Intentionally preserve boundWidgetKey, loadTag, and pageLoadedOnce
        // so scrolling back to this widget re-attaches in 0ms with DOM & JS state intact.
    }

    fun evictAndRebind(widgetKey: String, useSeq: Long): String? {
        val evictedKey = boundWidgetKey
        cancelPendingWork()
        // Invalidate the evicted host's bindGeneration and detach immediately so late
        // updateBoundState / onPageFinished callbacks from the old widget cannot leak into the new one.
        bindGeneration++
        attached = false
        webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.setJsTouchLock(false)
            wv.stopLoading()
            wv.onPause()
        }
        heightDp = 0
        boundWidgetKey = widgetKey
        loadTag = null
        expectedLoadUrl = null
        pageLoadedOnce = false
        callbacks = null
        snapshotKey = null
        lastUsedSeq = useSeq
        return evictedKey
    }

    fun destroyWebView() {
        callbacks = null
        attached = false
        boundWidgetKey = null
        val wv = webView ?: return
        webView = null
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

internal class SlotWebViewHostCallbacks(
    val workspaceRootProvider: () -> File?,
    val networkPolicyProvider: () -> WebPreviewNetworkPolicy,
    val networkDecisionProvider: (widgetKey: String) -> Boolean?,
    val onExternalNetworkAttempt: (widgetKey: String, host: String) -> Unit,
    val onEditorFocused: () -> Unit,
    val onPageLoaded: (slot: WebViewSlot, webView: WebView) -> Unit,
    val onMainFrameError: (widgetKey: String) -> Unit,
)

@SuppressLint("SetJavaScriptEnabled")
internal fun createSlotWebView(
    appContext: Context,
    slot: WebViewSlot,
    mainHandler: Handler,
    host: SlotWebViewHostCallbacks,
): WidgetTouchWebView = WidgetTouchWebView(appContext).apply {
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
        mixedContentMode = if (host.networkPolicyProvider() == WebPreviewNetworkPolicy.BLOCK) {
            WebSettings.MIXED_CONTENT_NEVER_ALLOW
        } else {
            WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
    }
    addJavascriptInterface(
        SlotWidgetBridge(
            mainHandler = mainHandler,
            onTouchLock = { locked -> setJsTouchLock(locked) },
            onEditorFocused = { if (slot.attached && hasFocus()) host.onEditorFocused() },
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
            val decision = key?.let(host.networkDecisionProvider)
            return interceptWidgetRequest(
                context = appContext,
                request = request,
                workspaceRoot = host.workspaceRootProvider(),
                networkPolicy = host.networkPolicyProvider(),
                sessionDecision = decision,
                onExternalNetworkAttempt = key?.let { k ->
                    { hostName -> host.onExternalNetworkAttempt(k, hostName) }
                },
            )
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            val wv = view ?: return
            if (!slot.attached || slot.boundWidgetKey == null || slot.preparation?.isActive == true) return
            val expectedUrl = slot.expectedLoadUrl
            if (expectedUrl != null && url != null && url != expectedUrl) return
            slot.pageLoadedOnce = true
            host.onPageLoaded(slot, wv)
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
                    host.onMainFrameError(keyAtError)
                }
            }
        }
    }
}

internal fun awaitSlotVisualFrame(
    slot: WebViewSlot,
    wv: WebView,
    fresh: Boolean = false,
    hasCachedSnapshot: (String) -> Boolean,
    onScheduleSnapshot: (WebViewSlot) -> Unit,
) {
    val generation = slot.bindGeneration
    val tag = slot.loadTag
    var ready = false
    fun showPage() {
        if (ready || !slot.attached || slot.bindGeneration != generation || slot.loadTag != tag) return
        ready = true
        slot.callbacks?.onPageReady()
        if (fresh || slot.snapshotKey?.let(hasCachedSnapshot) != true) {
            onScheduleSnapshot(slot)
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

internal fun selectDesiredVisibleKeys(
    uniqueVisible: List<String>,
    maxSlots: Int,
    lastExplicitKey: String?,
    hasWarmSlot: (String) -> Boolean,
): Set<String> {
    if (uniqueVisible.size <= maxSlots) {
        return LinkedHashSet(uniqueVisible)
    }
    val selected = LinkedHashSet<String>(maxSlots)
    if (lastExplicitKey != null && lastExplicitKey in uniqueVisible) {
        selected.add(lastExplicitKey)
    }
    // Prefer widgets that already own warm slots to avoid needless slot churn.
    for (key in uniqueVisible) {
        if (selected.size >= maxSlots) break
        if (hasWarmSlot(key)) {
            selected.add(key)
        }
    }
    for (key in uniqueVisible) {
        if (selected.size >= maxSlots) break
        selected.add(key)
    }
    return selected
}

internal fun pickEvictionCandidate(
    slots: List<WebViewSlot>,
    protectedKeys: Set<String>,
): WebViewSlot {
    slots.firstOrNull { it.boundWidgetKey == null }?.let { return it }
    val unprotected = slots.filter { it.boundWidgetKey !in protectedKeys }
    val poolToPick = unprotected.ifEmpty { slots }
    // Evict offscreen (unattached) warm slots first in strict LRU order, then attached LRU.
    return poolToPick
        .filter { !it.attached }
        .minByOrNull { it.lastUsedSeq }
        ?: poolToPick.minBy { it.lastUsedSeq }
}

internal class ByteBoundedLruCache<K, V>(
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
