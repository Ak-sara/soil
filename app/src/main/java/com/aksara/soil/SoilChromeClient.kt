package com.aksara.soil

import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebView

/** Handles target="_blank" / window.open and window.close. */
class SoilChromeClient(private val stack: WindowStack) : WebChromeClient() {

    override fun onCreateWindow(
        view: WebView,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message,
    ): Boolean {
        val child = stack.openBlank()
        val transport = resultMsg.obj as WebView.WebViewTransport
        transport.webView = child
        resultMsg.sendToTarget()
        return true
    }

    override fun onCloseWindow(window: WebView) {
        stack.close(window)
    }
}
