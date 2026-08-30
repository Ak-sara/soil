package com.aksara.soil.capability

import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream

/**
 * Resolves a request URL to bytes in the webroot. Framework-agnostic: it returns a
 * [Resolution], which the callers adapt to their transport
 * (`Resolution.toWebResourceResponse()` in the WebView layer,
 * `Resolution.toNanoResponse()` in the LAN server).
 *
 *   https://localhost/                -> webroot/index.html          (launcher)
 *   https://localhost/hello/          -> webroot/hello/index.html
 *   https://localhost/hello/app.js    -> webroot/hello/app.js
 *   https://hello.localhost/          -> webroot/hello/index.html    (optional per-Plant origin)
 *   https://localhost/_api/...        -> Soil's built-in REST API (see [SoilApi])
 *
 * Unresolved paths under a Plant fall back to that Plant's index.html so
 * client-side routers (SvelteKit SPA, React Router, ...) work.
 */
class PlantResolver(
    private val fs: WebrootFs,
    private val plants: PlantRepository,
) {
    private val api = SoilApi(fs, plants)

    /** Non-null only for Soil hosts (`localhost` / `*.localhost`) over https; else the caller lets the WebView proceed. */
    fun resolve(uri: Uri): Resolution? {
        if (uri.scheme != "https") return null
        val host = uri.host ?: return null
        if (!isSoilHost(host)) return null

        val path = (uri.path ?: "/").trimStart('/')

        // /_api/* is the dynamic REST surface, not a file — check before any file lookup.
        if (path == "_api" || path.startsWith("_api/")) {
            return api.handle(path.removePrefix("_api")) { uri.getQueryParameter(it) }
        }

        var rel = path

        // <plant>.localhost -> treat as /<plant>/<path>
        if (host != "localhost" && host.endsWith(".localhost")) {
            val plant = host.removeSuffix(".localhost")
            rel = if (rel.isEmpty()) "$plant/" else "$plant/$rel"
        }

        var file = fs.resolve(rel) ?: return notFound() // path traversal
        if (file.isDirectory) file = File(file, "index.html")

        if (!file.isFile) {
            val segment = rel.substringBefore('/')
            val fallback = fs.resolve(if (segment.isEmpty()) "index.html" else "$segment/index.html")
            if (fallback != null && fallback.isFile) file = fallback else return notFound()
        }

        return try {
            val f = file
            Resolution(
                status = 200,
                reason = "OK",
                mime = Mime.of(f.name),
                encoding = "utf-8",
                length = f.length(),
                headers = mapOf(
                    "Access-Control-Allow-Origin" to "*",
                    "Cache-Control" to "no-store, must-revalidate",
                ),
                open = { FileInputStream(f) },
            )
        } catch (_: Exception) {
            notFound()
        }
    }

    private fun notFound() = Resolution(
        status = 404,
        reason = "Not Found",
        mime = "text/html",
        encoding = "utf-8",
        length = NOT_FOUND_BODY.size.toLong(),
        headers = mapOf("Access-Control-Allow-Origin" to "*"),
        open = { ByteArrayInputStream(NOT_FOUND_BODY) },
    )

    companion object {
        fun isSoilHost(host: String?): Boolean =
            host == "localhost" || (host != null && host.endsWith(".localhost"))

        private val NOT_FOUND_BODY = """
            <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
            <body style="margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;
            font:14px -apple-system,system-ui,sans-serif;background:#0d0f0d;color:#7d897d">404 · not found</body>
        """.trimIndent().toByteArray()
    }
}
