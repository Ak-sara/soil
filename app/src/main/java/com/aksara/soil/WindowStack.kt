package com.aksara.soil

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.Base64
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.aksara.soil.ui.ShellContainer
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Stack of full-screen windows. Index 0 is the launcher and is never closed.
 * Only the top window is visible; the rest stay attached (and their JS keeps
 * running) so returning to a Plant resumes its exact state. Each window is a
 * WebView wrapped in a SwipeRefreshLayout for pull-to-reload.
 */
class WindowStack(
    private val activity: Activity,
    private val container: ShellContainer,
    private val server: PlantServer,
) {
    private class Win(val id: Int, val host: SwipeRefreshLayout, val web: WebView) {
        var snapshot: Bitmap? = null
        var hotReload = true
    }

    private val windows = ArrayList<Win>()
    private var nextId = 1

    /** Notified after any reorder so an overlay can re-raise itself. */
    var onStackChanged: (() -> Unit)? = null

    /** Mission Control asked to close itself (card tapped, background tapped). */
    var onMissionDismiss: (() -> Unit)? = null

    /** Window list changed while Mission Control is open (a card was closed). */
    var onMissionInvalidate: (() -> Unit)? = null

    fun size(): Int = windows.size

    fun top(): WebView? = windows.lastOrNull()?.web

    fun open(url: String): WebView = newWindow().also { it.loadUrl(url) }

    /** Create + attach a window without loading; the transport loads the target URL. */
    fun openBlank(): WebView = newWindow()

    /** A configured WebView that is NOT part of the stack (used for the Mission Control overlay). */
    fun newDetached(url: String): WebView = createWebView().also { it.loadUrl(url) }

    fun closeTop(): Boolean {
        if (windows.size <= 1) return false
        remove(windows.last())
        return true
    }

    fun close(view: WebView) {
        val index = windows.indexOfFirst { it.web === view }
        if (index <= 0) return
        remove(windows[index])
    }

    fun destroyAll() {
        windows.forEach {
            container.removeView(it.host)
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

    /** `[{id, title, thumb}]` newest first; thumb is a JPEG data URI or null. */
    fun missionJson(): String {
        val arr = JSONArray()
        windows.asReversed().forEach { win ->
            arr.put(
                JSONObject().apply {
                    put("id", win.id)
                    put("title", titleOf(win))
                    put("thumb", win.snapshot?.let { dataUri(it) } ?: JSONObject.NULL)
                    put("isLauncher", windows.indexOf(win) == 0)
                },
            )
        }
        return arr.toString()
    }

    fun selectById(id: Int) {
        val index = windows.indexOfFirst { it.id == id }
        if (index < 0) return
        snapshotTop()
        windows.add(windows.removeAt(index))
        applyVisibility()
    }

    fun closeById(id: Int) {
        val index = windows.indexOfFirst { it.id == id }
        if (index <= 0) return
        remove(windows[index])
    }

    // --- internals -----------------------------------------------------

    private fun titleOf(win: Win): String =
        win.web.title?.takeIf { it.isNotBlank() && !it.startsWith("http") }
            ?: win.web.url?.removePrefix("https://localhost/")?.trim('/')?.ifEmpty { "launcher" }
            ?: "plant"

    private fun newWindow(): WebView {
        snapshotTop()
        val web = createWebView()
        val host = SwipeRefreshLayout(activity).apply {
            setColorSchemeColors(0xFF4CAF50.toInt())
            setProgressBackgroundColorSchemeColor(0xFF161A16.toInt())
            setProgressViewOffset(false, 0, (72 * resources.displayMetrics.density).toInt())
            addView(web, FrameLayout.LayoutParams(MATCH, MATCH))
            setOnRefreshListener { web.reload() }
        }
        container.addView(host, FrameLayout.LayoutParams(MATCH, MATCH))
        windows.add(Win(nextId++, host, web))
        applyVisibility()
        return web
    }

    private fun remove(win: Win) {
        windows.remove(win)
        container.removeView(win.host)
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
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = "$userAgentString Soil/${BuildConfig.VERSION_NAME}"
        }
        view.webViewClient = SoilWebViewClient(server) { finished -> stopRefresh(finished) }
        view.webChromeClient = SoilChromeClient(this)
        view.addJavascriptInterface(SoilBridge(activity, this, server.webRoot, view), "SoilNative")

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(view, SOIL_SHIM, setOf("*"))
        }
        return view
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
