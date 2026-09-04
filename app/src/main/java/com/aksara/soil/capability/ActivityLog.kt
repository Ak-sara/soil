package com.aksara.soil.capability

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * A capped ring of privileged-call records — what a Plant did, when, and to
 * where. Backing store is a single SharedPreferences string (one JSON array),
 * so there is no DB lifecycle and `clear()` is trivial. Newest entries last.
 */
class ActivityLog(ctx: Context) {

    private val prefs = ctx.getSharedPreferences("soil_activity", Context.MODE_PRIVATE)

    @Synchronized
    fun record(plant: String, cap: String, detail: String) {
        val arr = read()
        arr.put(
            JSONObject()
                .put("ts", System.currentTimeMillis())
                .put("plant", plant.ifEmpty { "?" })
                .put("cap", cap)
                .put("detail", detail),
        )
        while (arr.length() > CAP) arr.remove(0)
        prefs.edit().putString("entries", arr.toString()).apply()
    }

    /** Up to [limit] most-recent entries (newest first), optionally only [onlyPlant]'s. */
    fun tail(limit: Int, onlyPlant: String?): String {
        val arr = read()
        val out = JSONArray()
        var i = arr.length() - 1
        while (i >= 0 && out.length() < limit) {
            val e = arr.optJSONObject(i)
            if (e != null && (onlyPlant == null || e.optString("plant") == onlyPlant)) out.put(e)
            i--
        }
        return out.toString()
    }

    fun clear() = prefs.edit().remove("entries").apply()

    private fun read(): JSONArray =
        runCatching { JSONArray(prefs.getString("entries", "[]")) }.getOrDefault(JSONArray())

    private companion object {
        const val CAP = 300
    }
}
