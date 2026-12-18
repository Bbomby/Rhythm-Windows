// SPDX-License-Identifier: GPL-3.0-or-later
// Desktop version of the Android Keystore secret box: Windows DPAPI (current user) instead.
package chromahub.rhythm.app.features.streaming.data.provider

import android.content.SharedPreferences
import androidx.core.content.edit
import chromahub.rhythm.desktop.audio.NativeAudio
import java.util.Base64

internal class KeystoreSecretBox {
    private companion object { const val PREFIX = "dpapi:v1:" }

    fun isEncrypted(storedValue: String?) = !storedValue.isNullOrBlank() && storedValue.startsWith(PREFIX)

    fun encrypt(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        val enc = runCatching { NativeAudio.protect(plaintext.toByteArray(Charsets.UTF_8)) }.getOrNull()
            ?: error("Windows could not protect the password (DPAPI)")
        return PREFIX + Base64.getEncoder().encodeToString(enc)
    }

    fun decrypt(storedValue: String): String {
        if (!storedValue.startsWith(PREFIX)) return ""
        val raw = Base64.getDecoder().decode(storedValue.removePrefix(PREFIX))
        return runCatching { NativeAudio.unprotect(raw) }.getOrNull()?.toString(Charsets.UTF_8).orEmpty()
    }

    /** Never keeps a plaintext value: one found is encrypted in place. */
    fun readAndMigrate(prefs: SharedPreferences, key: String): String {
        val raw = prefs.getString(key, null).orEmpty()
        if (raw.isBlank()) return ""
        if (raw.startsWith(PREFIX)) return decrypt(raw)
        prefs.edit { putString(key, encrypt(raw)) }
        return raw
    }
}
