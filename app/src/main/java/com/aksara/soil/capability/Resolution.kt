package com.aksara.soil.capability

import java.io.InputStream

/**
 * A resolved response, independent of transport. Adapted to a `WebResourceResponse`
 * in the WebView layer and to a NanoHTTPD `Response` in the LAN server.
 */
class Resolution(
    val status: Int,
    val reason: String,
    val mime: String,
    val encoding: String,
    val length: Long,
    val headers: Map<String, String>,
    val open: () -> InputStream,
)
