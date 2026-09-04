package com.aksara.soil.capability

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * A per-Plant secret store: `window.Soil.secrets`. Values are AES-256-GCM
 * encrypted with a key that lives in the Android Keystore (never leaves the
 * secure element / TEE); the ciphertext sits in a plain SharedPreferences.
 *
 * There is deliberately **no getter exposed to JS** — a Plant can set / check /
 * delete / list-names of its own secrets, and `NetClient` can use a value to
 * sign an outbound request, but page JS (and any LLM it drives) never sees the
 * plaintext. Entries are namespaced by Plant, so a Plant only ever touches its
 * own — no grant needed (using a secret to exfiltrate is gated at `net`).
 */
class Secrets(ctx: Context) {

    private val prefs = ctx.getSharedPreferences("soil_secrets", Context.MODE_PRIVATE)

    private fun k(plant: String, name: String) = "$plant|$name"

    private fun masterKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }

    fun set(plant: String, name: String, value: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, masterKey()) }
        val blob = c.iv + c.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(k(plant, name), Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
    }

    /** Native-only. Returns the plaintext, or null if unset. */
    fun get(plant: String, name: String): String? {
        val blob = Base64.decode(prefs.getString(k(plant, name), null) ?: return null, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
            .apply { init(Cipher.DECRYPT_MODE, masterKey(), GCMParameterSpec(128, blob, 0, 12)) }
        return String(c.doFinal(blob, 12, blob.size - 12), Charsets.UTF_8)
    }

    fun has(plant: String, name: String) = prefs.contains(k(plant, name))

    fun delete(plant: String, name: String) = prefs.edit().remove(k(plant, name)).apply()

    fun names(plant: String): List<String> =
        prefs.all.keys.filter { it.startsWith("$plant|") }.map { it.substringAfter('|') }.sorted()

    private companion object {
        const val ALIAS = "soil_secrets_key"
    }
}
