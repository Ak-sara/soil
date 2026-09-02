package com.aksara.soil.bridge

import android.app.Activity
import android.content.Context
import android.webkit.WebView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.aksara.soil.WindowStack
import com.aksara.soil.capability.WebrootFs
import com.aksara.soil.lan.ServerManager
import org.json.JSONObject

/**
 * Everything that writes to the webroot, moves the window stack, or starts/stops a
 * LAN socket. WebView-only for now; a future LAN API would keep this behind a token.
 * Methods arrive on a WebView binder thread — anything touching a View is posted
 * to the UI thread here.
 */
class PrivilegedApi(
    private val activity: Activity,
    private val stack: WindowStack,
    private val fs: WebrootFs,
    private val webView: WebView,
) {
    private val app: Context get() = activity.applicationContext

    private inline fun mutate(block: () -> Unit): String = try {
        block()
        """{"ok":true}"""
    } catch (e: Exception) {
        JSONObject().put("error", e.message ?: "error").toString()
    }

    fun close() = activity.runOnUiThread { stack.closeTop() }

    fun setPullToRefresh(enabled: Boolean) = activity.runOnUiThread {
        (webView.parent as? SwipeRefreshLayout)?.isEnabled = enabled
    }

    fun setHotReload(enabled: Boolean) = activity.runOnUiThread {
        stack.setHotReload(webView, enabled)
    }

    fun writeText(path: String, content: String): String = mutate { fs.writeText(path, content) }

    fun writeBase64(path: String, b64: String): String = mutate { fs.writeBase64(path, b64) }

    fun mkdir(path: String): String = mutate { fs.mkdir(path) }

    fun remove(path: String): String = mutate { fs.remove(path) }

    fun rename(from: String, to: String): String = mutate { fs.rename(from, to) }

    fun missionSelect(id: Int) = activity.runOnUiThread {
        stack.selectById(id)
        stack.onMissionDismiss?.invoke()
    }

    fun missionClose(id: Int) = activity.runOnUiThread {
        stack.closeById(id)
        stack.onMissionInvalidate?.invoke()
    }

    fun missionDismiss() = activity.runOnUiThread { stack.onMissionDismiss?.invoke() }

    fun serverStart(kind: String): String {
        if (kind == "httpd") ServerManager.startHttp(app)
        return ServerManager.statusJson()
    }

    fun serverStop(kind: String): String {
        if (kind == "httpd") ServerManager.stopHttp(app)
        return ServerManager.statusJson()
    }

    fun serverConfigure(json: String): String {
        val o = JSONObject(json)
        ServerManager.configure(
            app,
            if (o.has("port")) o.optInt("port") else null,
            if (o.has("user")) o.optString("user") else null,
            if (o.has("password")) o.optString("password") else null,
            if (o.has("writers")) {
                o.optJSONArray("writers")?.let { a -> List(a.length()) { a.optString(it).trim() }.filter { it.isNotEmpty() } }
                    ?: emptyList()
            } else {
                null
            },
        )
        return ServerManager.statusJson()
    }
}
