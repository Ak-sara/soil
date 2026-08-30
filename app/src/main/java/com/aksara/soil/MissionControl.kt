package com.aksara.soil

import android.webkit.WebView
import android.widget.FrameLayout

/**
 * Mission Control is `webroot/.mission/` rendered in a full-screen overlay WebView
 * on top of the window stack. It is not part of the stack's window list — it is
 * added and destroyed on demand.
 */
class MissionControl(private val stack: WindowStack) {

    private var view: WebView? = null

    val visible: Boolean get() = view != null

    /** Open if closed, close if open. */
    fun toggle() {
        if (visible) {
            hide()
            return
        }
        if (stack.size() < 1) return // no windows at all (shouldn't happen)
        stack.snapshotTop()
        val v = stack.newDetached("https://localhost/.mission/")
        stack.addView(
            v,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        v.bringToFront()
        view = v
    }

    fun hide() {
        view?.let {
            stack.removeView(it)
            it.destroy()
        }
        view = null
    }

    /** Keep the overlay in front after the stack reorders. */
    fun onStackChanged() {
        view?.bringToFront()
    }

    /** A card was closed: re-render the overlay (it stays open, showing the launcher at minimum). */
    fun refreshOrHide() {
        view?.evaluateJavascript("window.__soilMissionRefresh && window.__soilMissionRefresh()", null)
    }

    /** Reload the overlay on a webroot change; returns false if it is not showing. */
    fun reloadIfVisible(): Boolean {
        val v = view ?: return false
        v.reload()
        return true
    }
}
