package io.github.miuzarte.scrcpyforandroid.nativecore

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import io.github.miuzarte.scrcpyforandroid.services.AppRuntime
import java.util.UUID

data class ClawKitSsoSession(
    val serverBase: String = ClawKitSsoStore.DEFAULT_SERVER_BASE,
    val accessToken: String = "",
    val refreshToken: String = "",
    val username: String = "",
    val nickname: String = "",
    val lastSyncSummary: String = "",
) {
    val isSignedIn: Boolean get() = accessToken.isNotBlank() || refreshToken.isNotBlank()
    val displayName: String get() = nickname.ifBlank { username }
}

@Suppress("DEPRECATION")
object ClawKitSsoStore {
    const val DEFAULT_SERVER_BASE = "https://clawkit.chat"
    private const val PREFS_NAME = "ClawKitSsoSession"

    private const val KEY_SERVER_BASE = "server_base"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_ACCESS_TOKEN = "access_token"
    private const val KEY_REFRESH_TOKEN = "refresh_token"
    private const val KEY_USERNAME = "username"
    private const val KEY_NICKNAME = "nickname"
    private const val KEY_LAST_SYNC = "last_sync_summary"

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

    fun getOrCreateDeviceId(): String = runCatching {
        val existing = prefs.getString(KEY_DEVICE_ID, "").orEmpty().trim()
        if (existing.length >= 12) return existing
        val created = "scrcpy-android-" + UUID.randomUUID().toString().replace("-", "").take(16)
        prefs.edit { putString(KEY_DEVICE_ID, created) }
        created
    }.getOrElse {
        "scrcpy-android-" + UUID.randomUUID().toString().replace("-", "").take(16)
    }

    fun load(): ClawKitSsoSession = runCatching {
        ClawKitSsoSession(
            serverBase = prefs.getString(KEY_SERVER_BASE, DEFAULT_SERVER_BASE)
                .orEmpty()
                .trim()
                .ifBlank { DEFAULT_SERVER_BASE },
            accessToken = prefs.getString(KEY_ACCESS_TOKEN, "").orEmpty(),
            refreshToken = prefs.getString(KEY_REFRESH_TOKEN, "").orEmpty(),
            username = prefs.getString(KEY_USERNAME, "").orEmpty(),
            nickname = prefs.getString(KEY_NICKNAME, "").orEmpty(),
            lastSyncSummary = prefs.getString(KEY_LAST_SYNC, "").orEmpty(),
        )
    }.getOrElse { ClawKitSsoSession() }

    fun save(session: ClawKitSsoSession) {
        val base = normalizeServerBase(session.serverBase)
        prefs.edit {
            putString(KEY_SERVER_BASE, base)
            putString(KEY_ACCESS_TOKEN, session.accessToken.trim())
            putString(KEY_REFRESH_TOKEN, session.refreshToken.trim())
            putString(KEY_USERNAME, session.username.trim())
            putString(KEY_NICKNAME, session.nickname.trim())
            putString(KEY_LAST_SYNC, session.lastSyncSummary.trim())
        }
    }

    fun clearAuthKeepServer() {
        runCatching {
            prefs.edit {
                remove(KEY_ACCESS_TOKEN)
                remove(KEY_REFRESH_TOKEN)
                remove(KEY_USERNAME)
                remove(KEY_NICKNAME)
                remove(KEY_LAST_SYNC)
            }
        }
    }

    fun normalizeServerBase(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isBlank()) return DEFAULT_SERVER_BASE
        return if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }
}
