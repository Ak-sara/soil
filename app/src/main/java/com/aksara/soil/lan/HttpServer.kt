package com.aksara.soil.lan

import android.util.Base64
import com.aksara.soil.capability.Mime
import com.aksara.soil.capability.PlantRepository
import com.aksara.soil.capability.Resolution
import com.aksara.soil.capability.SoilApi
import com.aksara.soil.capability.WebrootFs
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.net.URI
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * LAN-facing static file server for the webroot, with a minimal WebDAV layer so
 * the same directory can be mounted and edited from a desktop (Cyberduck,
 * rclone, VS Code WebDAV, or Finder). Binds all interfaces.
 *
 * Not implemented yet: Range requests, real lock enforcement (LOCK always
 * succeeds so class-2 clients like Finder will write).
 */
class HttpServer(
    port: Int,
    webRoot: File,
    private val authUser: String?,
    private val authPassword: String?,
    /** IPs allowed to use the mutating / PROPFIND verbs. Empty = no IP restriction. */
    private val writers: List<String> = emptyList(),
) : NanoHTTPD("0.0.0.0", port) {

    private val fs = WebrootFs(webRoot)
    private val root: File = fs.root
    private val api = SoilApi(fs, PlantRepository(fs.root))

    private fun httpDate(time: Long): String =
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("GMT") }
            .format(Date(time))

    override fun serve(session: IHTTPSession): Response {
        // CORS preflight: answer before auth (browsers send no credentials on OPTIONS).
        if (session.method?.name == "OPTIONS") return cors(session, options())
        return cors(session, dispatch(session))
    }

    private fun dispatch(session: IHTTPSession): Response = try {
        if (!authorized(session)) {
            newFixedLengthResponse(Response.Status.UNAUTHORIZED, MIME_PLAINTEXT, "Authentication required")
                .apply { addHeader("WWW-Authenticate", "Basic realm=\"Soil\"") }
        } else if (!writerAllowed(session)) {
            newFixedLengthResponse(
                Response.Status.FORBIDDEN, MIME_PLAINTEXT,
                "write access not allowed from ${session.remoteIpAddress}",
            )
        } else if (session.uri == "/_api" || session.uri.startsWith("/_api/")) {
            if (session.method?.name != "GET") {
                newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "GET only")
            } else {
                api.handle(session.uri.removePrefix("/_api"), allowProxy = false) {
                    session.parameters[it]?.firstOrNull()
                }.toNano()
            }
        } else {
            val target = resolve(session.uri)
            if (target == null) {
                newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Forbidden")
            } else {
                when (session.method?.name) {
                    "GET" -> getOrList(target, head = false)
                    "HEAD" -> getOrList(target, head = true)
                    "OPTIONS" -> options()
                    "PUT" -> put(session, target)
                    "DELETE" -> delete(target)
                    "MKCOL" -> mkcol(target)
                    "MOVE" -> moveOrCopy(session, target, move = true)
                    "COPY" -> moveOrCopy(session, target, move = false)
                    "PROPFIND" -> propfind(session, target)
                    "PROPPATCH" -> propOk(session, target)
                    "LOCK" -> lock(session, target)
                    "UNLOCK" -> newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_PLAINTEXT, "")
                    else -> newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "Method not allowed")
                }
            }
        }
    } catch (e: Exception) {
        newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Error: ${e.message}")
    }

    // --- helpers ---------------------------------------------------------------

    /**
     * Add permissive CORS headers so a browser / Tauri Plant on another origin can
     * use the WebDAV verbs. The Origin is reflected (with credentials) when present
     * so Basic auth still works; `*` otherwise.
     */
    private fun cors(session: IHTTPSession, resp: Response): Response {
        // NanoHTTPD 2.3.1 keep-alive desyncs when a browser sends a CORS preflight
        // and the real request on the same connection. setKeepAlive() is overridden
        // by the session afterwards, so pin the header explicitly.
        resp.setKeepAlive(false)
        resp.addHeader("Connection", "close")
        val origin = session.headers["origin"]
        resp.addHeader("Access-Control-Allow-Origin", origin ?: "*")
        resp.addHeader("Vary", "Origin")
        if (origin != null) resp.addHeader("Access-Control-Allow-Credentials", "true")
        resp.addHeader(
            "Access-Control-Allow-Methods",
            "OPTIONS, GET, HEAD, PUT, DELETE, MKCOL, MOVE, COPY, PROPFIND, PROPPATCH, LOCK, UNLOCK",
        )
        resp.addHeader(
            "Access-Control-Allow-Headers",
            session.headers["access-control-request-headers"]
                ?: "Authorization, Content-Type, Depth, Destination, Overwrite, If, Lock-Token",
        )
        resp.addHeader("Access-Control-Expose-Headers", "DAV, ETag, Lock-Token, Content-Length, Last-Modified")
        resp.addHeader("Access-Control-Max-Age", "600")
        return resp
    }

    /** Adapt a [Resolution] (from [SoilApi]) to a NanoHTTPD response. */
    private fun Resolution.toNano(): Response {
        val st = Response.Status.lookup(status) ?: Response.Status.OK
        val resp = if (length >= 0) {
            newFixedLengthResponse(st, mime, open(), length)
        } else {
            newChunkedResponse(st, mime, open())
        }
        headers.forEach { (k, v) -> resp.addHeader(k, v) }
        return resp
    }

    /** GET/HEAD/OPTIONS are always allowed; other verbs need the client IP in [writers] (or loopback). */
    private fun writerAllowed(session: IHTTPSession): Boolean {
        if (writers.isEmpty()) return true
        if (session.method?.name in READ_METHODS) return true
        val ip = session.remoteIpAddress
        return ip in writers || ip in LOOPBACK
    }

    private fun authorized(session: IHTTPSession): Boolean {
        if (authPassword.isNullOrEmpty()) return true
        val header = session.headers["authorization"] ?: return false
        if (!header.startsWith("Basic ")) return false
        val decoded = try {
            String(Base64.decode(header.removePrefix("Basic "), Base64.DEFAULT))
        } catch (_: Exception) {
            return false
        }
        val sep = decoded.indexOf(':')
        if (sep < 0) return false
        return decoded.substring(0, sep) == (authUser ?: "") && decoded.substring(sep + 1) == authPassword
    }

    /** Map a request path to a file inside the webroot, or null on traversal. */
    private fun resolve(uri: String): File? =
        fs.resolve(URLDecoder.decode(uri, "UTF-8"))

    private fun hrefOf(file: File): String {
        val rel = file.path.removePrefix(root.path).replace(File.separatorChar, '/')
        val base = if (rel.isEmpty()) "/" else rel
        return if (file.isDirectory && !base.endsWith("/")) "$base/" else base
    }

    // --- methods -------------------------------------------------------------

    private fun getOrList(file: File, head: Boolean): Response {
        if (file.isDirectory) {
            val index = File(file, "index.html")
            if (index.isFile) return fileResponse(index, head)
            return newFixedLengthResponse(Response.Status.OK, "text/html", directoryListing(file))
        }
        if (!file.isFile) return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found")
        return fileResponse(file, head)
    }

    private fun fileResponse(file: File, head: Boolean): Response {
        val response = if (head) {
            newFixedLengthResponse(Response.Status.OK, Mime.of(file.name), ByteArrayInputStream(ByteArray(0)), 0)
        } else {
            newFixedLengthResponse(Response.Status.OK, Mime.of(file.name), FileInputStream(file), file.length())
        }
        response.addHeader("Last-Modified", httpDate(file.lastModified()))
        response.addHeader("Accept-Ranges", "none")
        return response
    }

    private fun options(): Response =
        newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_PLAINTEXT, "").apply {
            addHeader("DAV", "1, 2")
            addHeader("MS-Author-Via", "DAV")
            addHeader(
                "Allow",
                "OPTIONS, GET, HEAD, PUT, DELETE, MKCOL, MOVE, COPY, PROPFIND, PROPPATCH, LOCK, UNLOCK",
            )
        }

    private fun put(session: IHTTPSession, file: File): Response {
        file.parentFile?.mkdirs()
        val length = session.headers["content-length"]?.toLongOrNull() ?: -1L
        file.outputStream().use { out ->
            val input = session.inputStream
            if (length >= 0) {
                val buffer = ByteArray(16 * 1024)
                var remaining = length
                while (remaining > 0) {
                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    remaining -= read
                }
            } else {
                input.copyTo(out)
            }
        }
        return newFixedLengthResponse(Response.Status.CREATED, MIME_PLAINTEXT, "")
    }

    private fun delete(file: File): Response {
        if (!file.exists()) return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found")
        if (file == root) return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Cannot delete root")
        if (fs.isProtected(file)) return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Protected system Plant")
        file.deleteRecursively()
        return newFixedLengthResponse(Response.Status.NO_CONTENT, MIME_PLAINTEXT, "")
    }

    private fun mkcol(file: File): Response {
        if (file.exists()) return newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "Exists")
        return if (file.mkdir()) {
            newFixedLengthResponse(Response.Status.CREATED, MIME_PLAINTEXT, "")
        } else {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "mkdir failed")
        }
    }

    private fun moveOrCopy(session: IHTTPSession, source: File, move: Boolean): Response {
        val destHeader = session.headers["destination"]
            ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "No Destination")
        val destPath = try {
            URI(destHeader).path
        } catch (_: Exception) {
            destHeader
        }
        val dest = resolve(destPath)
            ?: return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Bad Destination")
        if (move && fs.isProtected(source)) {
            return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Protected system Plant")
        }
        val overwrite = session.headers["overwrite"]?.uppercase() != "F"
        val existed = dest.exists()
        if (existed && !overwrite) {
            return newFixedLengthResponse(Response.Status.PRECONDITION_FAILED, MIME_PLAINTEXT, "Exists")
        }
        if (existed && fs.isProtected(dest)) {
            return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Protected system Plant")
        }
        dest.parentFile?.mkdirs()
        if (existed) dest.deleteRecursively()
        val ok = if (move) source.renameTo(dest) || (source.copyRecursivelyTo(dest).also { source.deleteRecursively() })
        else source.copyRecursivelyTo(dest)
        if (!ok) return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Failed")
        return newFixedLengthResponse(
            if (existed) Response.Status.NO_CONTENT else Response.Status.CREATED, MIME_PLAINTEXT, "",
        )
    }

    private fun File.copyRecursivelyTo(target: File): Boolean = try {
        copyRecursively(target, overwrite = true); true
    } catch (_: Exception) {
        false
    }

    private fun propfind(session: IHTTPSession, file: File): Response {
        if (!file.exists()) return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found")
        // Depth: 0 = self · 1 = self + immediate children · infinity = whole subtree.
        val depth = session.headers["depth"]?.lowercase() ?: "1"
        val maxLevels = when (depth) {
            "0" -> 0
            "infinity" -> PROPFIND_MAX_DEPTH
            else -> 1
        }
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="utf-8"?>""")
        sb.append("<D:multistatus xmlns:D=\"DAV:\">")
        sb.append(propEntry(file))
        if (file.isDirectory && maxLevels > 0) appendChildren(sb, file, maxLevels)
        sb.append("</D:multistatus>")
        return newFixedLengthResponse(MULTI_STATUS, "application/xml; charset=utf-8", sb.toString())
    }

    private fun appendChildren(sb: StringBuilder, dir: File, levels: Int) {
        val kids = dir.listFiles()
            ?.filterNot { it.name.startsWith(".") }
            ?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            ?: return
        for (k in kids) {
            sb.append(propEntry(k))
            if (k.isDirectory && levels > 1) appendChildren(sb, k, levels - 1)
        }
    }

    private fun propEntry(file: File): String {
        val isDir = file.isDirectory
        val resourceType = if (isDir) "<D:collection/>" else ""
        val size = if (isDir) "" else "<D:getcontentlength>${file.length()}</D:getcontentlength>"
        val contentType = if (isDir) "" else "<D:getcontenttype>${Mime.of(file.name)}</D:getcontenttype>"
        return buildString {
            append("<D:response>")
            append("<D:href>").append(xml(hrefOf(file))).append("</D:href>")
            append("<D:propstat><D:prop>")
            append("<D:displayname>").append(xml(file.name.ifEmpty { "/" })).append("</D:displayname>")
            append("<D:resourcetype>").append(resourceType).append("</D:resourcetype>")
            append(size)
            append(contentType)
            append("<D:getlastmodified>").append(httpDate(file.lastModified())).append("</D:getlastmodified>")
            append("</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat>")
            append("</D:response>")
        }
    }

    /** Accept PROPPATCH / return a successful multistatus without storing dead properties. */
    private fun propOk(session: IHTTPSession, file: File): Response {
        val xml = """<?xml version="1.0" encoding="utf-8"?>
            |<D:multistatus xmlns:D="DAV:"><D:response><D:href>${xml(hrefOf(file))}</D:href>
            |<D:propstat><D:prop/><D:status>HTTP/1.1 200 OK</D:status></D:propstat>
            |</D:response></D:multistatus>""".trimMargin()
        return newFixedLengthResponse(MULTI_STATUS, "application/xml; charset=utf-8", xml)
    }

    /** Grant any lock (no enforcement) so class-2 clients such as Finder will write. */
    private fun lock(session: IHTTPSession, file: File): Response {
        val token = "opaquelocktoken:" + UUID.randomUUID()
        val xml = """<?xml version="1.0" encoding="utf-8"?>
            |<D:prop xmlns:D="DAV:"><D:lockdiscovery><D:activelock>
            |<D:locktype><D:write/></D:locktype><D:lockscope><D:exclusive/></D:lockscope>
            |<D:depth>infinity</D:depth><D:timeout>Second-3600</D:timeout>
            |<D:locktoken><D:href>$token</D:href></D:locktoken>
            |<D:lockroot><D:href>${xml(hrefOf(file))}</D:href></D:lockroot>
            |</D:activelock></D:lockdiscovery></D:prop>""".trimMargin()
        return newFixedLengthResponse(Response.Status.OK, "application/xml; charset=utf-8", xml).apply {
            addHeader("Lock-Token", "<$token>")
        }
    }

    private fun directoryListing(dir: File): String = buildString {
        append("<!doctype html><meta charset=utf-8><title>")
        append(xml(hrefOf(dir)))
        append("</title><body style=\"font:14px -apple-system,system-ui,sans-serif;background:#0d0f0d;color:#e8efe8;padding:16px\">")
        append("<h3>").append(xml(hrefOf(dir))).append("</h3><ul>")
        dir.listFiles()?.filterNot { it.name.startsWith(".") }?.sortedBy { it.name.lowercase() }?.forEach {
            val name = it.name + if (it.isDirectory) "/" else ""
            append("<li><a style=\"color:#4caf50\" href=\"").append(xml(name)).append("\">").append(xml(name)).append("</a></li>")
        }
        append("</ul></body>")
    }

    private fun xml(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    companion object {
        private const val PROPFIND_MAX_DEPTH = 32 // cap on Depth: infinity walks
        private val READ_METHODS = setOf("GET", "HEAD", "OPTIONS")
        private val LOOPBACK = setOf("127.0.0.1", "::1", "0:0:0:0:0:0:0:1")

        private val MULTI_STATUS = object : Response.IStatus {
            override fun getDescription() = "207 Multi-Status"
            override fun getRequestStatus() = 207
        }
    }
}
