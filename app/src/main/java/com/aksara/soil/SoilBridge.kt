package com.aksara.soil

import android.app.Activity
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.aksara.soil.server.ServerManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Native side of window.Soil. One instance per WebView. Methods run on a WebView
 * binder thread, not the UI thread, so anything touching views is posted back.
 */
class SoilBridge(
    private val activity: Activity,
    private val stack: WindowStack,
    private val webRoot: File,
    private val webView: WebView,
) {
    private val app get() = activity.applicationContext

    @JavascriptInterface
    fun version(): String = BuildConfig.VERSION_NAME

    @JavascriptInterface
    fun close() {
        activity.runOnUiThread { stack.closeTop() }
    }

    /** Enable/disable pull-to-reload for this Plant (games with vertical drag turn it off). */
    @JavascriptInterface
    fun setPullToRefresh(enabled: Boolean) {
        activity.runOnUiThread {
            (webView.parent as? SwipeRefreshLayout)?.isEnabled = enabled
        }
    }

    /** Opt this Plant out of the webroot-change hot reload (the editor manages its own view). */
    @JavascriptInterface
    fun setHotReload(enabled: Boolean) {
        activity.runOnUiThread { stack.setHotReload(webView, enabled) }
    }

    // --- fs: read/write inside the webroot (the editor Plant's filesystem) --

    private fun resolve(path: String): File? {
        val f = File(webRoot, path.trimStart('/')).canonicalFile
        val root = webRoot.canonicalPath
        return if (f.path == root || f.path.startsWith("$root${File.separator}")) f else null
    }

    private inline fun mutate(block: () -> Unit): String = try {
        block()
        """{"ok":true}"""
    } catch (e: Exception) {
        JSONObject().put("error", e.message ?: "error").toString()
    }

    @JavascriptInterface
    fun fsRead(path: String): String = resolve(path)?.takeIf { it.isFile }?.readText() ?: ""

    @JavascriptInterface
    fun fsReadBase64(path: String): String {
        val f = resolve(path)?.takeIf { it.isFile } ?: return ""
        return Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
    }

    @JavascriptInterface
    fun fsWrite(path: String, content: String): String = mutate {
        val f = resolve(path) ?: error("path outside webroot")
        f.parentFile?.mkdirs()
        f.writeText(content)
    }

    @JavascriptInterface
    fun fsWriteBase64(path: String, b64: String): String = mutate {
        val f = resolve(path) ?: error("path outside webroot")
        f.parentFile?.mkdirs()
        f.writeBytes(Base64.decode(b64, Base64.DEFAULT))
    }

    @JavascriptInterface
    fun fsList(path: String): String {
        val dir = resolve(path) ?: return "[]"
        val arr = JSONArray()
        dir.listFiles()
            ?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            ?.forEach {
                arr.put(
                    JSONObject().apply {
                        put("name", it.name)
                        put("dir", it.isDirectory)
                        put("size", it.length())
                        put("mtime", it.lastModified())
                    },
                )
            }
        return arr.toString()
    }

    @JavascriptInterface
    fun fsMkdir(path: String): String = mutate {
        if (!(resolve(path) ?: error("path outside webroot")).mkdirs()) error("mkdir failed")
    }

    @JavascriptInterface
    fun fsRemove(path: String): String = mutate {
        val f = resolve(path) ?: error("path outside webroot")
        if (f.canonicalPath == webRoot.canonicalPath) error("refusing to delete webroot")
        if (!f.deleteRecursively()) error("delete failed")
    }

    @JavascriptInterface
    fun fsRename(from: String, to: String): String = mutate {
        val a = resolve(from) ?: error("bad source")
        val b = resolve(to) ?: error("bad destination")
        b.parentFile?.mkdirs()
        if (!a.renameTo(b)) error("rename failed")
    }

    @JavascriptInterface
    fun fsExists(path: String): String = (resolve(path)?.exists() == true).toString()

    @JavascriptInterface
    fun fsStat(path: String): String {
        val f = resolve(path)
        return JSONObject().apply {
            put("exists", f?.exists() == true)
            put("dir", f?.isDirectory == true)
            put("size", f?.length() ?: 0)
            put("mtime", f?.lastModified() ?: 0)
        }.toString()
    }

    // --- Mission Control (driven by webroot/.mission/) ----------------------

    @JavascriptInterface
    fun missionData(): String = stack.missionJson()

    @JavascriptInterface
    fun missionSelect(id: Int) {
        activity.runOnUiThread {
            stack.selectById(id)
            stack.onMissionDismiss?.invoke()
        }
    }

    @JavascriptInterface
    fun missionClose(id: Int) {
        activity.runOnUiThread {
            stack.closeById(id)
            stack.onMissionInvalidate?.invoke()
        }
    }

    @JavascriptInterface
    fun missionDismiss() {
        activity.runOnUiThread { stack.onMissionDismiss?.invoke() }
    }

    // --- LAN servers (httpd + WebDAV; sshd later) ---------------------------

    @JavascriptInterface
    fun serverStatus(): String = ServerManager.statusJson()

    @JavascriptInterface
    fun serverStart(kind: String): String {
        if (kind == "httpd") ServerManager.startHttp(app)
        return ServerManager.statusJson()
    }

    @JavascriptInterface
    fun serverStop(kind: String): String {
        if (kind == "httpd") ServerManager.stopHttp(app)
        return ServerManager.statusJson()
    }

    @JavascriptInterface
    fun serverConfigure(json: String): String {
        val o = JSONObject(json)
        ServerManager.configure(
            app,
            if (o.has("port")) o.optInt("port") else null,
            if (o.has("user")) o.optString("user") else null,
            if (o.has("password")) o.optString("password") else null,
        )
        return ServerManager.statusJson()
    }

    /** JSON array of Plants — every direct subdirectory of the webroot except dotfolders. */
    @JavascriptInterface
    fun listPlants(): String {
        val out = JSONArray()
        val dirs = webRoot.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()
        for (dir in dirs) {
            val id = dir.name
            val manifest = readManifest(File(dir, "soil.json"))
            val cover = listOf("cover.svg", "cover.png", "cover.webp", "cover.jpg")
                .firstOrNull { File(dir, it).isFile }
            out.put(
                JSONObject().apply {
                    put("id", id)
                    put("name", manifest?.optString("name")?.takeIf { it.isNotBlank() } ?: id)
                    put("description", manifest?.optString("description") ?: "")
                    put("category", manifest?.optString("category") ?: "")
                    put("version", manifest?.optString("version") ?: "")
                    put("entry", "$id/")
                    put("cover", cover?.let { "$id/$it" })
                    put("hasReadme", File(dir, "readme.md").isFile || File(dir, "README.md").isFile)
                },
            )
        }
        return out.toString()
    }

    /** Read a UTF-8 text file from inside the webroot (e.g. a Plant's readme.md). */
    @JavascriptInterface
    fun readText(path: String): String = try {
        val file = File(webRoot, path.trimStart('/')).canonicalFile
        val root = webRoot.canonicalPath
        if (file.isFile && file.path.startsWith("$root${File.separator}")) file.readText() else ""
    } catch (_: Exception) {
        ""
    }

    private fun readManifest(file: File): JSONObject? = try {
        if (file.isFile) JSONObject(file.readText()) else null
    } catch (_: Exception) {
        null
    }
}
