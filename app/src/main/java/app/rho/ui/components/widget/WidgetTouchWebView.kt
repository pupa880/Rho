package app.rho.ui.components.widget

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.webkit.WebView
import kotlin.math.abs

/**
 * Custom WebView that cooperates with a parent Compose `LazyColumn` so dragging range sliders
 * or interactive canvases never gets hijacked by vertical list scrolling, while vertical drags
 * on passive areas still scroll the conversation naturally.
 */
@SuppressLint("ViewConstructor")
internal class WidgetTouchWebView(context: Context) : WebView(context) {
    init {
        overScrollMode = View.OVER_SCROLL_NEVER
    }

    // A tall WebView clipped by LazyColumn has a smaller Chromium visual viewport.
    // Native panning can offset that viewport even while window.scrollY remains zero.
    // Pin the root viewport here; DOM scroll containers and controls still receive touch events.
    override fun scrollTo(x: Int, y: Int) = super.scrollTo(0, 0)

    override fun onOverScrolled(scrollX: Int, scrollY: Int, clampedX: Boolean, clampedY: Boolean) {
        super.onOverScrolled(0, 0, false, false)
    }

    override fun onScrollChanged(left: Int, top: Int, oldLeft: Int, oldTop: Int) {
        if (left != 0 || top != 0) {
            super.scrollTo(0, 0)
            return
        }
        super.onScrollChanged(left, top, oldLeft, oldTop)
    }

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
