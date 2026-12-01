package io.github.miuzarte.scrcpyforandroid.services

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class LocalWeChatPluginConfig(
    val device: String = "",
    val sourceId: String = "",
    val callbackUrl: String = "",
    val deviceApiBase: String = "",
    val secret: String = "",
    val androidUser: Int = 0,
    val bundleUrl: String = LocalWeChatPluginStore.DEFAULT_BUNDLE_URL,
    val bundleSha256: String = LocalWeChatPluginStore.DEFAULT_BUNDLE_SHA256,
    val bundleVersion: String = LocalWeChatPluginStore.DEFAULT_BUNDLE_VERSION,
    val lastConnectPort: Int = 0,
) {
    val isConfigured: Boolean
        get() = device.isNotBlank() &&
            resolvedCallbackUrl().startsWith("http") &&
            secret.trim().length >= 32

    fun resolvedSourceId(): String =
        sourceId.trim().ifBlank { "android-${device.trim()}" }

    fun resolvedCallbackUrl(): String {
        val raw = callbackUrl.trim()
        if (raw.isNotBlank()) return raw
        val dev = device.trim()
        if (dev.isBlank()) return ""
        return "https://clawkit.chat/api/admin/wechat/callback/$dev"
    }

    fun resolvedDeviceApiBase(): String {
        val raw = deviceApiBase.trim().trimEnd('/')
        if (raw.isNotBlank()) return raw
        val cb = resolvedCallbackUrl()
        val marker = "/callback/"
        val idx = cb.lastIndexOf(marker)
        if (idx > 0 && device.isNotBlank()) {
            return cb.substring(0, idx) + "/devices/" + device.trim()
        }
        return ""
    }
}

@Suppress("DEPRECATION")
object LocalWeChatPluginStore {
    const val DEFAULT_BUNDLE_VERSION = "1.0.0"
    const val DEFAULT_BUNDLE_URL =
        "https://msstest.sankuai.com/web-projects/static/hitl-platform/scrcpy-android/plugins/wechat-bridge-noroot-v1-arm64.tar.gz"
    const val DEFAULT_BUNDLE_SHA256 =
        "5a4263aa0012c9e3c455fd076f9e15af72e0bcd33089f8a387652c9c660000d4"
    const val REMOTE_PLUGIN_DIR = "/data/local/tmp/clawkit-wechat-plugin"

    private const val PREFS_NAME = "LocalWeChatPluginStore"
    private const val KEY_DEVICE = "device"
    private const val KEY_SOURCE_ID = "source_id"
    private const val KEY_CALLBACK_URL = "callback_url"
    private const val KEY_DEVICE_API_BASE = "device_api_base"
    private const val KEY_SECRET = "secret"
    private const val KEY_ANDROID_USER = "android_user"
    private const val KEY_BUNDLE_URL = "bundle_url"
    private const val KEY_BUNDLE_SHA256 = "bundle_sha256"
    private const val KEY_BUNDLE_VERSION = "bundle_version"
    private const val KEY_LAST_PORT = "last_connect_port"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        prettyPrint = true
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

    fun load(): LocalWeChatPluginConfig = runCatching {
        LocalWeChatPluginConfig(
            device = prefs.getString(KEY_DEVICE, "").orEmpty().trim(),
            sourceId = prefs.getString(KEY_SOURCE_ID, "").orEmpty().trim(),
            callbackUrl = prefs.getString(KEY_CALLBACK_URL, "").orEmpty().trim(),
            deviceApiBase = prefs.getString(KEY_DEVICE_API_BASE, "").orEmpty().trim(),
            secret = prefs.getString(KEY_SECRET, "").orEmpty().trim(),
            androidUser = prefs.getInt(KEY_ANDROID_USER, 0).coerceAtLeast(0),
            bundleUrl = prefs.getString(KEY_BUNDLE_URL, DEFAULT_BUNDLE_URL)
                .orEmpty().trim().ifBlank { DEFAULT_BUNDLE_URL },
            bundleSha256 = prefs.getString(KEY_BUNDLE_SHA256, DEFAULT_BUNDLE_SHA256)
                .orEmpty().trim().ifBlank { DEFAULT_BUNDLE_SHA256 },
            bundleVersion = prefs.getString(KEY_BUNDLE_VERSION, DEFAULT_BUNDLE_VERSION)
                .orEmpty().trim().ifBlank { DEFAULT_BUNDLE_VERSION },
            lastConnectPort = prefs.getInt(KEY_LAST_PORT, 0).coerceIn(0, 65535),
        )
    }.getOrElse { LocalWeChatPluginConfig() }

    fun save(config: LocalWeChatPluginConfig) {
        prefs.edit {
            putString(KEY_DEVICE, config.device.trim())
            putString(KEY_SOURCE_ID, config.sourceId.trim())
            putString(KEY_CALLBACK_URL, config.callbackUrl.trim())
            putString(KEY_DEVICE_API_BASE, config.deviceApiBase.trim())
            putString(KEY_SECRET, config.secret.trim())
            putInt(KEY_ANDROID_USER, config.androidUser.coerceAtLeast(0))
            putString(KEY_BUNDLE_URL, config.bundleUrl.trim().ifBlank { DEFAULT_BUNDLE_URL })
            putString(KEY_BUNDLE_SHA256, config.bundleSha256.trim().ifBlank { DEFAULT_BUNDLE_SHA256 })
            putString(KEY_BUNDLE_VERSION, config.bundleVersion.trim().ifBlank { DEFAULT_BUNDLE_VERSION })
            putInt(KEY_LAST_PORT, config.lastConnectPort.coerceIn(0, 65535))
        }
    }

    fun saveLastConnectPort(port: Int) {
        runCatching { prefs.edit { putInt(KEY_LAST_PORT, port.coerceIn(0, 65535)) } }
    }

    /**
     * Parses either a full wechat-bridge config.json or a compact wechat-cloud CLI
     * credential JSON (`{"base_url": "...", "device": "...", "secret": "..."}`).
     */
    fun parseConfigJson(
        raw: String,
        base: LocalWeChatPluginConfig = LocalWeChatPluginConfig(),
    ): LocalWeChatPluginConfig {
        val text = raw.trim()
        require(text.isNotEmpty()) { "剪贴板为空" }
        val root = json.parseToJsonElement(text).jsonObject
        val device = root.str("device").ifBlank { base.device }
        require(device.isNotBlank()) { "JSON 缺少 device 字段" }

        val secret = root.str("secret").ifBlank { base.secret }
        require(secret.length >= 32) { "JSON 中 secret 长度不足 32 位" }

        val baseUrl = root.str("base_url").ifBlank { root.str("server_base") }.trimEnd('/')
        val callbackUrl = root.str("callback_url").ifBlank {
            if (baseUrl.isNotBlank()) {
                val apiPrefix = if (baseUrl.endsWith("/api/admin/wechat")) {
                    baseUrl
                } else {
                    "$baseUrl/api/admin/wechat"
                }
                "$apiPrefix/callback/$device"
            } else {
                "https://clawkit.chat/api/admin/wechat/callback/$device"
            }
        }
        val deviceApiBase = root.str("device_api_base").ifBlank {
            if (baseUrl.isNotBlank()) {
                val apiPrefix = if (baseUrl.endsWith("/api/admin/wechat")) {
                    baseUrl
                } else {
                    "$baseUrl/api/admin/wechat"
                }
                "$apiPrefix/devices/$device"
            } else {
                ""
            }
        }
        val sourceId = root.str("source_id").ifBlank { "android-$device" }
        val androidUser = root["android_user"]?.jsonPrimitive?.intOrNull ?: base.androidUser

        return base.copy(
            device = device,
            sourceId = sourceId,
            callbackUrl = callbackUrl,
            deviceApiBase = deviceApiBase,
            secret = secret,
            androidUser = androidUser.coerceAtLeast(0),
        )
    }

    fun renderBridgeConfigJson(config: LocalWeChatPluginConfig): String {
        val device = config.device.trim()
        val cb = config.resolvedCallbackUrl()
        val apiBase = config.resolvedDeviceApiBase()
        val obj = buildJsonObject {
            put("device", device)
            put("source_id", config.resolvedSourceId())
            put("callback_url", cb)
            if (apiBase.isNotBlank()) {
                put("device_api_base", apiBase)
            }
            put("secret", config.secret.trim())
            put("android_user", config.androidUser.coerceAtLeast(0))
            put("no_root", true)
            put("commands_enabled", true)
            put("human_guard_enabled", false)
            put("moments_sync_enabled", false)
            put("command_poll_interval_ms", 2500)
            put("state_dir", "$REMOTE_PLUGIN_DIR/state")
            put("screen_lock_path", "$REMOTE_PLUGIN_DIR/screen.lock")
            put("ocr_bin", "$REMOTE_PLUGIN_DIR/ocr/rapidocr-cli")
            put("ocr_models_dir", "$REMOTE_PLUGIN_DIR/ocr/models")
            put("clip_helper_dex", "$REMOTE_PLUGIN_DIR/clip_helper.dex")
        }
        return json.encodeToString(JsonObject.serializer(), obj) + "\n"
    }

    private fun JsonObject.str(key: String): String =
        this[key]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }.orEmpty().trim()
}
