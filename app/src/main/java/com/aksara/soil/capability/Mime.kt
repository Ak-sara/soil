package com.aksara.soil.capability

/** Extension -> MIME type. Shared by the in-WebView interceptor and the LAN HTTP server. */
object Mime {
    fun of(name: String): String =
        MAP[name.substringAfterLast('.', "").lowercase()] ?: "application/octet-stream"

    private val MAP = mapOf(
        "html" to "text/html",
        "htm" to "text/html",
        "js" to "text/javascript",
        "mjs" to "text/javascript",
        "css" to "text/css",
        "json" to "application/json",
        "webmanifest" to "application/manifest+json",
        "map" to "application/json",
        "wasm" to "application/wasm",
        "svg" to "image/svg+xml",
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "avif" to "image/avif",
        "ico" to "image/x-icon",
        "woff" to "font/woff",
        "woff2" to "font/woff2",
        "ttf" to "font/ttf",
        "otf" to "font/otf",
        "txt" to "text/plain",
        "md" to "text/markdown",
        "xml" to "application/xml",
        "webm" to "video/webm",
        "mp4" to "video/mp4",
        "mp3" to "audio/mpeg",
        "wav" to "audio/wav",
        "ogg" to "audio/ogg",
    )
}
