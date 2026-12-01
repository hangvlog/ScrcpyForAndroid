package io.github.miuzarte.scrcpyforandroid.services

import android.util.Log
import io.github.miuzarte.scrcpyforandroid.BuildConfig
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.nativecore.ClawKitSsoStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object AppUpdateChecker {
    private const val TAG = "AppUpdateChecker"
    const val PRODUCT_NAME = "clawkit-remote"
    const val RELEASES_URL = "https://clawkit.chat"
    const val REPO_URL = "https://github.com/hangvlog/ScrcpyForAndroid"
    const val CHECK_INTERVAL_MS = 30 * 60 * 1000L

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    data class ReleaseInfo(
        val currentVersion: String,
        val latestVersion: String,
        val hasUpdate: Boolean,
        val htmlUrl: String,
        val downloadUrl: String = "",
        val filename: String = "",
        val sha256: String = "",
        val fileSize: Long = 0L,
        val notes: List<String> = emptyList(),
        val mandatory: Boolean = false,
    )

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object Error : State
        data class Ready(val release: ReleaseInfo) : State
    }

    private val checkMutex = Mutex()
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    suspend fun ensureChecked(currentVersion: String = BuildConfig.VERSION_NAME) {
        checkInternal(currentVersion, force = false)
    }

    suspend fun checkNow(currentVersion: String = BuildConfig.VERSION_NAME): State {
        checkInternal(currentVersion, force = true)
        return _state.value
    }

    private suspend fun checkInternal(currentVersion: String, force: Boolean) {
        checkMutex.withLock {
            if (!force && (_state.value is State.Ready || _state.value is State.Checking)) return
            _state.value = State.Checking
            runCatching { fetchLatestRelease(currentVersion) }
                .onSuccess { _state.value = State.Ready(it) }
                .onFailure { error ->
                    EventLogger.logEvent(
                        R.string.main_update_check_failed,
                        error.message ?: error.javaClass.simpleName,
                        level = Log.WARN,
                        error = error,
                    )
                    _state.value = State.Error
                }
        }
    }

    private suspend fun fetchLatestRelease(currentVersion: String): ReleaseInfo =
        withContext(Dispatchers.IO) {
            val base = runCatching { ClawKitSsoStore.load().serverBase }
                .getOrDefault(ClawKitSsoStore.DEFAULT_SERVER_BASE)
                .trimEnd('/')
            val encodedVer = URLEncoder.encode(currentVersion.trim(), "UTF-8")
            val endpoint =
                "$base/api/releases/$PRODUCT_NAME/update?current_version=$encodedVer&platform=android&arch=arm64&channel=stable"
            val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 12_000
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "ClawKitRemote/$currentVersion")
            }
            try {
                val responseCode = connection.responseCode
                if (responseCode !in 200..299) {
                    error("HTTP $responseCode from ClawKit update API")
                }
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                parseClawKitManifest(body, currentVersion, base)
            } finally {
                connection.disconnect()
            }
        }

    internal fun parseClawKitManifest(
        body: String,
        currentVersion: String,
        serverBase: String = ClawKitSsoStore.DEFAULT_SERVER_BASE,
    ): ReleaseInfo {
        val root = json.parseToJsonElement(body).jsonObject
        val data = root["data"]?.let { runCatching { it.jsonObject }.getOrNull() } ?: root
        val latestObj = data["latest"]?.let { runCatching { it.jsonObject }.getOrNull() }
        val artifactObj = data["artifact"]?.let { runCatching { it.jsonObject }.getOrNull() }

        val latestVersion = latestObj?.get("version")?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            .ifBlank { currentVersion }
        val serverHasUpdate = data["has_update"]?.jsonPrimitive?.booleanOrNull == true
        val hasUpdate = serverHasUpdate || compareVersions(currentVersion, latestVersion) < 0

        val notes = latestObj?.get("notes")?.let { runCatching { it.jsonArray }.getOrNull() }
            .orEmpty()
            .mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull()?.trim() }
            .filter { it.isNotEmpty() }

        val rawUrl = artifactObj?.get("url")?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val resolvedUrl = when {
            rawUrl.startsWith("https://") || rawUrl.startsWith("http://") -> rawUrl
            rawUrl.startsWith("/") -> "${serverBase.trimEnd('/')}$rawUrl"
            else -> rawUrl
        }
        val filename = artifactObj?.get("filename")?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            .ifBlank { "ClawKit-Remote-$latestVersion.apk" }
        val sha256 = artifactObj?.get("sha256")?.jsonPrimitive?.contentOrNull.orEmpty().trim().lowercase()
        val fileSize = artifactObj?.get("size")?.jsonPrimitive?.longOrNull ?: 0L
        val mandatory = data["mandatory"]?.jsonPrimitive?.booleanOrNull == true

        return ReleaseInfo(
            currentVersion = currentVersion,
            latestVersion = latestVersion.removePrefix("v").removePrefix("V"),
            hasUpdate = hasUpdate && resolvedUrl.isNotBlank(),
            htmlUrl = resolvedUrl.ifBlank { serverBase },
            downloadUrl = resolvedUrl,
            filename = filename,
            sha256 = sha256,
            fileSize = fileSize,
            notes = notes,
            mandatory = mandatory,
        )
    }

    internal fun compareVersions(current: String, latest: String): Int {
        val cur = parseNumericParts(current)
        val lte = parseNumericParts(latest)
        val maxSize = maxOf(cur.size, lte.size)
        for (i in 0 until maxSize) {
            val cp = cur.getOrElse(i) { 0 }
            val lp = lte.getOrElse(i) { 0 }
            if (cp != lp) return cp.compareTo(lp)
        }
        return 0
    }

    private fun parseNumericParts(value: String): List<Int> {
        val m = Regex("^v?(\\d+(?:\\.\\d+)*)", RegexOption.IGNORE_CASE).find(value.trim())
            ?: return listOf(0)
        return m.groupValues[1].split(".").mapNotNull { it.toIntOrNull() }.ifEmpty { listOf(0) }
    }
}
