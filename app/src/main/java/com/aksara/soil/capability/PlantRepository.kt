package com.aksara.soil.capability

import org.json.JSONObject
import java.io.File

/**
 * Reads Plant metadata from the webroot: every direct subdirectory except
 * dotfolders is a Plant, described by an optional `soil.json` manifest plus
 * convention files (`cover.*`, `readme.md`).
 */
class PlantRepository(private val webRoot: File) {

    data class Plant(
        val id: String,
        val name: String,
        val description: String,
        val category: String,
        val version: String,
        val entry: String,
        val cover: String?,
        val hasReadme: Boolean,
    )

    fun list(): List<Plant> {
        val dirs = webRoot.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
            ?.sortedBy { it.name.lowercase() }
            ?: return emptyList()
        return dirs.map { dir ->
            val manifest = readManifest(File(dir, "soil.json"))
            val cover = COVERS.firstOrNull { File(dir, it).isFile }
            Plant(
                id = dir.name,
                name = manifest?.optString("name")?.takeIf { it.isNotBlank() } ?: dir.name,
                description = manifest?.optString("description") ?: "",
                category = manifest?.optString("category") ?: "",
                version = manifest?.optString("version") ?: "",
                entry = "${dir.name}/",
                cover = cover?.let { "${dir.name}/$it" },
                hasReadme = File(dir, "readme.md").isFile || File(dir, "README.md").isFile,
            )
        }
    }

    private fun readManifest(file: File): JSONObject? = try {
        if (file.isFile) JSONObject(file.readText()) else null
    } catch (_: Exception) {
        null
    }

    private companion object {
        val COVERS = listOf("cover.svg", "cover.png", "cover.webp", "cover.jpg")
    }
}
