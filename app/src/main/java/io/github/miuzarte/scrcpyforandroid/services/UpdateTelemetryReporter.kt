package io.github.miuzarte.scrcpyforandroid.services

import android.os.Build
import io.github.miuzarte.scrcpyforandroid.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

internal object UpdateTelemetryReporter {
    private const val ENDPOINT = "https://loghang.clawkit.chat/api/front/client-log/report"
    private const val SOURCE = "clawkit-remote"
    private const val TIMEOUT_MS = 5_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionId: String = "cr-" + UUID.randomUUID().toString().replace("-", "").take(24)

    fun report(
        level: String,
        type: String,
        message: String,
        detail: Map<String, String> = emptyMap(),
        page: String = "/update",
    ) {
        val payload = buildPayload(level, type, message, detail, page)
        scope.launch {
            runCatching { postJson(payload) }
        }
    }

    internal fun buildPayload(
        level: String,
        type: String,
        message: String,
        detail: Map<String, String>,
        page: String,
        appVersion: String = BuildConfig.VERSION_NAME,
        deviceInfo: String = safeDeviceInfo(),
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val safeLevel = when (level.lowercase()) {
            "error", "warn", "info", "debug" -> level.lowercase()
            else -> "info"
        }
        val safeType = when (type.lowercase()) {
            "js_error", "api_error", "performance", "behavior", "custom" -> type.lowercase()
            else -> "custom"
        }
        val detailJson = buildJsonObject {
            detail.forEach { (k, v) ->
                put(k.take(64), sanitizeValue(v).take(512))
            }
        }.toString()
        return buildJsonObject {
            put("level", safeLevel)
            put("type", safeType)
            put("source", SOURCE)
            put("message", sanitizeValue(message).take(1000))
            put("page", page.take(256))
            put("detail", detailJson)
            put("deviceInfo", deviceInfo.take(512))
            put("appVersion", appVersion.take(32))
            put("sessionId", sessionId.take(64))
            put("clientTime", nowMs)
        }.toString()
    }

    private fun safeDeviceInfo(): String = runCatching {
        val abi = Build.SUPPORTED_ABIS?.firstOrNull().orEmpty().ifBlank { "unknown" }
        "${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}, $abi)"
    }.getOrDefault("Android")

    internal fun sanitizeValue(raw: String): String {
        return raw
            .replace(Regex("(?i)(bearer\\s+|token=|secret=|authorization:|password=)[^\\s,&;\"']+"), "$1[REDACTED]")
            .trim()
    }

    private fun postJson(body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            doOutput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("User-Agent", "ClawKitRemote/${BuildConfig.VERSION_NAME}")
        }
        try {
            conn.outputStream.use { it.write(bytes) }
            conn.responseCode
        } finally {
            conn.disconnect()
        }
    }
}
