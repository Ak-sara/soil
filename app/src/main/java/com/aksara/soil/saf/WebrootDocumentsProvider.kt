package com.aksara.soil.saf

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import com.aksara.soil.BuildConfig
import com.aksara.soil.R
import com.aksara.soil.WebRoot
import com.aksara.soil.util.Mime
import java.io.File
import java.io.FileNotFoundException

/**
 * Exposes the webroot as a storage location in the Android file picker and in
 * SAF-aware file managers — browse, open, create, delete, rename Plants with no
 * runtime permissions and no developer mode. This is the production path for
 * managing Plants on the device without building a file-manager Plant.
 *
 * Document ids are `soil:<path-relative-to-webroot>`; `soil:` is the root.
 */
class WebrootDocumentsProvider : DocumentsProvider() {

    private lateinit var baseDir: File
    private val authority get() = "${BuildConfig.APPLICATION_ID}.documents"

    override fun onCreate(): Boolean {
        // Canonicalised so the "$ROOT_ID:" (root) document id resolves to baseDir
        // itself and passes the traversal guard.
        baseDir = WebRoot.dir(context!!).apply { mkdirs() }.canonicalFile
        return true
    }

    // --- roots / documents ------------------------------------------------

    override fun queryRoots(projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION).apply {
            newRow().apply {
                add(Root.COLUMN_ROOT_ID, ROOT_ID)
                add(Root.COLUMN_DOCUMENT_ID, "$ROOT_ID:")
                add(Root.COLUMN_TITLE, "Soil")
                add(Root.COLUMN_SUMMARY, "Plants")
                add(
                    Root.COLUMN_FLAGS,
                    Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD or Root.FLAG_LOCAL_ONLY,
                )
                add(Root.COLUMN_MIME_TYPES, "*/*")
                add(Root.COLUMN_AVAILABLE_BYTES, baseDir.freeSpace)
                add(Root.COLUMN_ICON, R.drawable.ic_launcher_foreground)
            }
        }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION).apply {
            includeFile(this, resolve(documentId))
        }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION).apply {
        setNotificationUri(
            context!!.contentResolver,
            DocumentsContract.buildChildDocumentsUri(authority, parentDocumentId),
        )
        resolve(parentDocumentId).listFiles()?.forEach { includeFile(this, it) }
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor =
        ParcelFileDescriptor.open(resolve(documentId), ParcelFileDescriptor.parseMode(mode))

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        resolve(documentId).canonicalPath.startsWith(resolve(parentDocumentId).canonicalPath + File.separator)

    // --- mutations ------------------------------------------------------

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val target = uniqueChild(resolve(parentDocumentId), displayName)
        val ok = if (mimeType == Document.MIME_TYPE_DIR) target.mkdirs() else target.createNewFile()
        if (!ok) throw FileNotFoundException("could not create $displayName")
        notifyParent(parentDocumentId)
        return docIdOf(target)
    }

    override fun deleteDocument(documentId: String) {
        val file = resolve(documentId)
        val parent = file.parentFile
        if (!file.deleteRecursively()) throw FileNotFoundException("could not delete $documentId")
        notifyParent(docIdOf(parent ?: baseDir))
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        val src = resolve(documentId)
        val dst = uniqueChild(src.parentFile ?: baseDir, displayName)
        if (!src.renameTo(dst)) throw FileNotFoundException("could not rename $documentId")
        notifyParent(docIdOf(src.parentFile ?: baseDir))
        return docIdOf(dst)
    }

    // --- helpers ------------------------------------------------------

    private fun resolve(documentId: String): File {
        val rel = documentId.substringAfter(':', "")
        val file = File(baseDir, rel).canonicalFile
        if (file != baseDir && !file.path.startsWith(baseDir.canonicalPath + File.separator)) {
            throw FileNotFoundException("outside webroot: $documentId")
        }
        return file
    }

    private fun docIdOf(file: File): String {
        val rel = file.canonicalPath.removePrefix(baseDir.canonicalPath).trimStart(File.separatorChar)
        return "$ROOT_ID:$rel"
    }

    private fun uniqueChild(parent: File, name: String): File {
        var candidate = File(parent, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (candidate.exists()) candidate = File(parent, "$stem (${i++})$ext")
        return candidate
    }

    private fun includeFile(cursor: MatrixCursor, file: File) {
        if (!file.exists()) return
        val isDir = file.isDirectory
        var flags = Document.FLAG_SUPPORTS_WRITE or
            Document.FLAG_SUPPORTS_DELETE or
            Document.FLAG_SUPPORTS_RENAME
        if (isDir) flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
        cursor.newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, docIdOf(file))
            add(Document.COLUMN_DISPLAY_NAME, if (file == baseDir) "Soil" else file.name)
            add(Document.COLUMN_SIZE, file.length())
            add(Document.COLUMN_MIME_TYPE, if (isDir) Document.MIME_TYPE_DIR else Mime.of(file.name))
            add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
            add(Document.COLUMN_FLAGS, flags)
        }
    }

    private fun notifyParent(parentDocumentId: String) {
        context?.contentResolver?.notifyChange(
            DocumentsContract.buildChildDocumentsUri(authority, parentDocumentId),
            null,
        )
    }

    companion object {
        private const val ROOT_ID = "soil"

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_MIME_TYPES,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_AVAILABLE_BYTES,
        )

        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE,
        )
    }
}
