package com.aksara.soil.ui

import android.content.Context
import android.view.MotionEvent
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Root view that hosts the window stack. It claims any 3-finger gesture before
 * the WebView can see it (so 3 fingers never pinch-zoom) and fires
 * [onThreeFingerSwipeUp] when those fingers are dragged upward — the
 * Mission Control trigger.
 */
class ShellContainer(context: Context) : FrameLayout(context) {

    var onThreeFingerSwipeUp: (() -> Unit)? = null

    private var tracking = false
    private var fired = false
    private var startX = 0f
    private var startY = 0f
    private val threshold = 90f * resources.displayMetrics.density

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN && ev.pointerCount == 3) {
            tracking = true
            fired = false
            startX = avg(ev, true)
            startY = avg(ev, false)
            return true // steal it from the children; no zoom
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!tracking) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!fired && ev.pointerCount >= 3) {
                    val dy = startY - avg(ev, false) // upward = positive
                    val dx = abs(avg(ev, true) - startX)
                    if (dy > threshold && dy > dx) {
                        fired = true
                        onThreeFingerSwipeUp?.invoke()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> tracking = false
            MotionEvent.ACTION_POINTER_UP -> if (ev.pointerCount <= 2) tracking = false
        }
        return true
    }

    private fun avg(ev: MotionEvent, x: Boolean): Float {
        var sum = 0f
        for (i in 0 until ev.pointerCount) sum += if (x) ev.getX(i) else ev.getY(i)
        return sum / ev.pointerCount
    }
}
