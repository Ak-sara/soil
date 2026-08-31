package com.aksara.soil.capability

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.FileInputStream

/**
 * Soil's built-in REST API, reachable under `/_api/` from a Plant regardless of
 * transport — `PlantResolver` serves it in-app (`https://localhost/_api/...`) and
 * `lan/HttpServer` serves it over the LAN. Read-only: it exposes the same surface
 * as the safe half of the JS bridge, so a Plant can use plain `fetch` instead of
 * the non-portable `window.Soil`.
 *
 *   GET /_api/plants                    -> [{id,name,description,category,version,entry,cover,hasReadme}]
 *   GET /_api/fs/list?path=hello        -> [{name,dir,size,mtime}]
 *   GET /_api/fs/stat?path=hello        -> {exists,dir,size,mtime}
 *   GET /_api/fs/exists?path=hello      -> {exists:bool}
 *   GET /_api/fs/read?path=hello/x.txt  -> the file bytes (Content-Type from the extension)
 */
class SoilApi(
    private val fs: WebrootFs,
    private val plants: PlantRepository,
) {
    /**
     * [sub] is the path after `_api/` (e.g. "plants", "fs/list"); [param] reads a
     * query value. [allowProxy] gates `/_api/proxy` — on for the in-app resolver,
     * off for the LAN server so the phone isn't an open proxy on the network.
     */
    fun handle(sub: String, allowProxy: Boolean = true, param: (String) -> String?): Resolution = when (sub.trim('/')) {
        "plants" -> json(200, plantsJson())
        "fs", "fs/list" -> json(200, listJson(param("path").orEmpty()))
        "fs/stat" -> json(200, statJson(param("path").orEmpty()))
        "fs/exists" -> json(200, JSONObject().put("exists", fs.exists(param("path").orEmpty())).toString())
        "fs/read" -> readFile(param("path").orEmpty())
        "proxy" -> if (allowProxy) StreamProxy.handle(param("url")) else json(403, """{"error":"proxy is in-app only"}""")
        else -> json(404, """{"error":"no such endpoint"}""")
    }

    fun plantsJson(): String {
        val arr = JSONArray()
        for (p in plants.list()) {
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("description", p.description)
                    put("category", p.category)
                    put("version", p.version)
                    put("entry", p.entry)
                    put("cover", p.cover ?: JSONObject.NULL)
                    put("hasReadme", p.hasReadme)
                },
            )
        }
        return arr.toString()
    }

    fun listJson(path: String): String {
        val arr = JSONArray()
        for (e in fs.list(path)) {
            arr.put(
                JSONObject().apply {
                    put("name", e.name)
                    put("dir", e.dir)
                    put("size", e.size)
                    put("mtime", e.mtime)
                },
            )
        }
        return arr.toString()
    }

    fun statJson(path: String): String {
        val s = fs.stat(path)
        return JSONObject().apply {
            put("exists", s.exists)
            put("dir", s.dir)
            put("size", s.size)
            put("mtime", s.mtime)
        }.toString()
    }

    private fun readFile(path: String): Resolution {
        val f = fs.resolve(path)?.takeIf { it.isFile }
            ?: return json(404, """{"error":"not found"}""")
        return Resolution(
            status = 200,
            reason = "OK",
            mime = Mime.of(f.name),
            encoding = "utf-8",
            length = f.length(),
            headers = CORS,
            open = { FileInputStream(f) },
        )
    }

    private fun json(status: Int, body: String): Resolution {
        val bytes = body.toByteArray()
        return Resolution(
            status = status,
            reason = if (status == 200) "OK" else "Error",
            mime = "application/json",
            encoding = "utf-8",
            length = bytes.size.toLong(),
            headers = CORS,
            open = { ByteArrayInputStream(bytes) },
        )
    }

    private companion object {
        val CORS = mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Cache-Control" to "no-store",
        )
    }
}
