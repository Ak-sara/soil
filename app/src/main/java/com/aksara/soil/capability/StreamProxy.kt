package com.aksara.soil.capability

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * `GET /_api/proxy?url=<encoded>` — fetch a remote URL server-side and stream it
 * back same-origin.
 *
 * A Plant is served from `https://localhost/`, so it cannot load `http://` streams
 * (mixed content) and its `fetch`/hls.js calls to CORS-less CDNs are blocked. This
 * proxy sidesteps both: the client only ever talks to `https://localhost`, and the
 * proxy adds `Access-Control-Allow-Origin: *`.
 *
 * HLS playlists (`.m3u8`) are rewritten so every segment / key / variant URL also
 * routes back through the proxy. Everything else is streamed through untouched.
 *
 * Not handled: `Range` requests (fine for live IPTV), request-header passthrough.
 */
object StreamProxy {

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/126.0 Mobile Safari/537.36"
    private const val MAX_REDIRECTS = 5
    private const val CONNECT_TIMEOUT = 8_000
    private const val READ_TIMEOUT = 20_000

    private val CORS = mapOf(
        "Access-Control-Allow-Origin" to "*",
        "Cache-Control" to "no-store",
    )

    fun handle(target: String?): Resolution {
        val raw = target?.takeIf { it.isNotBlank() } ?: return err(400, "missing url")
        val start = try { URL(raw) } catch (_: Exception) { return err(400, "bad url") }
        if (start.protocol != "http" && start.protocol != "https") return err(400, "unsupported scheme")

        val conn = try { open(start) } catch (e: Exception) { return err(502, e.message ?: "connect failed") }
        val code = try { conn.responseCode } catch (e: Exception) {
            conn.disconnect(); return err(502, e.message ?: "no response")
        }
        if (code !in 200..299) {
            runCatching { conn.errorStream?.close() }
            conn.disconnect()
            return err(if (code in 400..599) code else 502, "upstream $code")
        }

        val ctype = conn.contentType ?: "application/octet-stream"
        val finalUrl = conn.url
        val ext = finalUrl.path.substringAfterLast('.', "").lowercase()
        val isPlaylist = ext == "m3u8" || ext == "m3u" || ctype.contains("mpegurl", true)

        if (isPlaylist) {
            val text = conn.inputStream.use { String(it.readBytes()) }
            conn.disconnect()
            val bytes = rewritePlaylist(text, finalUrl).toByteArray()
            return Resolution(
                status = 200, reason = "OK",
                mime = "application/vnd.apple.mpegurl", encoding = "utf-8",
                length = bytes.size.toLong(), headers = CORS,
                open = { ByteArrayInputStream(bytes) },
            )
        }

        return Resolution(
            status = 200, reason = "OK",
            mime = ctype.substringBefore(';').trim().ifEmpty { "application/octet-stream" },
            encoding = "utf-8",
            length = -1L, // streamed, length unknown
            headers = CORS,
            open = { ProxyStream(conn) },
        )
    }

    // --- playlist rewriting -----------------------------------------------

    private val URI_ATTR = Regex("""URI="([^"]*)"""")

    private fun rewritePlaylist(text: String, base: URL): String =
        text.split("\n").joinToString("\n") { line ->
            val t = line.trim()
            when {
                t.isEmpty() -> line
                t.startsWith("#") -> URI_ATTR.replace(line) { m ->
                    "URI=\"" + wrap(resolve(base, m.groupValues[1])) + "\""
                }
                else -> wrap(resolve(base, t)) // a bare line is a segment / variant URI
            }
        }

    private fun resolve(base: URL, ref: String): String =
        try { URL(base, ref).toString() } catch (_: Exception) { ref }

    private fun wrap(abs: String): String =
        "/_api/proxy?url=" + URLEncoder.encode(abs, "UTF-8")

    // --- connection -----------------------------------------------------

    private fun open(url: URL): HttpURLConnection {
        var current = url
        repeat(MAX_REDIRECTS) {
            val c = (current.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT
                readTimeout = READ_TIMEOUT
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Accept", "*/*")
            }
            if (c.responseCode in 300..399) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc == null) return c
                current = URL(current, loc)
            } else {
                return c
            }
        }
        // ran out of redirects — return one more attempt for the caller to read/fail
        return (current.openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
            setRequestProperty("User-Agent", UA)
        }
    }

    private fun err(status: Int, msg: String): Resolution {
        val body = JSONObject().put("error", msg).toString().toByteArray()
        return Resolution(
            status = status, reason = "Error",
            mime = "application/json", encoding = "utf-8",
            length = body.size.toLong(), headers = CORS,
            open = { ByteArrayInputStream(body) },
        )
    }

    /** Stream that disconnects its HttpURLConnection once the reader closes it. */
    private class ProxyStream(private val conn: HttpURLConnection) : InputStream() {
        private val src: InputStream = conn.inputStream
        override fun read(): Int = src.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = src.read(b, off, len)
        override fun available(): Int = src.available()
        override fun close() {
            try { src.close() } finally { conn.disconnect() }
        }
    }
}
