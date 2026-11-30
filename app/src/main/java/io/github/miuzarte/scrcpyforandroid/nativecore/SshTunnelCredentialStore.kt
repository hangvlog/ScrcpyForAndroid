package io.github.miuzarte.scrcpyforandroid.nativecore

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import io.github.miuzarte.scrcpyforandroid.services.AppRuntime

data class SshTunnelCredentials(
    val privateKeyPem: String = "",
    val passphrase: String = "",
    val wakeToken: String = "",
) {
    val hasPrivateKey: Boolean get() = privateKeyPem.isNotBlank()
    val hasWakeToken: Boolean get() = wakeToken.isNotBlank()
}

@Suppress("DEPRECATION")
object SshTunnelCredentialStore {
    private const val PREFS_NAME = "SshTunnelCredentials"

    private val prefs: SharedPreferences by lazy {
        val context = AppRuntime.context
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    fun get(deviceId: String): SshTunnelCredentials {
        if (deviceId.isBlank()) return SshTunnelCredentials()
        return runCatching {
            SshTunnelCredentials(
                privateKeyPem = prefs.getString(privateKeyKey(deviceId), "").orEmpty(),
                passphrase = prefs.getString(passphraseKey(deviceId), "").orEmpty(),
                wakeToken = prefs.getString(wakeTokenKey(deviceId), "").orEmpty(),
            )
        }.getOrElse { SshTunnelCredentials() }
    }

    fun hasPrivateKey(deviceId: String): Boolean =
        deviceId.isNotBlank() && runCatching {
            !prefs.getString(privateKeyKey(deviceId), "").isNullOrBlank()
        }.getOrDefault(false)

    fun hasWakeToken(deviceId: String): Boolean =
        deviceId.isNotBlank() && runCatching {
            !prefs.getString(wakeTokenKey(deviceId), "").isNullOrBlank()
        }.getOrDefault(false)

    fun savePrivateKey(deviceId: String, privateKeyPem: String, passphrase: String? = null) {
        require(deviceId.isNotBlank()) { "deviceId is blank" }
        val trimmed = privateKeyPem.trim()
        prefs.edit {
            if (trimmed.isBlank()) {
                remove(privateKeyKey(deviceId))
            } else {
                putString(privateKeyKey(deviceId), trimmed)
            }
            if (passphrase != null) {
                if (passphrase.isEmpty()) remove(passphraseKey(deviceId))
                else putString(passphraseKey(deviceId), passphrase)
            }
        }
    }

    fun saveWakeToken(deviceId: String, wakeToken: String) {
        require(deviceId.isNotBlank()) { "deviceId is blank" }
        val trimmed = wakeToken.trim()
        prefs.edit {
            if (trimmed.isBlank()) remove(wakeTokenKey(deviceId))
            else putString(wakeTokenKey(deviceId), trimmed)
        }
    }

    fun saveAll(deviceId: String, creds: SshTunnelCredentials) {
        require(deviceId.isNotBlank()) { "deviceId is blank" }
        prefs.edit {
            val key = creds.privateKeyPem.trim()
            if (key.isBlank()) remove(privateKeyKey(deviceId)) else putString(privateKeyKey(deviceId), key)
            if (creds.passphrase.isEmpty()) remove(passphraseKey(deviceId)) else putString(passphraseKey(deviceId), creds.passphrase)
            val tok = creds.wakeToken.trim()
            if (tok.isBlank()) remove(wakeTokenKey(deviceId)) else putString(wakeTokenKey(deviceId), tok)
        }
    }

    fun delete(deviceId: String) {
        if (deviceId.isBlank()) return
        runCatching {
            prefs.edit {
                remove(privateKeyKey(deviceId))
                remove(passphraseKey(deviceId))
                remove(wakeTokenKey(deviceId))
            }
        }
    }

    private fun privateKeyKey(id: String) = "ssh.$id.private_key"
    private fun passphraseKey(id: String) = "ssh.$id.passphrase"
    private fun wakeTokenKey(id: String) = "ssh.$id.wake_token"
}
