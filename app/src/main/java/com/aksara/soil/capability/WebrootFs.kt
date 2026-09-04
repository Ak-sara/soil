package com.aksara.soil.capability

import android.util.Base64
import org.json.JSONObject
import java.io.File

/**
 * Every file operation Soil performs on the webroot goes through here — one path
 * guard, one place. [resolve] canonicalises and refuses anything outside the
 * webroot (path traversal); the root itself is allowed (the "/" request resolves
 * to the webroot directory, which is not `startsWith(root + "/")`).
 *
 * Mutations throw [FsError] on failure; callers format that for their transport
 * (JSON for the JS bridge, an HTTP status for the LAN server). Reads of missing
 * files return empty/null rather than throwing, matching the previous behaviour.
 */
class WebrootFs(root: File) {

    /** Canonicalised up front so symlinks (e.g. /data/user/0 -> /data/data) don't break comparisons. */
    val root: File = root.canonicalFile

    class FsError(message: String) : Exception(message)

    data class Entry(val name: String, val dir: Boolean, val size: Long, val mtime: Long)

    data class Stat(val exists: Boolean, val dir: Boolean, val size: Long, val mtime: Long)

    /** Map a webroot-relative path to a real file, or null if it escapes the webroot. */
    fun resolve(path: String): File? {
        val f = File(root, path.trimStart('/')).canonicalFile
        return if (f.path == root.path || f.path.startsWith(root.path + File.separator)) f else null
    }

    private fun require(path: String): File =
        resolve(path) ?: throw FsError("path outside webroot")

    fun exists(path: String): Boolean = resolve(path)?.exists() == true

    fun stat(path: String): Stat {
        val f = resolve(path)
        return Stat(
            exists = f?.exists() == true,
            dir = f?.isDirectory == true,
            size = f?.length() ?: 0L,
            mtime = f?.lastModified() ?: 0L,
        )
    }

    fun readText(path: String): String =
        resolve(path)?.takeIf { it.isFile }?.readText() ?: ""

    fun readBytes(path: String): ByteArray? =
        resolve(path)?.takeIf { it.isFile }?.readBytes()

    fun readBase64(path: String): String =
        readBytes(path)?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: ""

    fun writeText(path: String, content: String) {
        val f = require(path)
        f.parentFile?.mkdirs()
        f.writeText(content)
    }

    fun writeBytes(path: String, bytes: ByteArray) {
        val f = require(path)
        f.parentFile?.mkdirs()
        f.writeBytes(bytes)
    }

    fun writeBase64(path: String, b64: String) =
        writeBytes(path, Base64.decode(b64, Base64.DEFAULT))

    fun list(path: String): List<Entry> {
        val dir = resolve(path) ?: return emptyList()
        return dir.listFiles()
            ?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            ?.map { Entry(it.name, it.isDirectory, it.length(), it.lastModified()) }
            ?: emptyList()
    }

    fun mkdir(path: String) {
        val f = require(path)
        if (!f.mkdirs()) throw FsError("mkdir failed")
    }

    fun remove(path: String) {
        val f = require(path)
        if (f.canonicalPath == root.canonicalPath) throw FsError("refusing to delete webroot")
        if (isProtected(f)) throw FsError("system Plant — protected from deletion")
        if (!f.deleteRecursively()) throw FsError("delete failed")
    }

    fun rename(from: String, to: String) {
        val a = require(from)
        val b = require(to)
        if (isProtected(a)) throw FsError("system Plant — protected from rename")
        b.parentFile?.mkdirs()
        if (!a.renameTo(b)) throw FsError("rename failed")
    }

    /**
     * Whether [file] is a protected top-level webroot entry that cannot be
     * removed or renamed through any Soil path (editor, JS bridge, WebDAV):
     * the launcher (`index.html`), the Mission Control overlay (`.mission`), or a
     * Plant directory whose `soil.json` declares `{"system": true}`.
     *
     * Only the entry *itself* is protected — files *inside* a system Plant stay
     * fully editable, addable, and deletable. The webroot root is refused by
     * [remove] separately.
     */
    fun isProtected(path: String): Boolean = resolve(path)?.let { isProtected(it) } ?: false

    fun isProtected(file: File): Boolean {
        val canon = file.canonicalFile
        if (canon.path == root.path) return true
        if (canon.parentFile?.canonicalFile?.path != root.path) return false // direct children only
        if (canon.name == "index.html" || canon.name == ".mission") return true
        val manifest = File(canon, "soil.json")
        return manifest.isFile && runCatching {
            JSONObject(manifest.readText()).optBoolean("system", false)
        }.getOrDefault(false)
    }
}
