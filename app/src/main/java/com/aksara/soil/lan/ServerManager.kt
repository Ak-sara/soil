package com.aksara.soil.lan

import android.content.Context
import com.aksara.soil.capability.WebRoot
import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject

/**
 * Owns the LAN-facing servers. Everything is off until the user toggles it from
 * the settings Plant. While anything runs, SoilService keeps the process alive.
 */
object ServerManager {

    /** Android can't bind &lt; 1024 without root, so the lowest usable default is 8080. */
    data class HttpConfig(
        val port: Int = 8080,
        val user: String = "",
        val password: String = "",
        /** IPs allowed to use write / PROPFIND verbs. Empty = every client may (subject to Basic auth). */
        val writers: List<String> = emptyList(),
    )

    @Volatile
    var httpConfig = HttpConfig()
        private set

    @Volatile
    private var http: HttpServer? = null

    val httpRunning: Boolean get() = http?.isAlive == true

    fun anyRunning(): Boolean = httpRunning

    fun loadPrefs(ctx: Context) {
        val p = prefs(ctx)
        httpConfig = HttpConfig(
            port = p.getInt("http_port", 8080).let { if (it in 1024..65535) it else 8080 },
            user = p.getString("http_user", "") ?: "",
            password = p.getString("http_pass", "") ?: "",
            writers = parseIps(p.getString("http_writers", "")),
        )
    }

    private fun parseIps(csv: String?): List<String> =
        csv?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    /** Re-start servers the user had toggled on before the app was killed. */
    fun restore(ctx: Context) {
        if (prefs(ctx).getBoolean("http_enabled", false)) startHttp(ctx)
    }

    fun configure(ctx: Context, port: Int?, user: String?, password: String?, writers: List<String>?) {
        require(port == null || port in 1024..65535) {
            "port must be 1024-65535 (Android cannot bind below 1024 without root)"
        }
        httpConfig = httpConfig.copy(
            port = port ?: httpConfig.port,
            user = user ?: httpConfig.user,
            password = password ?: httpConfig.password,
            writers = writers ?: httpConfig.writers,
        )
        prefs(ctx).edit()
            .putInt("http_port", httpConfig.port)
            .putString("http_user", httpConfig.user)
            .putString("http_pass", httpConfig.password)
            .putString("http_writers", httpConfig.writers.joinToString(","))
            .apply()
        if (httpRunning) {
            stopHttp(ctx)
            startHttp(ctx)
        }
    }

    fun startHttp(ctx: Context) {
        if (httpRunning) return
        val server = HttpServer(
            port = httpConfig.port,
            webRoot = WebRoot.dir(ctx),
            authUser = httpConfig.user.ifEmpty { null },
            authPassword = httpConfig.password.ifEmpty { null },
            writers = httpConfig.writers,
        )
        server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        http = server
        prefs(ctx).edit().putBoolean("http_enabled", true).apply()
        SoilService.sync(ctx)
    }

    fun stopHttp(ctx: Context) {
        http?.stop()
        http = null
        prefs(ctx).edit().putBoolean("http_enabled", false).apply()
        SoilService.sync(ctx)
    }

    fun statusJson(): String = JSONObject().apply {
        val ip = LanAddress.ipv4()
        put("lanIp", ip ?: JSONObject.NULL)
        put(
            "httpd",
            JSONObject().apply {
                put("running", httpRunning)
                put("port", httpConfig.port)
                put("user", httpConfig.user)
                put("hasPassword", httpConfig.password.isNotEmpty())
                put("writers", org.json.JSONArray(httpConfig.writers))
                put("url", if (ip != null) "http://$ip:${httpConfig.port}/" else JSONObject.NULL)
            },
        )
    }.toString()

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences("soil_servers", Context.MODE_PRIVATE)
}
