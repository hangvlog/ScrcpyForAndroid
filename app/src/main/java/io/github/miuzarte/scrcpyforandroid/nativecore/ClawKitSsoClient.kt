package io.github.miuzarte.scrcpyforandroid.nativecore

import io.github.miuzarte.scrcpyforandroid.models.SshTunnelImportPayload
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class SsoBeginResult(
    val state: String,
    val pollToken: String,
    val loginUrl: String,
    val expiresInSec: Int,
)

data class SsoAuthTokens(
    val accessToken: String,
    val refreshToken: String,
    val username: String,
    val nickname: String,
)

sealed interface SsoPollResult {
    data object Pending : SsoPollResult
    data class Authenticated(val tokens: SsoAuthTokens) : SsoPollResult
}

data class AdbKeySyncEntry(
    val hostId: String,
    val status: String,
    val added: Boolean = false,
    val alreadyPresent: Boolean = false,
    val error: String = "",
)

data class RemotePhoneBootstrapResult(
    val username: String,
    val nickname: String,
    val profiles: List<SshTunnelImportPayload>,
    val adbKeySync: List<AdbKeySyncEntry>,
)

class ClawKitHttpException(
    val statusCode: Int,
    override val message: String,
) : Exception(message)

object ClawKitSsoClient {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 22_000

    fun startBrowserSso(serverBase: String, deviceId: String): SsoBeginResult {
        val base = ClawKitSsoStore.normalizeServerBase(serverBase)
        val body = buildJsonObject { put("device_id", deviceId) }.toString()
        val raw = postJson("$base/api/codex-remote/sso/start", body)
        return parseBeginResponse(raw)
    }

    fun pollBrowserSso(serverBase: String, state: String, pollToken: String): SsoPollResult {
        val base = ClawKitSsoStore.normalizeServerBase(serverBase)
        val body = buildJsonObject {
            put("state", state)
            put("poll_token", pollToken)
        }.toString()
        val raw = postJson("$base/api/codex-remote/sso/poll", body)
        return parsePollResponse(raw)
    }

    fun loginWithPassword(
        serverBase: String,
        deviceId: String,
        username: String,
        password: String,
    ): SsoAuthTokens {
        val base = ClawKitSsoStore.normalizeServerBase(serverBase)
        val body = buildJsonObject {
            put("device_id", deviceId)
            put("username", username.trim())
            put("password", password)
        }.toString()
        val raw = postJson("$base/api/codex-remote/sso/password", body)
        return parseAuthTokens(raw)
    }

    fun refreshAccessToken(
        serverBase: String,
        deviceId: String,
        refreshToken: String,
    ): SsoAuthTokens {
        val base = ClawKitSsoStore.normalizeServerBase(serverBase)
        val body = buildJsonObject {
            put("device_id", deviceId)
            put("refresh_token", refreshToken)
        }.toString()
        val raw = postJson("$base/api/codex-remote/sso/refresh", body)
        return parseAuthTokens(raw)
    }

    fun bootstrapRemotePhones(
        serverBase: String,
        accessToken: String,
        adbPublicKey: String,
        deviceLabel: String,
        waitAdbSyncSec: Int = 10,
    ): RemotePhoneBootstrapResult {
        val base = ClawKitSsoStore.normalizeServerBase(serverBase)
        val body = buildJsonObject {
            if (adbPublicKey.isNotBlank()) put("adb_public_key", adbPublicKey.trim())
            if (deviceLabel.isNotBlank()) put("device_label", deviceLabel.trim().take(80))
            put("wait_adb_sync_sec", waitAdbSyncSec.coerceIn(0, 15))
        }.toString()
        val raw = postJson(
            url = "$base/api/admin/wechat/remote-phone/bootstrap",
            bodyJson = body,
            bearerToken = accessToken,
        )
        return parseBootstrapResponse(raw)
    }

    internal fun parseBeginResponse(raw: String): SsoBeginResult {
        val root = json.parseToJsonElement(raw).jsonObject
        val state = root["state"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val pollToken = root["poll_token"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val loginUrl = root["login_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val expiresIn = root["expires_in"]?.jsonPrimitive?.intOrNull ?: 300
        require(state.isNotBlank() && pollToken.isNotBlank() && loginUrl.isNotBlank()) {
            "SSO start response missing required fields"
        }
        return SsoBeginResult(state, pollToken, loginUrl, expiresIn)
    }

    internal fun parsePollResponse(raw: String): SsoPollResult {
        val root = json.parseToJsonElement(raw).jsonObject
        if (root["pending"]?.jsonPrimitive?.booleanOrNull == true) {
            return SsoPollResult.Pending
        }
        return SsoPollResult.Authenticated(parseAuthTokensObject(root))
    }

    internal fun parseAuthTokens(raw: String): SsoAuthTokens {
        val root = json.parseToJsonElement(raw).jsonObject
        return parseAuthTokensObject(root)
    }

    private fun parseAuthTokensObject(root: JsonObject): SsoAuthTokens {
        val token = root["token"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val refresh = root["refresh_token"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val userObj = root["user"]?.jsonObject
        val username = userObj?.get("username")?.jsonPrimitive?.contentOrNull.orEmpty()
        val nickname = userObj?.get("nickname")?.jsonPrimitive?.contentOrNull.orEmpty()
        require(token.isNotBlank()) { "Auth response missing access token" }
        return SsoAuthTokens(
            accessToken = token,
            refreshToken = refresh,
            username = username,
            nickname = nickname.ifBlank { username },
        )
    }

    internal fun parseBootstrapResponse(raw: String): RemotePhoneBootstrapResult {
        val outer = json.parseToJsonElement(raw).jsonObject
        val data = outer["data"]?.jsonObject ?: outer
        val userObj = data["user"]?.jsonObject
        val username = userObj?.get("username")?.jsonPrimitive?.contentOrNull.orEmpty()
        val nickname = userObj?.get("nickname")?.jsonPrimitive?.contentOrNull.orEmpty()

        val profiles = data["profiles"]?.jsonArray.orEmpty().map { el ->
            val payload = json.decodeFromJsonElement<SshTunnelImportPayload>(el)
            val err = payload.toTunnelConfig().validateForConnect()
            require(err == null) { err ?: "Invalid profile from server" }
            require(payload.privateKey.isNotBlank()) { "Profile missing privateKey" }
            payload
        }

        val syncObj = data["adb_key_sync"]?.jsonObject
        val syncList = syncObj?.entries.orEmpty().map { (hostId, elem) ->
            val obj = elem.jsonObject
            val resObj = obj["result"]?.jsonObject
            AdbKeySyncEntry(
                hostId = hostId,
                status = obj["status"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                added = resObj?.get("added")?.jsonPrimitive?.booleanOrNull == true,
                alreadyPresent = resObj?.get("already_present")?.jsonPrimitive?.booleanOrNull == true,
                error = obj["error"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }

        return RemotePhoneBootstrapResult(
            username = username,
            nickname = nickname.ifBlank { username },
            profiles = profiles,
            adbKeySync = syncList,
        )
    }

    internal fun extractErrorMessage(statusCode: Int, responseBody: String): String {
        val parsed = runCatching {
            val obj = json.parseToJsonElement(responseBody).jsonObject
            obj["detail"]?.jsonPrimitive?.contentOrNull
                ?: obj["message"]?.jsonPrimitive?.contentOrNull
                ?: obj["error"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        return parsed?.takeIf { it.isNotBlank() } ?: "HTTP $statusCode"
    }

    private fun postJson(url: String, bodyJson: String, bearerToken: String = ""): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            if (bearerToken.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${bearerToken.trim()}")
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
                throw ClawKitHttpException(code, extractErrorMessage(code, text))
            }
            text
        } finally {
            conn.disconnect()
        }
    }
}
