package com.aksara.soil.bridge

import android.app.Activity
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.aksara.soil.WindowStack
import com.aksara.soil.capability.PlantRepository
import com.aksara.soil.capability.SoilApi
import com.aksara.soil.capability.WebrootFs
import java.io.File

/**
 * Native side of `window.Soil`. One instance per WebView, registered as
 * `SoilNative`. Pure wiring: every `@JavascriptInterface` method forwards to
 * [SafeApi] (read-only) or [PrivilegedApi] (writes / side effects). The
 * `window.Soil` shape seen by Plant authors is unchanged.
 */
class SoilBridge(
    activity: Activity,
    stack: WindowStack,
    webRoot: File,
    webView: WebView,
) {
    private val fs = WebrootFs(webRoot)
    private val safe = SafeApi(fs, SoilApi(fs, PlantRepository(fs.root)), stack::missionJson)
    private val priv = PrivilegedApi(activity, stack, fs, webView)

    // --- safe (read-only) -------------------------------------------------
    // Plant listing and portable file reads moved to the /_api/* REST endpoints;
    // the fs* methods below stay for the editor Plant (writes + in-app sync reads).
    @JavascriptInterface fun version(): String = safe.version()
    @JavascriptInterface fun fsRead(path: String): String = safe.readText(path)
    @JavascriptInterface fun fsReadBase64(path: String): String = safe.readBase64(path)
    @JavascriptInterface fun fsList(path: String): String = safe.list(path)
    @JavascriptInterface fun fsExists(path: String): String = safe.exists(path)
    @JavascriptInterface fun fsStat(path: String): String = safe.stat(path)
    @JavascriptInterface fun missionData(): String = safe.missionData()
    @JavascriptInterface fun serverStatus(): String = safe.serverStatus()

    // --- privileged (writes / side effects) -----------------------------
    @JavascriptInterface fun close() = priv.close()
    @JavascriptInterface fun setPullToRefresh(enabled: Boolean) = priv.setPullToRefresh(enabled)
    @JavascriptInterface fun setHotReload(enabled: Boolean) = priv.setHotReload(enabled)
    @JavascriptInterface fun fsWrite(path: String, content: String): String = priv.writeText(path, content)
    @JavascriptInterface fun fsWriteBase64(path: String, b64: String): String = priv.writeBase64(path, b64)
    @JavascriptInterface fun fsMkdir(path: String): String = priv.mkdir(path)
    @JavascriptInterface fun fsRemove(path: String): String = priv.remove(path)
    @JavascriptInterface fun fsRename(from: String, to: String): String = priv.rename(from, to)
    @JavascriptInterface fun missionSelect(id: Int) = priv.missionSelect(id)
    @JavascriptInterface fun missionClose(id: Int) = priv.missionClose(id)
    @JavascriptInterface fun missionDismiss() = priv.missionDismiss()
    @JavascriptInterface fun serverStart(kind: String): String = priv.serverStart(kind)
    @JavascriptInterface fun serverStop(kind: String): String = priv.serverStop(kind)
    @JavascriptInterface fun serverConfigure(json: String): String = priv.serverConfigure(json)
}
