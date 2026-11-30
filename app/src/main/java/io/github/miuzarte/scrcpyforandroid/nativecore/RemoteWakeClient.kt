package io.github.miuzarte.scrcpyforandroid.nativecore

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class RemoteWakeResult(
    val ok: Boolean,
    val tunnelRunning: Boolean = false,
    val statusCode: Int = 0,
    val message: String = "",
)

/**
 * Triggers optional HTTPS wake/stop endpoints so a rooted target phone (e.g. K60)
 * can keep wireless ADB & its reverse SSH tunnel off during idle standby and bring
 * them up on demand within 1-3 seconds.
 */
object RemoteWakeClient {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 10_000

    fun postAction(
        url: String,
        bearerToken: String = "",
        bodyJson: String = "{}",
    ): RemoteWakeResult {
        val targetUrl = url.trim()
        require(targetUrl.startsWith("https://") || targetUrl.startsWith("http://")) {
            "Invalid wake/stop URL: $targetUrl"
        }

        val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            val tok = bearerToken.trim()
            if (tok.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer $tok")
                setRequestProperty("X-Remote-Tunnel-Token", tok)
            }
        }

        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(bodyJson)
                writer.flush()
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                return RemoteWakeResult(
                    ok = false,
                    statusCode = code,
                    message = text.take(240).ifBlank { "HTTP $code" },
                )
            }
            val running = parseTunnelRunning(text)
            RemoteWakeResult(
                ok = true,
                tunnelRunning = running,
                statusCode = code,
                message = text.take(240),
            )
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseTunnelRunning(responseBody: String): Boolean {
        if (responseBody.isBlank()) return false
        return runCatching {
            val root = json.parseToJsonElement(responseBody).jsonObject
            val data = root["data"]?.jsonObject ?: root
            data["tunnel_running"]?.jsonPrimitive?.booleanOrNull
                ?: data["running"]?.jsonPrimitive?.booleanOrNull
                ?: false
        }.getOrDefault(false)
    }
}
