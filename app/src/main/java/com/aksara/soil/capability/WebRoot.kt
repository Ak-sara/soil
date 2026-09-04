package com.aksara.soil.capability

import android.content.Context
import android.content.res.AssetManager
import java.io.File

/**
 * The webroot lives in internal storage so Plants can be added / removed at
 * runtime (the GitHub-sync Plant, the on-device editor, WebDAV). Bundled Plants
 * ship in assets/webroot and are copied out on first run, or whenever
 * seed.version changes.
 */
object WebRoot {

    private const val ASSET_ROOT = "webroot"
    private const val DIR_NAME = "webroot"

    fun dir(ctx: Context): File = File(ctx.filesDir, DIR_NAME)

    fun ensureSeeded(ctx: Context) {
        val root = dir(ctx)
        val bundledVersion = runCatching {
            ctx.assets.open("$ASSET_ROOT/seed.version").bufferedReader().use { it.readText().trim() }
        }.getOrDefault("0")

        val marker = File(root, "seed.version")
        val currentVersion = if (marker.isFile) marker.readText().trim() else null
        if (root.isDirectory && currentVersion == bundledVersion) return

        // Overlay the bundled Plants without wiping anything the user added.
        root.mkdirs()
        copyAsset(ctx.assets, ASSET_ROOT, root)
    }

    private fun copyAsset(assets: AssetManager, path: String, out: File) {
        val children = assets.list(path).orEmpty()
        if (children.isEmpty()) {
            runCatching {
                out.parentFile?.mkdirs()
                assets.open(path).use { input -> out.outputStream().use { input.copyTo(it) } }
            }
            return
        }
        out.mkdirs()
        for (child in children) copyAsset(assets, "$path/$child", File(out, child))
    }
}
