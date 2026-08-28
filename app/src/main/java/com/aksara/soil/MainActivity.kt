package com.aksara.soil

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.aksara.soil.server.ServerManager
import com.aksara.soil.ui.ShellContainer
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.WebViewFeature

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
    private lateinit var container: ShellContainer
    private var missionView: WebView? = null
    private var watcher: WebRootWatcher? = null

    private val missionVisible get() = missionView != null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        goEdgeToEdge()
        requestNotificationPermission()
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)

        WebRoot.ensureSeeded(this)
        ServerManager.loadPrefs(applicationContext)
        ServerManager.restore(applicationContext) // re-start servers left on
        val server = PlantServer(WebRoot.dir(this))

        // Route service-worker fetches through the same resolver so SW-based
        // Plants (e.g. Hono in a service worker) work offline.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE)) {
            ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(
                object : ServiceWorkerClientCompat() {
                    override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? =
                        server.resolve(request.url)
                },
            )
        }

        container = ShellContainer(this).apply {
            setBackgroundColor(Color.BLACK)
            onThreeFingerSwipeUp = { toggleMissionControl() }
        }
        setContentView(container)

        stack = WindowStack(this, container, server)
        stack.onStackChanged = { missionView?.bringToFront() }
        stack.onMissionDismiss = { hideMissionControl() }
        stack.onMissionInvalidate = {
            if (stack.size() <= 1) {
                hideMissionControl()
            } else {
                missionView?.evaluateJavascript("window.__soilMissionRefresh && window.__soilMissionRefresh()", null)
            }
        }
        stack.open("https://localhost/")

        // Hot reload: reload the visible Plant (or Mission Control) whenever the
        // webroot changes on disk (edits pushed over WebDAV / dev-sync.sh).
        watcher = WebRootWatcher(WebRoot.dir(this)) {
            if (missionView != null) missionView?.reload() else stack.reloadTopIfEnabled()
        }.also { it.start() }
    }

    /** Mission Control is just webroot/.mission/ rendered in a full-screen overlay WebView. */
    private fun toggleMissionControl() {
        if (missionVisible) {
            hideMissionControl()
            return
        }
        if (stack.size() <= 1) return // nothing to switch between
        stack.snapshotTop()
        val view = stack.newDetached("https://localhost/.mission/")
        container.addView(
            view,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        view.bringToFront()
        missionView = view
    }

    private fun hideMissionControl() {
        missionView?.let {
            container.removeView(it)
            it.destroy()
        }
        missionView = null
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
            missionVisible -> hideMissionControl()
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
}
