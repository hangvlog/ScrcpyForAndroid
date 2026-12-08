package io.github.miuzarte.scrcpyforandroid.services

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import io.github.miuzarte.scrcpyforandroid.BuildConfig
import io.github.miuzarte.scrcpyforandroid.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

object AppUpdateInstaller {
    private const val TAG = "AppUpdateInstaller"
    private const val UPDATES_SUBDIR = "updates"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    sealed interface State {
        data object Idle : State
        data class Downloading(
            val version: String,
            val bytesRead: Long,
            val totalBytes: Long,
        ) : State {
            val progress: Float
                get() = if (totalBytes > 0L) (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
        }

        data class Verifying(val version: String) : State
        data class ReadyToInstall(
            val version: String,
            val apkFile: File,
            val expectedSha256: String,
            val needsPermission: Boolean,
        ) : State

        data class Error(val message: String) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var activeDownloadVersion: String? = null

    @Volatile
    private var awaitingPermissionResume: Boolean = false

    fun startDownloadAndInstall(context: Context, release: AppUpdateChecker.ReleaseInfo) {
        val appCtx = context.applicationContext
        val downloadUrl = release.downloadUrl.trim()
        if (!downloadUrl.startsWith("https://") && !downloadUrl.startsWith("http://")) {
            val msg = "无效的更新下载地址"
            _state.value = State.Error(msg)
            UpdateTelemetryReporter.report("error", "custom", "update_invalid_url", mapOf("version" to release.latestVersion))
            return
        }

        if (activeJob?.isActive == true && activeDownloadVersion == release.latestVersion) {
            return
        }

        val current = _state.value
        val expectedSha = release.sha256.trim().lowercase()
        if (current is State.ReadyToInstall && current.version == release.latestVersion && current.apkFile.isFile) {
            activeJob?.cancel()
            activeDownloadVersion = release.latestVersion
            activeJob = scope.launch {
                try {
                    _state.value = State.Verifying(release.latestVersion)
                    if (verifyCachedApk(current.apkFile, expectedSha)) {
                        withContext(Dispatchers.Main) {
                            triggerInstall(appCtx, current.apkFile, current.version, expectedSha)
                        }
                        return@launch
                    }
                    runCatching { current.apkFile.delete() }
                    downloadVerifyAndInstall(appCtx, release, downloadUrl, expectedSha)
                } catch (e: CancellationException) {
                    _state.value = State.Idle
                    throw e
                } catch (e: Exception) {
                    handleFailure(release.latestVersion, e)
                } finally {
                    activeDownloadVersion = null
                }
            }
            return
        }

        activeJob?.cancel()
        activeDownloadVersion = release.latestVersion
        activeJob = scope.launch {
            try {
                downloadVerifyAndInstall(appCtx, release, downloadUrl, expectedSha)
            } catch (e: CancellationException) {
                _state.value = State.Idle
                throw e
            } catch (e: Exception) {
                handleFailure(release.latestVersion, e)
            } finally {
                activeDownloadVersion = null
            }
        }
    }

    private suspend fun downloadVerifyAndInstall(
        appCtx: Context,
        release: AppUpdateChecker.ReleaseInfo,
        downloadUrl: String,
        expectedSha: String,
    ) {
        val updatesDir = File(appCtx.cacheDir, UPDATES_SUBDIR).apply { mkdirs() }
        updatesDir.listFiles()?.forEach { f ->
            if (f.name.endsWith(".apk") || f.name.endsWith(".part")) {
                runCatching { f.delete() }
            }
        }
        val safeName = release.filename
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "ClawKit-Remote-${release.latestVersion}.apk" }
        val finalFile = File(updatesDir, safeName)
        val partFile = File(updatesDir, "$safeName.part")

        _state.value = State.Downloading(release.latestVersion, 0L, release.fileSize)
        val actualSha256 = downloadFileWithSha256(
            url = downloadUrl,
            dest = partFile,
            expectedTotal = release.fileSize,
            version = release.latestVersion,
        )

        _state.value = State.Verifying(release.latestVersion)
        if (expectedSha.isNotEmpty() && !actualSha256.equals(expectedSha, ignoreCase = true)) {
            runCatching { partFile.delete() }
            UpdateTelemetryReporter.report(
                level = "error",
                type = "custom",
                message = "update_verify_failed: sha256 mismatch",
                detail = mapOf(
                    "version" to release.latestVersion,
                    "expected" to expectedSha.take(16),
                    "actual" to actualSha256.take(16),
                ),
            )
            error("APK 完整性校验失败（SHA-256 不匹配）")
        }

        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            partFile.copyTo(finalFile, overwrite = true)
            partFile.delete()
        }

        withContext(Dispatchers.Main) {
            triggerInstall(appCtx, finalFile, release.latestVersion, expectedSha)
        }
    }

    private fun handleFailure(version: String, e: Exception) {
        val msg = e.message ?: e.javaClass.simpleName
        Log.w(TAG, "Update download/install failed: $msg", e)
        _state.value = State.Error(msg)
        AppRuntime.snackbar(R.string.update_download_failed, msg)
        UpdateTelemetryReporter.report(
            level = "error",
            type = "custom",
            message = "update_download_failed: $msg",
            detail = mapOf("version" to version),
        )
    }

    fun triggerInstall(
        context: Context,
        apkFile: File,
        version: String,
        expectedSha256: String = "",
    ) {
        if (!apkFile.isFile) {
            _state.value = State.Error("安装包文件已丢失，请重新下载")
            return
        }
        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !appCtx.packageManager.canRequestPackageInstalls()) {
            awaitingPermissionResume = true
            _state.value = State.ReadyToInstall(version, apkFile, expectedSha256, needsPermission = true)
            AppRuntime.snackbar(R.string.update_grant_install_permission)
            UpdateTelemetryReporter.report(
                level = "info",
                type = "behavior",
                message = "update_install_permission_needed",
                detail = mapOf("version" to version),
            )
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${appCtx.packageName}"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { appCtx.startActivity(permIntent) }
            return
        }

        awaitingPermissionResume = false
        _state.value = State.ReadyToInstall(version, apkFile, expectedSha256, needsPermission = false)
        val uri = FileProvider.getUriForFile(
            appCtx,
            "${appCtx.packageName}.fileprovider",
            apkFile,
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { appCtx.startActivity(installIntent) }
            .onSuccess {
                UpdateTelemetryReporter.report(
                    level = "info",
                    type = "behavior",
                    message = "update_install_launched",
                    detail = mapOf("version" to version),
                )
            }
            .onFailure { err ->
                val msg = err.message ?: err.javaClass.simpleName
                _state.value = State.Error(msg)
                AppRuntime.snackbar(R.string.update_download_failed, msg)
                UpdateTelemetryReporter.report(
                    level = "error",
                    type = "custom",
                    message = "update_install_failed: $msg",
                    detail = mapOf("version" to version),
                )
            }
    }

    fun onAppResumed(context: Context) {
        val current = _state.value
        if (current !is State.ReadyToInstall) return
        if (AppUpdateChecker.compareVersions(BuildConfig.VERSION_NAME, current.version) >= 0) {
            dismiss()
            return
        }
        val appCtx = context.applicationContext
        if (current.needsPermission && awaitingPermissionResume) {
            val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || appCtx.packageManager.canRequestPackageInstalls()
            if (granted) {
                awaitingPermissionResume = false
                activeJob?.cancel()
                activeJob = scope.launch {
                    if (verifyCachedApk(current.apkFile, current.expectedSha256)) {
                        withContext(Dispatchers.Main) {
                            triggerInstall(appCtx, current.apkFile, current.version, current.expectedSha256)
                        }
                    } else {
                        _state.value = State.Error("安装包缓存已失效，请重新点击更新")
                    }
                }
            }
        }
    }

    fun resetIfInstalled(currentVersion: String) {
        val current = _state.value
        if (current is State.ReadyToInstall && AppUpdateChecker.compareVersions(currentVersion, current.version) >= 0) {
            dismiss()
        }
    }

    fun dismiss() {
        awaitingPermissionResume = false
        activeJob?.cancel()
        activeJob = null
        activeDownloadVersion = null
        _state.value = State.Idle
    }

    fun cancel() {
        dismiss()
    }

    internal fun verifyCachedApk(apkFile: File, expectedSha256: String): Boolean {
        if (!apkFile.isFile || apkFile.length() <= 0L) return false
        val expected = expectedSha256.trim().lowercase()
        if (expected.isEmpty()) return true
        return computeFileSha256(apkFile).equals(expected, ignoreCase = true)
    }

    internal fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(32 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private suspend fun downloadFileWithSha256(
        url: String,
        dest: File,
        expectedTotal: Long,
        version: String,
    ): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            useCaches = false
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) error("下载失败：HTTP $code")
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: expectedTotal
            val digest = MessageDigest.getInstance("SHA-256")
            var readTotal = 0L
            var lastEmit = 0L
            val buf = ByteArray(32 * 1024)
            conn.inputStream.use { input ->
                FileOutputStream(dest).use { output ->
                    while (true) {
                        if (!kotlinx.coroutines.currentCoroutineContext().isActive) {
                            throw CancellationException("Download cancelled")
                        }
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        readTotal += n
                        if (readTotal - lastEmit >= 131_072L || (total > 0L && readTotal >= total)) {
                            lastEmit = readTotal
                            _state.value = State.Downloading(version, readTotal, total)
                        }
                    }
                    output.flush()
                }
            }
            if (readTotal <= 0L) error("下载内容为空")
            return digest.digest().joinToString("") { "%02x".format(it) }
        } finally {
            conn.disconnect()
        }
    }
}
