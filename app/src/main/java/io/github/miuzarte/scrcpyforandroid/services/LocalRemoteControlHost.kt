package io.github.miuzarte.scrcpyforandroid.services

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import io.github.miuzarte.scrcpyforandroid.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.TimeUnit

internal data class BuiltinDaemonSnapshot(
    val binaryAvailable: Boolean = false,
    val binaryPath: String = "",
    val running: Boolean = false,
    val pid: String = "",
    val cli: RemoteControlCliStatus? = null,
    val logTail: String = "",
    val lastError: String? = null,
)

internal object LocalRemoteControlHost {
    private const val TAG = "LocalRemoteControlHost"
    private const val BUILTIN_LIB_NAME = "libclawkit_control_daemon.so"
    private const val DATA_SUBDIR = "clawkit-control"
    private const val APKS_SUBDIR = "apks"
    private const val INSTALL_REQUEST_FILE = "install_request.txt"
    private const val INSTALL_RESULT_FILE = "install_last_result.json"
    private const val INSTALL_CHANNEL_ID = "clawkit_remote_install"
    private const val INSTALL_NOTIF_ID = 49102

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleLock = Any()

    @Volatile
    private var supervisorJob: Job? = null

    @Volatile
    private var installWatcherJob: Job? = null

    @Volatile
    private var daemonProcess: Process? = null

    @Volatile
    private var intentionallyStopped: Boolean = false

    fun dataDir(context: Context): File = File(context.applicationContext.filesDir, DATA_SUBDIR)

    fun apksDir(context: Context): File = File(dataDir(context), APKS_SUBDIR)

    fun builtinBinary(context: Context): File =
        File(context.applicationContext.applicationInfo.nativeLibraryDir, BUILTIN_LIB_NAME)

    fun isRunning(): Boolean = daemonProcess?.isAlive == true

    fun start(
        context: Context,
        serverUrl: String,
        onSnapshot: (BuiltinDaemonSnapshot) -> Unit,
    ) {
        val appCtx = context.applicationContext
        intentionallyStopped = false
        val bin = builtinBinary(appCtx)
        if (!bin.isFile || !bin.canExecute()) {
            val err = "内置远控程序缺失或不可执行：${bin.absolutePath}"
            Log.w(TAG, err)
            UpdateTelemetryReporter.report(
                level = "error",
                type = "api_error",
                message = "rc_builtin_missing",
                detail = mapOf("path" to bin.absolutePath, "exists" to bin.exists().toString()),
                page = "/plugins/remote-control",
            )
            onSnapshot(BuiltinDaemonSnapshot(binaryAvailable = false, binaryPath = bin.absolutePath, lastError = err))
            return
        }

        synchronized(lifecycleLock) {
            if (supervisorJob?.isActive == true) {
                scope.launch { onSnapshot(queryStatus(appCtx)) }
                return
            }
            supervisorJob = scope.launch {
            val dir = dataDir(appCtx).apply { mkdirs() }
            apksDir(appCtx).mkdirs()
            val ipcFile = File(dir, "ipc.sock")
            val logFile = File(dir, "daemon.log")
            var backoffMs = 1_500L
            var reportedOnline = false

            while (isActive && !intentionallyStopped) {
                runCatching { if (ipcFile.exists()) ipcFile.delete() }
                val proc = try {
                    launchProcess(bin, dir, ipcFile, logFile, serverUrl)
                } catch (e: Exception) {
                    val msg = e.message ?: e.javaClass.simpleName
                    Log.w(TAG, "failed to launch builtin daemon", e)
                    UpdateTelemetryReporter.report(
                        level = "error",
                        type = "api_error",
                        message = "rc_builtin_spawn_failed",
                        detail = mapOf("error" to msg, "path" to bin.absolutePath),
                        page = "/plugins/remote-control",
                    )
                    onSnapshot(
                        BuiltinDaemonSnapshot(
                            binaryAvailable = true,
                            binaryPath = bin.absolutePath,
                            running = false,
                            logTail = readLogTail(logFile),
                            lastError = "启动内置远控失败：$msg",
                        ),
                    )
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
                    continue
                }

                daemonProcess = proc
                UpdateTelemetryReporter.report(
                    level = "info",
                    type = "behavior",
                    message = "rc_builtin_started",
                    detail = mapOf("server" to serverUrl, "dataDir" to dir.absolutePath),
                    page = "/plugins/remote-control",
                )

                var ticks = 0
                while (isActive && !intentionallyStopped && proc.isAlive) {
                    delay(if (ticks < 6) 1_000L else 5_000L)
                    ticks++
                    val snap = queryStatus(appCtx)
                    onSnapshot(snap)
                    if (snap.cli?.online == true && !reportedOnline) {
                        reportedOnline = true
                        backoffMs = 1_500L
                        UpdateTelemetryReporter.report(
                            level = "info",
                            type = "behavior",
                            message = "rc_builtin_online",
                            detail = mapOf(
                                "deviceId" to snap.cli.deviceId,
                                "hostname" to snap.cli.hostname,
                                "privilegeMode" to snap.cli.privilegeMode,
                            ),
                            page = "/plugins/remote-control",
                        )
                    } else if (ticks == 6 && snap.cli?.online != true) {
                        UpdateTelemetryReporter.report(
                            level = "warn",
                            type = "behavior",
                            message = "rc_builtin_not_online_yet",
                            detail = mapOf(
                                "cliError" to snap.cli?.lastError.orEmpty(),
                                "logTail" to snap.logTail.takeLast(480),
                            ),
                            page = "/plugins/remote-control",
                        )
                    }
                }

                val exitCode = runCatching { proc.exitValue() }.getOrNull()
                if (daemonProcess === proc) daemonProcess = null
                if (!intentionallyStopped) {
                    val tail = readLogTail(logFile)
                    UpdateTelemetryReporter.report(
                        level = "warn",
                        type = "api_error",
                        message = "rc_builtin_exited",
                        detail = mapOf("exitCode" to (exitCode?.toString() ?: "unknown"), "logTail" to tail.takeLast(480)),
                        page = "/plugins/remote-control",
                    )
                    onSnapshot(
                        BuiltinDaemonSnapshot(
                            binaryAvailable = true,
                            binaryPath = bin.absolutePath,
                            running = false,
                            logTail = tail,
                            lastError = "守护进程意外退出（exit=$exitCode），正在自动重启…",
                        ),
                    )
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
                }
            }
            }
        }

        startInstallWatcher(appCtx)
    }

    fun stop(context: Context, onSnapshot: (BuiltinDaemonSnapshot) -> Unit) {
        synchronized(lifecycleLock) {
            intentionallyStopped = true
            supervisorJob?.cancel()
            supervisorJob = null
            installWatcherJob?.cancel()
            installWatcherJob = null
            daemonProcess?.let { p ->
                runCatching { p.destroy() }
                runCatching {
                    if (!p.waitFor(1_500, TimeUnit.MILLISECONDS)) p.destroyForcibly()
                }
            }
            daemonProcess = null
        }
        val appCtx = context.applicationContext
        val bin = builtinBinary(appCtx)
        onSnapshot(
            BuiltinDaemonSnapshot(
                binaryAvailable = bin.isFile && bin.canExecute(),
                binaryPath = bin.absolutePath,
                running = false,
                logTail = readLogTail(File(dataDir(appCtx), "daemon.log")),
            ),
        )
    }

    fun queryStatus(context: Context): BuiltinDaemonSnapshot {
        val appCtx = context.applicationContext
        val bin = builtinBinary(appCtx)
        val dir = dataDir(appCtx)
        val ipc = File(dir, "ipc.sock")
        val logFile = File(dir, "daemon.log")
        val alive = daemonProcess?.isAlive == true
        val cli = if (alive && bin.isFile && bin.canExecute()) {
            runCliStatus(bin, dir, ipc)
        } else {
            null
        }
        return BuiltinDaemonSnapshot(
            binaryAvailable = bin.isFile && bin.canExecute(),
            binaryPath = bin.absolutePath,
            running = alive,
            pid = if (alive) extractPid(daemonProcess) else "",
            cli = cli,
            logTail = readLogTail(logFile),
        )
    }

    private fun launchProcess(
        bin: File,
        dir: File,
        ipcFile: File,
        logFile: File,
        serverUrl: String,
    ): Process {
        val pb = ProcessBuilder(bin.absolutePath, "--run-foreground")
            .directory(dir)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.to(logFile))
        pb.environment().apply {
            put("CLAWKIT_CONTROL_DATA_DIR", dir.absolutePath)
            put("CLAWKIT_CONTROL_IPC", ipcFile.absolutePath)
            put("CLAWKIT_CONTROL_SERVER", serverUrl)
            put("HOME", dir.absolutePath)
        }
        return pb.start()
    }

    private fun runCliStatus(bin: File, dir: File, ipcFile: File): RemoteControlCliStatus? =
        runCatching {
            val pb = ProcessBuilder(bin.absolutePath, "--cli", "status")
                .directory(dir)
                .redirectErrorStream(true)
            pb.environment().apply {
                put("CLAWKIT_CONTROL_DATA_DIR", dir.absolutePath)
                put("CLAWKIT_CONTROL_IPC", ipcFile.absolutePath)
            }
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().readText()
            proc.waitFor(3, TimeUnit.SECONDS)
            if (proc.isAlive) proc.destroyForcibly()
            LocalRemoteControlStore.parseCliStatusJson(out)
        }.getOrNull()

    private fun startInstallWatcher(appCtx: Context) {
        if (installWatcherJob?.isActive == true) return
        installWatcherJob = scope.launch {
            val dir = dataDir(appCtx)
            val trigger = File(dir, INSTALL_REQUEST_FILE)
            while (isActive && !intentionallyStopped) {
                if (trigger.isFile) {
                    val requested = runCatching { trigger.readText().trim() }.getOrDefault("")
                    runCatching { trigger.delete() }
                    if (requested.isNotEmpty()) {
                        handleInstallRequest(appCtx, requested)
                    }
                }
                delay(1_500L)
            }
        }
    }

    private fun handleInstallRequest(appCtx: Context, requested: String) {
        val apks = apksDir(appCtx).apply { mkdirs() }
        val resultFile = File(dataDir(appCtx), INSTALL_RESULT_FILE)
        val src = if (requested.startsWith("/")) File(requested) else File(apks, requested)
        if (!src.isFile || !src.name.endsWith(".apk", ignoreCase = true)) {
            writeInstallResult(resultFile, "error", "APK 文件不存在或扩展名无效：${src.absolutePath}")
            return
        }
        val staged = if (src.parentFile?.canonicalPath == apks.canonicalPath) {
            src
        } else {
            File(apks, src.name).also { dst -> src.copyTo(dst, overwrite = true) }
        }
        val canInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            appCtx.packageManager.canRequestPackageInstalls()
        if (!canInstall) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${appCtx.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { appCtx.startActivity(permIntent) }
            postInstallNotification(appCtx, "请允许 ClawKit Remote 安装应用", permIntent)
            writeInstallResult(resultFile, "needs_permission", staged.absolutePath)
            return
        }

        val uri = FileProvider.getUriForFile(appCtx, "${appCtx.packageName}.fileprovider", staged)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val started = runCatching { appCtx.startActivity(installIntent) }.isSuccess
        postInstallNotification(appCtx, "点击安装 ${staged.name}", installIntent)
        writeInstallResult(resultFile, if (started) "launched" else "notified", staged.absolutePath)
        UpdateTelemetryReporter.report(
            level = "info",
            type = "behavior",
            message = "rc_remote_apk_install",
            detail = mapOf("file" to staged.name, "started" to started.toString()),
            page = "/plugins/remote-control",
        )
    }

    private fun postInstallNotification(appCtx: Context, text: String, intent: Intent) {
        runCatching {
            val nm = appCtx.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        INSTALL_CHANNEL_ID,
                        "远程软件安装",
                        NotificationManager.IMPORTANCE_HIGH,
                    ),
                )
            }
            val pi = PendingIntent.getActivity(
                appCtx,
                INSTALL_NOTIF_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notif = NotificationCompat.Builder(appCtx, INSTALL_CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("ClawKit 远程安装")
                .setContentText(text)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            nm.notify(INSTALL_NOTIF_ID, notif)
        }
    }

    private fun writeInstallResult(file: File, status: String, detail: String) {
        runCatching {
            val safe = detail.replace("\\", "\\\\").replace("\"", "\\\"")
            file.writeText("""{"status":"$status","detail":"$safe","ts":${System.currentTimeMillis()}}""")
        }
    }

    private fun extractPid(proc: Process?): String {
        if (proc == null) return ""
        val match = Regex("pid=(\\d+)").find(proc.toString())
        return match?.groupValues?.getOrNull(1) ?: "builtin"
    }

    private fun readLogTail(logFile: File): String = runCatching {
        if (!logFile.isFile) return ""
        logFile.readLines().takeLast(20).joinToString("\n")
    }.getOrDefault("")
}
