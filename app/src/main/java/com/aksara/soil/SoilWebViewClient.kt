package com.aksara.soil

import android.content.Intent
import android.graphics.Bitmap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.aksara.soil.capability.PlantResolver
import com.aksara.soil.capability.Resolution

/** Serves Plant files (via [PlantResolver]) and keeps navigation inside Soil hosts. */
class SoilWebViewClient(
    private val resolver: PlantResolver,
    private val shim: String,
    private val onPageDone: (WebView) -> Unit = {},
) : WebViewClient() {

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? = resolver.resolve(request.url)?.toWebResourceResponse()

    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
    ): Boolean {
        val url = request.url
        if (url.scheme == "https" && PlantResolver.isSoilHost(url.host)) {
            return false // let the interceptor handle it
        }

        // Anything else (real web links, mailto:, intents) leaves Soil.
        return try {
            view.context.startActivity(
                Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        } catch (_: Exception) {
            true
        }
    }

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        view.evaluateJavascript(shim, null)
    }

    override fun onPageFinished(view: WebView, url: String?) {
        super.onPageFinished(view, url)
        view.evaluateJavascript(shim, null)
        onPageDone(view)
    }
}

/** Adapt a resolver result to the WebView's response type. */
internal fun Resolution.toWebResourceResponse(): WebResourceResponse =
    WebResourceResponse(mime, encoding, status, reason, headers, open())
