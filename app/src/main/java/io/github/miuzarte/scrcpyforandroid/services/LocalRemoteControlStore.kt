package io.github.miuzarte.scrcpyforandroid.services

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class LocalRemoteControlConfig(
    val serverUrl: String = LocalRemoteControlStore.DEFAULT_SERVER_URL,
    val daemonUrl: String = LocalRemoteControlStore.DEFAULT_DAEMON_URL,
    val daemonSha256: String = LocalRemoteControlStore.DEFAULT_DAEMON_SHA256,
    val daemonVersion: String = LocalRemoteControlStore.DEFAULT_DAEMON_VERSION,
    val lastConnectPort: Int = 0,
    val autoStart: Boolean = true,
)

data class RemoteControlCliStatus(
    val online: Boolean = false,
    val deviceId: String = "",
    val hostname: String = "",
    val privilegeMode: String = "",
    val guestMode: Boolean = false,
    val lastError: String = "",
)

@Suppress("DEPRECATION")
object LocalRemoteControlStore {
    const val DEFAULT_SERVER_URL = "https://clawkit.chat"
    const val DEFAULT_DAEMON_VERSION = "0.1.6-android.1"
    const val DEFAULT_DAEMON_URL =
        "https://msstest.sankuai.com/web-projects/static/hitl-platform/clawkit-control/android/0.1.6-android.1/clawkit-control-daemon-arm64"
    const val DEFAULT_DAEMON_SHA256 =
        "9b56494610dc8fb3c3495b2e1420e99f3862e06334cf1221d1d0790484eec99c"
    const val REMOTE_DIR = "/data/local/tmp/clawkit-control"

    private const val PREFS_NAME = "LocalRemoteControlStore"
    private const val KEY_SERVER_URL = "server_url"
    private const val KEY_LAST_PORT = "last_connect_port"
    private const val KEY_AUTO_START = "auto_start"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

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

    fun load(): LocalRemoteControlConfig = runCatching {
        LocalRemoteControlConfig(
            serverUrl = prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL)
                .orEmpty()
                .trim()
                .ifBlank { DEFAULT_SERVER_URL },
            lastConnectPort = prefs.getInt(KEY_LAST_PORT, 0),
            autoStart = prefs.getBoolean(KEY_AUTO_START, true),
        )
    }.getOrDefault(LocalRemoteControlConfig())

    fun saveLastConnectPort(port: Int) {
        if (port !in 1..65535) return
        runCatching { prefs.edit { putInt(KEY_LAST_PORT, port) } }
    }

    fun saveAutoStart(enabled: Boolean) {
        runCatching { prefs.edit { putBoolean(KEY_AUTO_START, enabled) } }
    }

    internal fun parseCliStatusJson(raw: String): RemoteControlCliStatus? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching {
            val root = json.parseToJsonElement(raw.substring(start, end + 1)).jsonObject
            val data = root["data"]?.jsonObject ?: return null
            RemoteControlCliStatus(
                online = data["online"]?.jsonPrimitive?.booleanOrNull ?: false,
                deviceId = data["device_id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                hostname = data["hostname"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                privilegeMode = data["privilege_mode"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                guestMode = data["guest_mode"]?.jsonPrimitive?.booleanOrNull ?: false,
                lastError = data["last_error"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }.getOrNull()
    }
}
