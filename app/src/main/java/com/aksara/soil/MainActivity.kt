package com.aksara.soil

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.WebViewFeature
import com.aksara.soil.capability.PlantRepository
import com.aksara.soil.capability.PlantResolver
import com.aksara.soil.capability.WebRoot
import com.aksara.soil.capability.WebRootWatcher
import com.aksara.soil.capability.WebrootFs
import com.aksara.soil.lan.ServerManager

/**
 * Soil shell — Phase 0.
 *
 * A single Activity that hosts a stack of full-screen, chrome-less WebViews.
 * The bottom of the stack is the launcher (root index.html). Opening a link
 * with target="_blank" (or window.open) pushes a new full-screen window;
 * window.close() (or the back button) pops back toward the launcher.
 *
 * Everything is served from the on-device webroot over https://localhost/ via
 * WebViewClient.shouldInterceptRequest, which makes each Plant a secure context.
 */
class MainActivity : Activity() {

    private lateinit var stack: WindowStack
    private lateinit var mission: MissionControl
    private var watcher: WebRootWatcher? = null

    /** Pending <input type="file"> callback while the system picker is up. */
    private var pendingFiles: ValueCallback<Array<Uri>>? = null

    /** Open the SAF picker for a WebView <input type="file">. No storage permission needed. */
    fun pickFiles(params: WebChromeClient.FileChooserParams, cb: ValueCallback<Array<Uri>>) {
        pendingFiles?.onReceiveValue(null)
        pendingFiles = cb
        try {
            startActivityForResult(params.createIntent(), REQ_FILE_CHOOSER)
        } catch (_: Exception) {
            pendingFiles = null
            cb.onReceiveValue(null)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_FILE_CHOOSER) return
        val cb = pendingFiles ?: return
        pendingFiles = null
        cb.onReceiveValue(
            if (resultCode == RESULT_OK && data != null) {
                WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            } else {
                null
            },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        goEdgeToEdge()
        requestNotificationPermission()
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)

        WebRoot.ensureSeeded(this)
        ServerManager.loadPrefs(applicationContext)
        ServerManager.restore(applicationContext) // re-start servers left on

        val webRoot = WebRoot.dir(this)
        val resolver = PlantResolver(WebrootFs(webRoot), PlantRepository(webRoot))
        val shim = assets.open("shim.js").bufferedReader().use { it.readText() }

        // Route service-worker fetches through the same resolver so SW-based
        // Plants (e.g. Hono in a service worker) work offline.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE)) {
            ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(
                object : ServiceWorkerClientCompat() {
                    override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? =
                        resolver.resolve(request.url)?.toWebResourceResponse()
                },
            )
        }

        stack = WindowStack(this, resolver, webRoot, shim).apply {
            setBackgroundColor(Color.BLACK)
            onPickFiles = { params, cb -> pickFiles(params, cb) }
        }
        mission = MissionControl(stack)
        stack.onThreeFingerSwipeUp = { mission.toggle() }
        stack.onStackChanged = { mission.onStackChanged() }
        stack.onMissionDismiss = { mission.hide() }
        stack.onMissionInvalidate = { mission.refreshOrHide() }
        setContentView(stack)

        stack.open("https://localhost/")

        // Hot reload: reload the visible Plant (or Mission Control) whenever the
        // webroot changes on disk (edits pushed over WebDAV / dev-sync.sh).
        watcher = WebRootWatcher(webRoot) {
            if (!mission.reloadIfVisible()) stack.reloadTopIfEnabled()
        }.also { it.start() }
    }

    /**
     * Immersive full-screen: the whole display is the Plant's. Status and
     * navigation bars stay hidden and only appear transiently on an edge swipe,
     * then auto-hide again — the same behaviour as a full-screen game.
     */
    private fun goEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemBars()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun hideSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Re-assert immersive mode after transient bars, dialogs, or the recents screen.
        if (hasFocus) hideSystemBars()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val top = stack.top()
        when {
            mission.visible -> mission.hide()
            top != null && top.canGoBack() -> top.goBack()
            stack.closeTop() -> Unit
            else -> moveTaskToBack(true)
        }
    }

    override fun onDestroy() {
        watcher?.stop()
        stack.destroyAll()
        super.onDestroy()
    }

    private companion object {
        const val REQ_FILE_CHOOSER = 1001
    }
}
