package com.aksara.soil.capability

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * A tiny SQL capability for Plants: `window.Soil.sql`. Each named database is a
 * real SQLite file in the app's private `databases/` dir (NOT the webroot, so it
 * is never served, synced, or listed as Plant content). Names are `[A-Za-z0-9_-]`
 * only — no path separators, no traversal.
 *
 * Every db is transparently namespaced by the calling Plant (`<plant>__<name>`),
 * so Plants are isolated by construction — no permission prompt needed. `list()`
 * shows only the caller's own databases, with the prefix stripped.
 *
 * Every method returns a JSON string: `{"error": "..."}` on failure, otherwise a
 * result object. Callers run on a WebView binder thread; SQLite does its own
 * locking, and open handles are cached per name.
 */
class SqlStore(private val ctx: Context, private val plantId: () -> String) {

    private val handles = ConcurrentHashMap<String, SQLiteDatabase>()
    private val nameRe = Regex("^[A-Za-z0-9_-]{1,64}$")

    private fun prefix(): String =
        plantId().ifEmpty { "_root" }.replace(Regex("[^A-Za-z0-9_-]"), "_") + "__"

    private fun file(name: String): String {
        require(nameRe.matches(name)) { "bad database name" }
        return prefix() + name
    }

    private fun db(name: String): SQLiteDatabase {
        val real = file(name)
        return handles.getOrPut(real) {
            SQLiteDatabase.openOrCreateDatabase(ctx.getDatabasePath(real).also { it.parentFile?.mkdirs() }, null)
        }
    }

    private fun bind(paramsJson: String?): Array<Any?> {
        val arr = runCatching { JSONArray(paramsJson ?: "[]") }.getOrDefault(JSONArray())
        return Array(arr.length()) { i ->
            when (val v = arr.get(i)) {
                JSONObject.NULL -> null
                is Int -> v.toLong()
                is Long, is Double, is String -> v
                is Boolean -> if (v) 1L else 0L
                else -> v.toString()
            }
        }
    }

    private fun err(e: Throwable) = JSONObject().put("error", e.message ?: e.toString()).toString()

    /** DDL / INSERT / UPDATE / DELETE — one statement. Returns `{changes, lastInsertRowid}`. */
    fun exec(name: String, sql: String, paramsJson: String?): String = try {
        val d = db(name)
        d.execSQL(sql, bind(paramsJson))
        d.rawQuery("SELECT changes(), last_insert_rowid()", null).use { c ->
            c.moveToFirst()
            JSONObject().put("changes", c.getLong(0)).put("lastInsertRowid", c.getLong(1)).toString()
        }
    } catch (e: Exception) { err(e) }

    /** SELECT — returns `{columns: [...], rows: [{col: val, ...}, ...]}`. Blobs come back base64. */
    fun query(name: String, sql: String, paramsJson: String?): String = try {
        val args = bind(paramsJson).map { it?.toString() }.toTypedArray()
        db(name).rawQuery(sql, args).use { c ->
            val cols = c.columnNames
            val rows = JSONArray()
            while (c.moveToNext()) {
                val row = JSONObject()
                for (i in cols.indices) {
                    row.put(
                        cols[i],
                        when (c.getType(i)) {
                            android.database.Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                            android.database.Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                            android.database.Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                            android.database.Cursor.FIELD_TYPE_BLOB -> Base64.encodeToString(c.getBlob(i), Base64.NO_WRAP)
                            else -> c.getString(i)
                        },
                    )
                }
                rows.put(row)
            }
            JSONObject().put("columns", JSONArray(cols.toList())).put("rows", rows).toString()
        }
    } catch (e: Exception) { err(e) }

    /** The caller's own database names (prefix stripped; excludes -wal / -shm / -journal). */
    fun list(): String = try {
        val p = prefix()
        val names = ctx.getDatabasePath("x").parentFile?.listFiles()
            ?.filter {
                it.isFile && it.name.startsWith(p) &&
                    !it.name.endsWith("-wal") && !it.name.endsWith("-shm") && !it.name.endsWith("-journal")
            }
            ?.map { it.name.removePrefix(p) }?.sorted() ?: emptyList()
        JSONArray(names).toString()
    } catch (e: Exception) { err(e) }

    fun drop(name: String): String = try {
        val real = file(name)
        handles.remove(real)?.close()
        JSONObject().put("deleted", ctx.deleteDatabase(real)).toString()
    } catch (e: Exception) { err(e) }
}
