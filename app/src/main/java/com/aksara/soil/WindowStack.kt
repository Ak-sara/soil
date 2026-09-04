package com.aksara.soil

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.aksara.soil.bridge.SoilBridge
import com.aksara.soil.capability.PlantResolver
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs

/**
 * The screen's root view AND the ordered stack of full-screen windows.
 *
 * A `FrameLayout` that WebViews are added straight into. The first window ever
 * created is the launcher and is never closed — tracked by id ([launcherId]),
 * not by position, since selecting it from Mission Control moves it like any
 * other window. Only the top window is visible; the rest stay attached (and
 * their JS keeps running) so returning to a Plant resumes its exact state. Each
 * window is a WebView wrapped in a SwipeRefreshLayout for pull-to-reload.
 *
 * It also claims any 3-finger gesture before the WebViews can see it (so 3 fingers
 * never pinch-zoom) and fires [onThreeFingerSwipeUp] on an upward drag — the
 * Mission Control trigger.
 */
class WindowStack(
    private val activity: Activity,
    private val resolver: PlantResolver,
    private val webRoot: File,
    private val shim: String,
) : FrameLayout(activity) {

    private class Win(val id: Int, val host: SwipeRefreshLayout, val web: WebView) {
        var snapshot: Bitmap? = null
        var hotReload = true

        /**
         * Cached on the UI thread in onPageFinished. missionJson() runs on a
         * WebView binder thread and must NOT touch web.title / web.url there
         * (Android throws "WebView method called on wrong thread").
         */
        var title: String = "…"

        /** Webroot dir of the loaded page ("settings", "howTo", "" for the launcher). */
        @Volatile var plant: String = ""
    }

    private val windows = ArrayList<Win>()
    private var nextId = 1

    /**
     * The launcher's stable id. Captured once, from the first window ever
     * created — NOT re-derived from position, because [selectById] (tapping
     * the launcher's own card in Mission Control to switch back to it) moves
     * it out of index 0 like any other window.
     */
    private var launcherId = -1

    /** Notified after any reorder so an overlay can re-raise itself. */
    var onStackChanged: (() -> Unit)? = null

    /** Mission Control asked to close itself (card tapped, background tapped). */
    var onMissionDismiss: (() -> Unit)? = null

    /** Window list changed while Mission Control is open (a card was closed). */
    var onMissionInvalidate: (() -> Unit)? = null

    /** Three fingers dragged upward — open Mission Control. */
    var onThreeFingerSwipeUp: (() -> Unit)? = null

    /** Bridges a Plant's `<input type="file">` to the system SAF picker. */
    var onPickFiles: ((android.webkit.WebChromeClient.FileChooserParams, android.webkit.ValueCallback<Array<android.net.Uri>>) -> Unit)? = null

    fun size(): Int = windows.size

    fun top(): WebView? = windows.lastOrNull()?.web

    fun open(url: String): WebView = newWindow().also { it.loadUrl(url) }

    /** Create + attach a window without loading; the transport loads the target URL. */
    fun openBlank(): WebView = newWindow()

    /** A configured WebView that is NOT part of the stack (used for the Mission Control overlay). */
    fun newDetached(url: String): WebView = createWebView().also { it.loadUrl(url) }

    fun closeTop(): Boolean {
        if (windows.size <= 1) return false
        val topWin = windows.last()
        if (topWin.id == launcherId) return false
        remove(topWin)
        return true
    }

    fun close(view: WebView) {
        val index = windows.indexOfFirst { it.web === view }
        if (index < 0 || windows[index].id == launcherId) return
        remove(windows[index])
    }

    fun destroyAll() {
        windows.forEach {
            removeView(it.host)
            it.web.destroyCleanly()
            it.snapshot?.recycle()
        }
        windows.clear()
    }

    fun stopRefresh(view: WebView) {
        windows.firstOrNull { it.web === view }?.host?.isRefreshing = false
    }

    fun setHotReload(view: WebView, enabled: Boolean) {
        windows.firstOrNull { it.web === view }?.hotReload = enabled
    }

    /** Reload the visible Plant on a webroot change, unless it opted out. */
    fun reloadTopIfEnabled() {
        windows.lastOrNull()?.takeIf { it.hotReload }?.web?.reload()
    }

    // --- Mission Control --------------------------------------------------

    fun snapshotTop() {
        windows.lastOrNull()?.let { it.snapshot = capture(it.web) ?: it.snapshot }
    }

    /**
     * `[{id, title, thumb}]` newest first; thumb is a JPEG data URI or null.
     * Called from a WebView binder thread (window.Soil.mission.data) — only
     * reads cached fields, never live WebView state.
     */
    fun missionJson(): String = try {
        val arr = JSONArray()
        windows.asReversed().forEach { win ->
            arr.put(
                JSONObject().apply {
                    put("id", win.id)
                    put("title", win.title)
                    put("thumb", win.snapshot?.let { dataUri(it) } ?: JSONObject.NULL)
                    put("isLauncher", win.id == launcherId)
                },
            )
        }
        arr.toString()
    } catch (_: Exception) {
        "[]"
    }

    fun selectById(id: Int) {
        val index = windows.indexOfFirst { it.id == id }
        if (index < 0) return
        snapshotTop()
        windows.add(windows.removeAt(index))
        applyVisibility()
    }

    fun closeById(id: Int) {
        if (id == launcherId) return
        val index = windows.indexOfFirst { it.id == id }
        if (index < 0) return
        remove(windows[index])
    }

    // --- internals -----------------------------------------------------

    /** Refresh a window's cached title + owning Plant. Called on the UI thread from onPageFinished. */
    private fun captureTitle(view: WebView) {
        val win = windows.firstOrNull { it.web === view } ?: return
        win.title = view.title?.takeIf { it.isNotBlank() && !it.startsWith("http") }
            ?: view.url?.removePrefix("https://localhost/")?.trim('/')?.ifEmpty { "launcher" }
            ?: "plant"
        win.plant = view.url
            ?.substringAfter("://localhost/", "")
            ?.substringBefore('/')
            ?.substringBefore('?')
            ?: ""
    }

    /** The webroot dir that owns [view] ("" = launcher). Safe to read from a binder thread. */
    fun plantIdOf(view: WebView): String =
        try { windows.firstOrNull { it.web === view }?.plant ?: "" } catch (_: Exception) { "" }

    private fun newWindow(): WebView {
        snapshotTop()
        val web = createWebView()
        // Only offer pull-to-reload when the WebView is genuinely scrolled to the
        // very top, and only after a deliberate long pull — otherwise a normal
        // "scroll back up to the top" flick trips the spinner.
        val host = object : SwipeRefreshLayout(activity) {
            override fun canChildScrollUp(): Boolean = web.scrollY > 0
        }.apply {
            setColorSchemeColors(0xFF4CAF50.toInt())
            setProgressBackgroundColorSchemeColor(0xFF161A16.toInt())
            setProgressViewOffset(false, 0, (72 * resources.displayMetrics.density).toInt())
            setDistanceToTriggerSync((130 * resources.displayMetrics.density).toInt())
            // Off by default — it stole one-finger scroll at the top of a page,
            // and the file-watcher already auto-reloads during dev. A Plant that
            // wants a manual reload gesture calls Soil.pullToRefresh(true).
            isEnabled = false
            addView(web, FrameLayout.LayoutParams(MATCH, MATCH))
            setOnRefreshListener { web.reload() }
        }
        addView(host, FrameLayout.LayoutParams(MATCH, MATCH))
        val win = Win(nextId++, host, web)
        if (windows.isEmpty()) launcherId = win.id
        windows.add(win)
        applyVisibility()
        return web
    }

    private fun remove(win: Win) {
        windows.remove(win)
        removeView(win.host)
        win.web.destroyCleanly()
        win.snapshot?.recycle()
        win.snapshot = null
        applyVisibility()
    }

    private fun applyVisibility() {
        windows.forEachIndexed { i, win ->
            win.host.visibility = if (i == windows.lastIndex) View.VISIBLE else View.INVISIBLE
        }
        windows.lastOrNull()?.host?.apply {
            bringToFront()
            requestFocus()
        }
        onStackChanged?.invoke()
    }

    private fun capture(web: WebView): Bitmap? {
        if (web.width <= 0 || web.height <= 0) return null
        return try {
            val scale = 520f / web.width
            val w = (web.width * scale).toInt().coerceAtLeast(1)
            val h = (web.height * scale).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            val canvas = Canvas(bitmap)
            canvas.scale(scale, scale)
            web.draw(canvas)
            bitmap
        } catch (_: Exception) {
            null
        }
    }

    private fun dataUri(bitmap: Bitmap): String {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 68, out)
        return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        val view = WebView(activity)
        view.setBackgroundColor(Color.BLACK)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            // Pinch-to-zoom on, no on-screen +/- buttons. A Plant that doesn't
            // want it sets user-scalable=no in its own viewport meta.
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = "$userAgentString Soil/${BuildConfig.VERSION_NAME}"
        }
        view.webViewClient = SoilWebViewClient(resolver, shim) { finished ->
            stopRefresh(finished)
            captureTitle(finished)
        }
        view.webChromeClient = SoilChromeClient(this) { params, cb ->
            onPickFiles?.invoke(params, cb) ?: cb.onReceiveValue(null)
        }
        view.addJavascriptInterface(SoilBridge(activity, this, webRoot, view), "SoilNative")

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(view, shim, setOf("*"))
        }
        return view
    }

    // --- 3-finger swipe-up → Mission Control ---------------------------------
    // Handled in dispatchTouchEvent (not onInterceptTouchEvent) so it still works
    // after the WebView has called requestDisallowInterceptTouchEvent(true) for
    // its own scroll — otherwise the gesture only fires when all three fingers
    // land near-simultaneously.

    private var g3tracking = false
    private var g3fired = false
    private var g3startX = 0f
    private var g3startY = 0f
    private val g3threshold = 80f * resources.displayMetrics.density

    @SuppressLint("ClickableViewAccessibility")
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN ->
                if (ev.pointerCount >= 3) {
                    g3tracking = true
                    g3fired = false
                    g3startX = avg(ev, true)
                    g3startY = avg(ev, false)
                }
            MotionEvent.ACTION_MOVE ->
                if (g3tracking && !g3fired && ev.pointerCount >= 3) {
                    val dy = g3startY - avg(ev, false)          // upward = positive
                    val dx = abs(avg(ev, true) - g3startX)
                    if (dy > g3threshold && dy > dx * 1.5f) {
                        g3fired = true
                        onThreeFingerSwipeUp?.invoke()
                    }
                }
            MotionEvent.ACTION_POINTER_UP -> if (ev.pointerCount - 1 < 3) g3tracking = false
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> g3tracking = false
        }
        // Swallow the stream while 3 fingers are down so the page underneath
        // doesn't pinch-zoom / multi-scroll.
        return if (g3tracking) true else super.dispatchTouchEvent(ev)
    }

    private fun avg(ev: MotionEvent, x: Boolean): Float {
        var sum = 0f
        for (i in 0 until ev.pointerCount) sum += if (x) ev.getX(i) else ev.getY(i)
        return sum / ev.pointerCount
    }

    private companion object {
        const val MATCH = FrameLayout.LayoutParams.MATCH_PARENT
    }
}

private fun WebView.destroyCleanly() {
    stopLoading()
    loadUrl("about:blank")
    removeJavascriptInterface("SoilNative")
    webChromeClient = null
    destroy()
}
