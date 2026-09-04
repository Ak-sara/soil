package com.aksara.soil.capability

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Plain HTTP client behind `window.Soil.net.fetch` — bypasses the WebView's
 * CORS / mixed-content rules and can carry a vaulted secret the page never sees.
 * For streaming (video, tarballs) use `/_api/proxy` instead; this reads the whole
 * body into memory (capped).
 */
object NetClient {

    private const val MAX_BODY = 8 * 1024 * 1024

    /** Returns `{status, headers:{lower:val}, body, truncated?}` as a JSON string. */
    fun fetch(url: String, method: String, headers: Map<String, String>, body: String?): String {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method.uppercase()
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (body != null) {
                doOutput = true
                outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
        }
        return try {
            val code = c.responseCode
            val src = (if (code in 200..399) c.inputStream else c.errorStream ?: c.inputStream)
            val buf = ByteArray(MAX_BODY + 1)
            var n = 0
            src.use { s ->
                while (n <= MAX_BODY) {
                    val r = s.read(buf, n, buf.size - n)
                    if (r < 0) break
                    n += r
                }
            }
            val truncated = n > MAX_BODY
            val text = String(buf, 0, minOf(n, MAX_BODY), Charsets.UTF_8)
            val h = JSONObject()
            c.headerFields.forEach { (k, v) -> if (k != null) h.put(k.lowercase(), v.joinToString(", ")) }
            JSONObject().apply {
                put("status", code)
                put("headers", h)
                put("body", text)
                if (truncated) put("truncated", true)
            }.toString()
        } finally {
            c.disconnect()
        }
    }

    /**
     * Like [fetch] but the response body is delivered to [onChunk] as it arrives
     * (raw UTF-8 fragments — the caller reassembles SSE / lines). Blocks until the
     * stream ends. Throws on a non-2xx/3xx status.
     */
    fun stream(url: String, method: String, headers: Map<String, String>, body: String?, onChunk: (String) -> Unit) {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method.uppercase()
            connectTimeout = 15_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (body != null) {
                doOutput = true
                outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
        }
        try {
            val code = c.responseCode
            if (code !in 200..399) {
                val err = (c.errorStream ?: c.inputStream)?.bufferedReader()?.use { it.readText() }?.take(500) ?: ""
                throw RuntimeException("HTTP $code${if (err.isNotBlank()) ": $err" else ""}")
            }
            val reader = c.inputStream.reader(Charsets.UTF_8)
            val buf = CharArray(4096)
            while (true) {
                val r = reader.read(buf)
                if (r < 0) break
                if (r > 0) onChunk(String(buf, 0, r))
            }
        } finally {
            c.disconnect()
        }
    }
}
