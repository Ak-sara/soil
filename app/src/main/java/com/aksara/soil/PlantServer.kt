package com.aksara.soil

import android.net.Uri
import android.webkit.WebResourceResponse
import com.aksara.soil.util.Mime
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream

/**
 * Resolves requests to files in the webroot.
 *
 *   https://localhost/                -> webroot/index.html          (launcher)
 *   https://localhost/hello/          -> webroot/hello/index.html
 *   https://localhost/hello/app.js    -> webroot/hello/app.js
 *   https://hello.localhost/          -> webroot/hello/index.html    (optional per-Plant origin)
 *
 * Unresolved paths under a Plant fall back to that Plant's index.html so
 * client-side routers (SvelteKit SPA, React Router, ...) work.
 */
class PlantServer(webRoot: File) {

    /** Canonicalised up front so symlinks (e.g. /data/user/0 -> /data/data) don't break comparisons. */
    val webRoot: File = webRoot.canonicalFile

    fun resolve(uri: Uri): WebResourceResponse? {
        if (uri.scheme != "https") return null
        val host = uri.host ?: return null
        if (!isSoilHost(host)) return null

        var rel = (uri.path ?: "/").trimStart('/')

        // <plant>.localhost -> treat as /<plant>/<path>
        if (host != "localhost" && host.endsWith(".localhost")) {
            val plant = host.removeSuffix(".localhost")
            rel = if (rel.isEmpty()) "$plant/" else "$plant/$rel"
        }

        var file = File(webRoot, rel).canonicalFile
        if (file != webRoot && !file.path.startsWith(webRoot.path + File.separator)) {
            return notFound() // path traversal
        }
        if (file.isDirectory) file = File(file, "index.html")

        if (!file.isFile) {
            val segment = rel.substringBefore('/')
            val fallback =
                if (segment.isEmpty()) File(webRoot, "index.html")
                else File(webRoot, "$segment/index.html")
            if (fallback.isFile) file = fallback else return notFound()
        }

        return try {
            WebResourceResponse(
                Mime.of(file.name),
                "utf-8",
                200,
                "OK",
                mapOf(
                    "Access-Control-Allow-Origin" to "*",
                    "Cache-Control" to "no-store, must-revalidate",
                ),
                FileInputStream(file),
            )
        } catch (_: Exception) {
            notFound()
        }
    }

    private fun notFound(): WebResourceResponse = WebResourceResponse(
        "text/html",
        "utf-8",
        404,
        "Not Found",
        mapOf("Access-Control-Allow-Origin" to "*"),
        ByteArrayInputStream(
            """
            <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
            <body style="margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;
            font:14px -apple-system,system-ui,sans-serif;background:#0d0f0d;color:#7d897d">404 · not found</body>
            """.trimIndent().toByteArray(),
        ),
    )

    companion object {
        fun isSoilHost(host: String?): Boolean =
            host == "localhost" || (host != null && host.endsWith(".localhost"))
    }
}
