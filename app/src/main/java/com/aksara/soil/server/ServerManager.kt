package com.aksara.soil.server

import android.content.Context
import com.aksara.soil.WebRoot
import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface

/** Best-effort primary LAN IPv4 address of the device. */
object LanAddress {
    fun ipv4(): String? = try {
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }
            .firstOrNull {
                !it.isLoopbackAddress && it is Inet4Address &&
                    it.hostAddress?.startsWith("169.254") != true
            }
            ?.hostAddress
    } catch (_: Exception) {
        null
    }
}

/**
 * Owns the LAN-facing servers. Everything is off until the user toggles it from
 * the settings Plant. While anything runs, SoilService keeps the process alive.
 */
object ServerManager {

    data class HttpConfig(val port: Int = 8080, val user: String = "", val password: String = "")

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
            port = p.getInt("http_port", 8080),
            user = p.getString("http_user", "") ?: "",
            password = p.getString("http_pass", "") ?: "",
        )
    }

    /** Re-start servers the user had toggled on before the app was killed. */
    fun restore(ctx: Context) {
        if (prefs(ctx).getBoolean("http_enabled", false)) startHttp(ctx)
    }

    fun configure(ctx: Context, port: Int?, user: String?, password: String?) {
        httpConfig = httpConfig.copy(
            port = port?.takeIf { it in 1024..65535 } ?: httpConfig.port,
            user = user ?: httpConfig.user,
            password = password ?: httpConfig.password,
        )
        prefs(ctx).edit()
            .putInt("http_port", httpConfig.port)
            .putString("http_user", httpConfig.user)
            .putString("http_pass", httpConfig.password)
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
                put("url", if (ip != null) "http://$ip:${httpConfig.port}/" else JSONObject.NULL)
            },
        )
        put(
            "sshd",
            JSONObject().apply {
                put("running", false)
                put("available", false)
            },
        )
    }.toString()

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences("soil_servers", Context.MODE_PRIVATE)
}
