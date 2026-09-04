package com.aksara.soil.bridge

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.webkit.WebView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.aksara.soil.WindowStack
import com.aksara.soil.capability.ActivityLog
import com.aksara.soil.capability.Grants
import com.aksara.soil.capability.NetClient
import com.aksara.soil.capability.Secrets
import com.aksara.soil.capability.SqlStore
import com.aksara.soil.capability.WebrootFs
import com.aksara.soil.lan.ServerManager
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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

    fun writeText(path: String, content: String): String = mutate { gateFs(path); fs.writeText(path, content) }

    fun writeBase64(path: String, b64: String): String = mutate { gateFs(path); fs.writeBase64(path, b64) }

    fun mkdir(path: String): String = mutate { gateFs(path); fs.mkdir(path) }

    fun remove(path: String): String = mutate { gateFs(path); fs.remove(path) }

    fun rename(from: String, to: String): String = mutate { gateFs(from); gateFs(to); fs.rename(from, to) }

    // --- capability gate ------------------------------------------------
    private val grants by lazy { Grants(app, fs.root) }
    private val log by lazy { ActivityLog(app) }

    /** Throw unless the calling Plant may write [path]. System Plants pass freely. */
    private fun gateFs(path: String) {
        val plant = stack.plantIdOf(webView)
        if (grants.isSystem(plant)) return
        val scope = grants.declared(plant, "fs") ?: run {
            log.record(plant, "fs", "blocked (undeclared): $path")
            throw WebrootFs.FsError("Plant \"$plant\" has no \"fs\" capability in its soil.json")
        }
        when (grants.state(plant, "fs")) {
            Grants.State.DENIED -> {
                log.record(plant, "fs", "blocked (denied): $path")
                throw WebrootFs.FsError("fs access denied for \"$plant\"")
            }
            Grants.State.GRANTED -> {}
            Grants.State.ASK -> {
                val ok = ask(plant, "write files" + if (scope == "*") "" else " under $scope")
                grants.set(plant, "fs", ok)
                if (!ok) {
                    log.record(plant, "fs", "blocked (denied): $path")
                    throw WebrootFs.FsError("fs access denied for \"$plant\"")
                }
            }
        }
        if (!grants.inScope(scope, path)) {
            log.record(plant, "fs", "blocked (out of scope $scope): $path")
            throw WebrootFs.FsError("\"$path\" is outside the granted fs scope ($scope)")
        }
        log.record(plant, "fs", "write: $path")
    }

    /** Blocking Allow/Deny dialog on the UI thread; the binder thread waits here. */
    private fun ask(plant: String, what: String): Boolean {
        val latch = CountDownLatch(1)
        val result = AtomicBoolean(false)
        activity.runOnUiThread {
            if (activity.isFinishing) { latch.countDown(); return@runOnUiThread }
            AlertDialog.Builder(activity)
                .setTitle("Permission")
                .setMessage("Plant “$plant” wants to $what.")
                .setCancelable(false)
                .setPositiveButton("Allow") { _, _ -> result.set(true); latch.countDown() }
                .setNegativeButton("Deny") { _, _ -> result.set(false); latch.countDown() }
                .show()
        }
        return if (latch.await(60, TimeUnit.SECONDS)) result.get() else false
    }

    /** Every recorded decision. Reading the grant ledger is not sensitive;
     *  mutating it ([permRevoke]) is still guarded. */
    fun permList(): String = grants.listJson()

    /** Recent privileged calls — a system Plant sees all, others only their own. */
    fun permLog(limit: Int): String {
        val p = stack.plantIdOf(webView)
        return log.tail(limit.coerceIn(1, 300), if (grants.isSystem(p)) null else p)
    }

    fun permLogClear(): String = mutate {
        if (!grants.isSystem(stack.plantIdOf(webView))) throw WebrootFs.FsError("system Plants only")
        log.clear()
    }

    fun permRevoke(plant: String, cap: String): String = mutate {
        val p = stack.plantIdOf(webView)
        if (p.isNotEmpty() && !grants.isSystem(p) && p != plant) {
            throw WebrootFs.FsError("a Plant may only revoke its own grants")
        }
        grants.revoke(plant, cap)
    }

    fun permDebug(): String {
        val p = stack.plantIdOf(webView)
        return JSONObject()
            .put("plant", p)
            .put("isSystem", grants.isSystem(p))
            .put("rawKeys", org.json.JSONArray(grants.rawKeys()))
            .toString()
    }

    // --- secrets (per-Plant, Keystore-encrypted, no JS getter) ---------
    private val secrets by lazy { Secrets(app) }

    fun secretsSet(name: String, value: String): String = mutate {
        secrets.set(plant(), name, value); log.record(plant(), "secrets", "set: $name")
    }
    fun secretsHas(name: String): Boolean = secrets.has(plant(), name)
    fun secretsDelete(name: String): String = mutate {
        secrets.delete(plant(), name); log.record(plant(), "secrets", "delete: $name")
    }
    fun secretsNames(): String = org.json.JSONArray(secrets.names(plant())).toString()

    // --- net (gated fetch, optional secret injection) -----------------
    private val netPool = Executors.newCachedThreadPool()
    private val hostRe = Regex("^[a-z]+://([^/?#]+)", RegexOption.IGNORE_CASE)

    private fun plant() = stack.plantIdOf(webView)

    private fun emit(js: String) = activity.runOnUiThread { webView.evaluateJavascript(js, null) }

    private fun hostOf(url: String): String =
        hostRe.find(url)?.groupValues?.get(1)?.substringAfterLast('@')?.substringBefore(':')?.lowercase()
            ?: throw IllegalArgumentException("bad url")

    /** Gate + resolve a secret into the URL / headers. Returns (finalUrl, headers). */
    private fun prepareNet(p: String, url: String, o: JSONObject, defaultMethod: String): Pair<String, LinkedHashMap<String, String>> {
        gateNet(p, hostOf(url))
        log.record(p, "net", o.optString("method", defaultMethod) + " " + url)
        val headers = LinkedHashMap<String, String>()
        o.optJSONObject("headers")?.let { h -> h.keys().forEach { headers[it] = h.optString(it) } }
        var finalUrl = url
        o.optString("secret").takeIf { it.isNotEmpty() }?.let { sname ->
            val v = secrets.get(p, sname) ?: throw IllegalStateException("no secret \"$sname\"")
            if (finalUrl.contains("{secret}")) {
                finalUrl = finalUrl.replace("{secret}", java.net.URLEncoder.encode(v, "UTF-8"))
            } else {
                headers[o.optString("secretHeader", "Authorization")] =
                    o.optString("secretFormat", "Bearer {}").replace("{}", v)
            }
        }
        return finalUrl to headers
    }

    /** Async: resolves via window.__soilNet(id, result). result = NetClient JSON or {error}. */
    fun netFetch(id: Int, url: String, optsJson: String) {
        netPool.execute {
            val out = try {
                val o = JSONObject(optsJson)
                val (finalUrl, headers) = prepareNet(plant(), url, o, "GET")
                NetClient.fetch(finalUrl, o.optString("method", "GET"), headers, o.optString("body").ifEmpty { null })
            } catch (e: Exception) {
                JSONObject().put("error", e.message ?: "net error").toString()
            }
            emit("window.__soilNet && window.__soilNet($id, $out)")
        }
    }

    /**
     * Streaming variant: window.__soilNetChunk(id, text) per body fragment, then
     * window.__soilNetDone(id, {ok:true} | {error}). Same gate + secret rules.
     */
    fun netStream(id: Int, url: String, optsJson: String) {
        netPool.execute {
            try {
                val o = JSONObject(optsJson)
                val (finalUrl, headers) = prepareNet(plant(), url, o, "POST")
                NetClient.stream(finalUrl, o.optString("method", "POST"), headers, o.optString("body").ifEmpty { null }) { chunk ->
                    emit("window.__soilNetChunk && window.__soilNetChunk($id, ${JSONObject.quote(chunk)})")
                }
                emit("""window.__soilNetDone && window.__soilNetDone($id, {"ok":true})""")
            } catch (e: Exception) {
                emit("window.__soilNetDone && window.__soilNetDone($id, ${JSONObject().put("error", e.message ?: "net error")})")
            }
        }
    }

    private fun gateNet(plant: String, host: String) {
        if (grants.isSystem(plant)) return
        val scope = grants.declared(plant, "net") ?: run {
            log.record(plant, "net", "blocked (undeclared): $host")
            throw IllegalStateException("Plant \"$plant\" has no \"net\" capability in its soil.json")
        }
        when (grants.state(plant, "net")) {
            Grants.State.DENIED -> {
                log.record(plant, "net", "blocked (denied): $host")
                throw IllegalStateException("net access denied for \"$plant\"")
            }
            Grants.State.GRANTED -> {}
            Grants.State.ASK -> {
                val ok = ask(plant, "connect to " + if (scope == "*") "any host" else scope)
                grants.set(plant, "net", ok)
                if (!ok) {
                    log.record(plant, "net", "blocked (denied): $host")
                    throw IllegalStateException("net access denied for \"$plant\"")
                }
            }
        }
        if (!grants.hostAllowed(scope, host)) {
            log.record(plant, "net", "blocked (out of scope $scope): $host")
            throw IllegalStateException("host \"$host\" is not in the granted net scope ($scope)")
        }
    }

    // --- sql (private per-name SQLite, not in the webroot) --------------
    private val sql by lazy { SqlStore(app) { stack.plantIdOf(webView) } }

    fun sqlExec(db: String, statement: String, paramsJson: String): String = sql.exec(db, statement, paramsJson)
    fun sqlQuery(db: String, statement: String, paramsJson: String): String = sql.query(db, statement, paramsJson)
    fun sqlList(): String = sql.list()
    fun sqlDrop(db: String): String = sql.drop(db)

    fun missionSelect(id: Int) = activity.runOnUiThread {
        stack.selectById(id)
        stack.onMissionDismiss?.invoke()
    }

    fun missionClose(id: Int) = activity.runOnUiThread {
        stack.closeById(id)
        stack.onMissionInvalidate?.invoke()
    }

    fun missionDismiss() = activity.runOnUiThread { stack.onMissionDismiss?.invoke() }

    /** Open (toggle) Mission Control — the same action as the 3-finger swipe-up. */
    fun missionOpen() = activity.runOnUiThread { stack.onThreeFingerSwipeUp?.invoke() }

    /** statusJson() with an `error` field bolted on so the Settings Plant can show it. */
    private fun serverResult(block: () -> Unit): String = try {
        block()
        ServerManager.statusJson()
    } catch (e: Exception) {
        JSONObject(ServerManager.statusJson()).put("error", e.message ?: "server error").toString()
    }

    fun serverStart(kind: String): String = serverResult {
        if (kind == "httpd") ServerManager.startHttp(app)
    }

    fun serverStop(kind: String): String = serverResult {
        if (kind == "httpd") ServerManager.stopHttp(app)
    }

    fun serverConfigure(json: String): String = serverResult {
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
    }
}
