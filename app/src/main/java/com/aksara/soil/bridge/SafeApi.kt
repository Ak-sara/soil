package com.aksara.soil.bridge

import com.aksara.soil.BuildConfig
import com.aksara.soil.capability.SoilApi
import com.aksara.soil.capability.WebrootFs
import com.aksara.soil.lan.ServerManager

/**
 * Read-only half of the JS bridge. Nothing here mutates the webroot, moves the
 * window stack, or binds a socket. The plant/list/stat JSON is produced by the
 * shared [SoilApi] so the bridge and the REST endpoints under `/_api/` return
 * byte-identical payloads.
 */
class SafeApi(
    private val fs: WebrootFs,
    private val api: SoilApi,
    private val missionJson: () -> String,
) {
    fun version(): String = BuildConfig.VERSION_NAME

    fun readText(path: String): String = fs.readText(path)

    fun readBase64(path: String): String = fs.readBase64(path)

    fun exists(path: String): String = fs.exists(path).toString()

    fun list(path: String): String = api.listJson(path)

    fun stat(path: String): String = api.statJson(path)

    fun missionData(): String = missionJson()

    fun serverStatus(): String = ServerManager.statusJson()
}
