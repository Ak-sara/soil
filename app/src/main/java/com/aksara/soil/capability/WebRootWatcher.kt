package com.aksara.soil.capability

import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File

/**
 * Recursively watches the webroot and fires [onChange] — debounced, on the main
 * thread — whenever a file is written, created, moved or deleted. This is what
 * turns a WebDAV/`dev-sync.sh` edit into a hot reload of the open Plant.
 *
 * inotify on internal storage (`filesDir`) is reliable; this is the reason the
 * webroot stays there rather than on external storage.
 */
@Suppress("DEPRECATION")
class WebRootWatcher(
    private val root: File,
    private val debounceMs: Long = 200,
    private val onChange: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val observers = ArrayList<FileObserver>()

    private val fire = Runnable {
        Log.i(TAG, "webroot changed → reloading Plant")
        onChange()
    }

    fun start() {
        stop()
        watchTree(root)
        observers.forEach { it.startWatching() }
        Log.i(TAG, "watching ${observers.size} dirs under ${root.absolutePath}")
    }

    fun stop() {
        observers.forEach { it.stopWatching() }
        observers.clear()
        handler.removeCallbacks(fire)
    }

    private fun watchTree(dir: File) {
        if (!dir.isDirectory) return
        observers.add(newObserver(dir))
        dir.listFiles()?.forEach { if (it.isDirectory && !it.name.startsWith(".")) watchTree(it) }
    }

    private fun newObserver(dir: File): FileObserver =
        object : FileObserver(dir.absolutePath, MASK) {
            override fun onEvent(event: Int, name: String?) {
                if (name == null || name.startsWith(".")) return
                val child = File(dir, name)
                if (event and CREATE != 0 && child.isDirectory) {
                    // a new Plant directory — start watching it too
                    handler.post {
                        val o = newObserver(child)
                        observers.add(o)
                        o.startWatching()
                        child.listFiles()?.forEach {
                            if (it.isDirectory && !it.name.startsWith(".")) {
                                val sub = newObserver(it)
                                observers.add(sub)
                                sub.startWatching()
                            }
                        }
                    }
                }
                handler.removeCallbacks(fire)
                handler.postDelayed(fire, debounceMs)
            }
        }

    private companion object {
        const val TAG = "Soil"
        const val MASK = FileObserver.CLOSE_WRITE or
            FileObserver.MOVED_TO or
            FileObserver.MOVED_FROM or
            FileObserver.DELETE or
            FileObserver.CREATE
    }
}
