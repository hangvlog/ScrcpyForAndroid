package io.github.miuzarte.scrcpyforandroid.services

import android.os.Build
import android.util.Log
import io.github.miuzarte.scrcpyforandroid.BuildConfig
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.nativecore.ClawKitSsoStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checkMutex = Mutex()
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var lastCheckedAtMs: Long = 0L

    internal fun shouldRunCheck(
        state: State,
        force: Boolean,
        lastCheckedAtMs: Long,
        nowMs: Long,
        intervalMs: Long = CHECK_INTERVAL_MS,
    ): Boolean {
        if (state is State.Checking) return false
        if (force) return true
        return when (state) {
            State.Idle, State.Error -> true
            is State.Ready -> lastCheckedAtMs <= 0L || (nowMs - lastCheckedAtMs) >= intervalMs
            State.Checking -> false
        }
    }

    internal fun detectDeviceArch(supportedAbis: Array<String>? = runCatching { Build.SUPPORTED_ABIS }.getOrNull()): String {
        val abis = supportedAbis.orEmpty()
        for (abi in abis) {
            when (abi.lowercase()) {
                "arm64-v8a" -> return "arm64"
                "armeabi-v7a", "armeabi" -> return "arm32"
                "x86_64" -> return "x64"
                "x86" -> return "x86"
            }
        }
        return "arm64"
    }

    fun onAppForeground(currentVersion: String = BuildConfig.VERSION_NAME) {
        val nowMs = System.currentTimeMillis()
        if (!shouldRunCheck(_state.value, force = false, lastCheckedAtMs = lastCheckedAtMs, nowMs = nowMs)) {
            return
        }
        scope.launch {
            checkInternal(currentVersion, force = false)
        }
    }

    suspend fun ensureChecked(currentVersion: String = BuildConfig.VERSION_NAME) {
        checkInternal(currentVersion, force = false)
    }

    suspend fun checkNow(currentVersion: String = BuildConfig.VERSION_NAME): State {
        checkInternal(currentVersion, force = true)
        return _state.value
    }

    private suspend fun checkInternal(currentVersion: String, force: Boolean) {
        checkMutex.withLock {
            val nowMs = System.currentTimeMillis()
            if (!shouldRunCheck(_state.value, force = force, lastCheckedAtMs = lastCheckedAtMs, nowMs = nowMs)) {
                return
            }
            _state.value = State.Checking
            runCatching { fetchLatestRelease(currentVersion) }
                .onSuccess {
                    lastCheckedAtMs = System.currentTimeMillis()
                    _state.value = State.Ready(it)
                    if (!it.hasUpdate) {
                        AppUpdateInstaller.resetIfInstalled(currentVersion)
                    }
                }
                .onFailure { error ->
                    val detailMsg = error.message ?: error.javaClass.simpleName
                    EventLogger.logEvent(
                        R.string.main_update_check_failed,
                        detailMsg,
                        level = Log.WARN,
                        error = error,
                    )
                    UpdateTelemetryReporter.report(
                        level = "warn",
                        type = "api_error",
                        message = "update_check_failed: $detailMsg",
                        detail = mapOf(
                            "currentVersion" to currentVersion,
                            "arch" to detectDeviceArch(),
                            "force" to force.toString(),
                        ),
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
            val arch = URLEncoder.encode(detectDeviceArch(), "UTF-8")
            val endpoint =
                "$base/api/releases/$PRODUCT_NAME/update?current_version=$encodedVer&platform=android&arch=$arch&channel=stable"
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
