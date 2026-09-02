package com.aksara.soil

import android.net.Uri
import android.os.Message
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView

/** Handles target="_blank" / window.open / window.close and `<input type="file">`. */
class SoilChromeClient(
    private val stack: WindowStack,
    private val pickFiles: (FileChooserParams, ValueCallback<Array<Uri>>) -> Unit,
) : WebChromeClient() {

    override fun onShowFileChooser(
        webView: WebView,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: FileChooserParams,
    ): Boolean {
        pickFiles(fileChooserParams, filePathCallback)
        return true
    }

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
