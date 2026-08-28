package com.aksara.soil

import android.content.Intent
import android.graphics.Bitmap
import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient

/** Serves Plant files and keeps navigation inside Soil hosts. */
class SoilWebViewClient(
    private val server: PlantServer,
    private val onPageDone: (WebView) -> Unit = {},
) : WebViewClient() {

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? = server.resolve(request.url)

    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
    ): Boolean {
        val url = request.url
        if (url.scheme == "https" && PlantServer.isSoilHost(url.host)) {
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
        view.evaluateJavascript(SOIL_SHIM, null)
    }

    override fun onPageFinished(view: WebView, url: String?) {
        super.onPageFinished(view, url)
        view.evaluateJavascript(SOIL_SHIM, null)
        onPageDone(view)
    }
}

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

/**
 * Injected into every Plant. Exposes a small window.Soil and, crucially, maps
 * window.close() onto the native stack so a Plant can dismiss itself.
 */
internal const val SOIL_SHIM = """
(function () {
  if (window.__soil) return;
  var n = window.SoilNative;
  if (!n) return;
  window.__soil = true;
  window.Soil = {
    version: function () { return n.version(); },
    close: function () { n.close(); },
    pullToRefresh: function (on) { n.setPullToRefresh(on !== false); },
    hotReload: function (on) { n.setHotReload(on !== false); },
    listPlants: function () {
      try { return JSON.parse(n.listPlants() || '[]'); } catch (e) { return []; }
    },
    readText: function (path) { return n.readText(path); },
    fs: {
      read: function (p) { return n.fsRead(p); },
      readBytes: function (p) { return n.fsReadBase64(p); },
      write: function (p, s) { try { return JSON.parse(n.fsWrite(p, s == null ? '' : String(s))); } catch (e) { return { error: String(e) }; } },
      writeBytes: function (p, b64) { try { return JSON.parse(n.fsWriteBase64(p, b64)); } catch (e) { return { error: String(e) }; } },
      list: function (p) { try { return JSON.parse(n.fsList(p || '') || '[]'); } catch (e) { return []; } },
      mkdir: function (p) { try { return JSON.parse(n.fsMkdir(p)); } catch (e) { return { error: String(e) }; } },
      remove: function (p) { try { return JSON.parse(n.fsRemove(p)); } catch (e) { return { error: String(e) }; } },
      rename: function (a, b) { try { return JSON.parse(n.fsRename(a, b)); } catch (e) { return { error: String(e) }; } },
      exists: function (p) { return n.fsExists(p) === 'true'; },
      stat: function (p) { try { return JSON.parse(n.fsStat(p)); } catch (e) { return { exists: false }; } }
    },
    mission: {
      data: function () { try { return JSON.parse(n.missionData() || '[]'); } catch (e) { return []; } },
      select: function (id) { n.missionSelect(id); },
      close: function (id) { n.missionClose(id); },
      dismiss: function () { n.missionDismiss(); }
    },
    server: {
      status: function () { try { return JSON.parse(n.serverStatus()); } catch (e) { return {}; } },
      start: function (kind) { try { return JSON.parse(n.serverStart(kind)); } catch (e) { return {}; } },
      stop: function (kind) { try { return JSON.parse(n.serverStop(kind)); } catch (e) { return {}; } },
      configure: function (opts) {
        try { return JSON.parse(n.serverConfigure(JSON.stringify(opts || {}))); } catch (e) { return {}; }
      }
    }
  };
  window.close = function () { n.close(); };
})();
"""
