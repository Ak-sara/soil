package com.aksara.soil.capability

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Per-Plant capability grants. A Plant declares what it needs in its `soil.json`
 * (`"capabilities": { "fs": "somedir/" | true, ... }`); the user allows or denies
 * once and it is remembered here. Plants with `"system": true` are trusted
 * automatically and never prompt.
 *
 * Storage + policy only. The interactive Allow/Deny dialog lives in
 * `PrivilegedApi` (it needs the Activity) and calls [set] with the answer.
 */
class Grants(private val ctx: Context, private val webRoot: File) {

    private val prefs = ctx.getSharedPreferences("soil_grants", Context.MODE_PRIVATE)

    enum class State { GRANTED, DENIED, ASK }

    private fun key(plant: String, cap: String) = "$plant|$cap"
    private fun manifest(plant: String) = File(webRoot, "$plant/soil.json").takeIf { it.isFile }

    fun isSystem(plant: String): Boolean =
        manifest(plant)?.let {
            runCatching { JSONObject(it.readText()).optBoolean("system", false) }.getOrDefault(false)
        } ?: false

    /**
     * The scope this Plant's soil.json asks for [cap]: a comma-joined string
     * ("fs": "dir/", "net": ["a.com","b.com"] → "a.com,b.com"), "*" for `true`,
     * or null if undeclared.
     */
    fun declared(plant: String, cap: String): String? {
        val m = manifest(plant) ?: return null
        return runCatching {
            val caps = JSONObject(m.readText()).optJSONObject("capabilities") ?: return null
            if (!caps.has(cap)) return null
            when (val v = caps.get(cap)) {
                is Boolean -> if (v) "*" else null
                is String -> v
                is JSONArray -> (0 until v.length()).joinToString(",") { v.optString(it).trim() }
                else -> "*"
            }
        }.getOrNull()
    }

    fun state(plant: String, cap: String): State = when (prefs.getString(key(plant, cap), null)) {
        "granted" -> State.GRANTED
        "denied" -> State.DENIED
        else -> State.ASK
    }

    fun set(plant: String, cap: String, granted: Boolean) =
        prefs.edit().putString(key(plant, cap), if (granted) "granted" else "denied").apply()

    fun revoke(plant: String, cap: String) = prefs.edit().remove(key(plant, cap)).apply()

    fun rawKeys(): List<String> = prefs.all.keys.sorted()

    /** Is [target] (a webroot-relative path) inside [scope] ("*" or a dir prefix)? */
    fun inScope(scope: String?, target: String): Boolean {
        if (scope == null) return false
        if (scope == "*") return true
        val norm = target.trimStart('/')
        val s = scope.trim().trimStart('/').trimEnd('/')
        return s.isNotEmpty() && (norm == s || norm.startsWith("$s/"))
    }

    /** Is [host] covered by [scope] ("*" or a comma list of hosts; matches subdomains)? */
    fun hostAllowed(scope: String?, host: String): Boolean {
        if (scope == null) return false
        if (scope == "*") return true
        val h = host.lowercase()
        return scope.split(",").map { it.trim().lowercase() }.any {
            it.isNotEmpty() && (h == it || h.endsWith(".$it"))
        }
    }

    /** All recorded decisions, or just [onlyPlant]'s when given. */
    fun listJson(onlyPlant: String? = null): String {
        val arr = JSONArray()
        prefs.all.forEach { (k, v) ->
            val plant = k.substringBefore('|')
            if (onlyPlant != null && plant != onlyPlant) return@forEach
            val cap = k.substringAfter('|')
            arr.put(
                JSONObject()
                    .put("plant", plant)
                    .put("cap", cap)
                    .put("state", v)
                    .put("scope", declared(plant, cap) ?: ""),
            )
        }
        return arr.toString()
    }
}
