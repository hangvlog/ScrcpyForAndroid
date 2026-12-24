package io.github.miuzarte.scrcpyforandroid.services

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.FileInputStream

data class LocalRemoteControlUiState(
    val config: LocalRemoteControlConfig = LocalRemoteControlConfig(),
    val builtinAvailable: Boolean = false,
    val shellModeActive: Boolean = false,
    val binaryDownloaded: Boolean = false,
    val binarySizeBytes: Long = 0L,
    val downloadProgress: Float? = null,
    val downloadStatus: String = "",
    val busy: Boolean = false,
    val busyStep: String = "",
    val daemonRunning: Boolean = false,
    val daemonOnline: Boolean = false,
    val daemonPid: String = "",
    val deviceId: String = "",
    val hostname: String = "",
    val privilegeMode: String = "",
    val activeLocalPort: Int = 0,
    val logTail: String = "",
    val lastNotice: String? = null,
    val lastError: String? = null,
)

object LocalRemoteControlManager {
    private const val TAG = "LocalRemoteControl"
    private const val TELEMETRY_PAGE = "/plugins/remote-control"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(LocalRemoteControlUiState())
    val state: StateFlow<LocalRemoteControlUiState> = _state.asStateFlow()

    @Volatile
    private var activeJob: Job? = null

    internal fun buildStopCommand(): String = LocalRemoteControlShellHelper.buildStopCommand()

    internal fun buildLaunchCommand(serverUrl: String): String =
        LocalRemoteControlShellHelper.buildLaunchCommand(serverUrl)

    internal fun buildPidQueryCommand(): String = LocalRemoteControlShellHelper.buildPidQueryCommand()

    fun initialize(context: Context) {
        val appCtx = context.applicationContext
        val cfg = LocalRemoteControlStore.load()
        val builtinBin = LocalRemoteControlHost.builtinBinary(appCtx)
        val builtinOk = builtinBin.isFile && builtinBin.canExecute()
        val downloadedBin = LocalRemoteControlShellHelper.binaryFile(appCtx)
        val downloadedOk = downloadedBin.isFile && downloadedBin.length() > 512 * 1024L
        _state.update {
            it.copy(
                config = cfg,
                builtinAvailable = builtinOk,
                binaryDownloaded = builtinOk || downloadedOk,
                binarySizeBytes = if (builtinOk) builtinBin.length() else if (downloadedOk) downloadedBin.length() else 0L,
                activeLocalPort = cfg.lastConnectPort,
            )
        }
        if (cfg.autoStart && builtinOk && !LocalRemoteControlHost.isRunning() && !_state.value.shellModeActive) {
            RemoteControlForegroundService.requestStart(appCtx)
        } else if (LocalRemoteControlHost.isRunning()) {
            scope.launch { applyBuiltinSnapshot(LocalRemoteControlHost.queryStatus(appCtx)) }
        }
    }

    fun ensureAutoStarted(context: Context) {
        val appCtx = context.applicationContext
        val cfg = LocalRemoteControlStore.load()
        val builtinBin = LocalRemoteControlHost.builtinBinary(appCtx)
        val builtinOk = builtinBin.isFile && builtinBin.canExecute()
        _state.update {
            it.copy(
                config = cfg,
                builtinAvailable = builtinOk,
                binaryDownloaded = builtinOk || it.binaryDownloaded,
                activeLocalPort = cfg.lastConnectPort,
            )
        }
        if (!cfg.autoStart || !builtinOk || _state.value.shellModeActive) return
        if (!LocalRemoteControlHost.isRunning()) {
            RemoteControlForegroundService.requestStart(appCtx)
        }
    }

    internal fun startBuiltinInService(context: Context) {
        val appCtx = context.applicationContext
        val cfg = LocalRemoteControlStore.load()
        _state.update { it.copy(config = cfg, shellModeActive = false, lastError = null) }
        LocalRemoteControlHost.start(appCtx, cfg.serverUrl) { snap -> applyBuiltinSnapshot(snap) }
    }

    internal fun stopBuiltinOnly(context: Context) {
        LocalRemoteControlHost.stop(context.applicationContext) { snap ->
            applyBuiltinSnapshot(snap, notice = "已停止本机远控中转")
        }
    }

    fun startOrRestartBuiltin(context: Context) {
        val appCtx = context.applicationContext
        LocalRemoteControlStore.saveAutoStart(true)
        _state.update {
            it.copy(
                config = it.config.copy(autoStart = true),
                shellModeActive = false,
                busy = true,
                busyStep = "正在启动内置远控中转…",
                lastError = null,
                lastNotice = null,
            )
        }
        scope.launch {
            LocalRemoteControlHost.stop(appCtx) { }
            delay(200)
            RemoteControlForegroundService.requestStart(appCtx)
            delay(1_200)
            applyBuiltinSnapshot(LocalRemoteControlHost.queryStatus(appCtx))
            _state.update { it.copy(busy = false, busyStep = "") }
        }
    }

    fun refreshStatus(context: Context, manualPort: Int? = null) {
        val appCtx = context.applicationContext
        if (!_state.value.shellModeActive) {
            scope.launch { applyBuiltinSnapshot(LocalRemoteControlHost.queryStatus(appCtx)) }
            return
        }
        launchExclusive("正在查询无线调试 shell 远控状态…") {
            val cfg = _state.value.config
            val (conn, port) = LocalRemoteControlShellHelper.connectLocalAdb(
                manualPort ?: cfg.lastConnectPort.takeIf { it > 0 },
                ::reportTelemetry,
            )
            try {
                LocalRemoteControlStore.saveLastConnectPort(port)
                val status = LocalRemoteControlShellHelper.queryRemoteStatus(conn)
                applyShellStatus(port, status, isStart = false)
                reportTelemetry("info", "rc_refresh_result", LocalRemoteControlShellHelper.statusDetail(port, status))
            } finally {
                runCatching { conn.close() }
            }
        }
    }

    fun stopDaemon(context: Context, manualPort: Int? = null) {
        val appCtx = context.applicationContext
        LocalRemoteControlStore.saveAutoStart(false)
        _state.update { it.copy(config = it.config.copy(autoStart = false)) }
        LocalRemoteControlHost.stop(appCtx) { snap -> applyBuiltinSnapshot(snap, notice = "已停止本机远控受控端") }
        RemoteControlForegroundService.requestStop(appCtx)
        if (!_state.value.shellModeActive) return
        launchExclusive("正在停止 shell 远控受控端…") {
            val cfg = _state.value.config
            val (conn, port) = LocalRemoteControlShellHelper.connectLocalAdb(
                manualPort ?: cfg.lastConnectPort.takeIf { it > 0 },
                ::reportTelemetry,
            )
            try {
                LocalRemoteControlStore.saveLastConnectPort(port)
                conn.shell(buildStopCommand())
                delay(400)
                val status = LocalRemoteControlShellHelper.queryRemoteStatus(conn)
                _state.update {
                    it.copy(
                        shellModeActive = false,
                        activeLocalPort = port,
                        daemonRunning = status.running,
                        daemonOnline = false,
                        daemonPid = status.pid,
                        logTail = status.logTail,
                        lastNotice = "已停止本机远控受控端",
                        lastError = null,
                    )
                }
            } finally {
                runCatching { conn.close() }
            }
        }
    }

    fun upgradeToShellMode(context: Context, manualPort: Int? = null) {
        val appCtx = context.applicationContext
        launchExclusive("正在切换到无线调试 shell 模式…") {
            val cfg = _state.value.config
            reportTelemetry("info", "rc_deploy_start", mapOf(
                "manualPort" to (manualPort?.toString() ?: ""),
                "lastPort" to cfg.lastConnectPort.toString(),
                "daemonVersion" to cfg.daemonVersion,
            ))
            val localBin = LocalRemoteControlHost.builtinBinary(appCtx)
                .takeIf { it.isFile && it.length() > 512 * 1024L }
                ?: LocalRemoteControlShellHelper.ensureBinaryDownloaded(appCtx, cfg) { pct, text ->
                    _state.update { it.copy(downloadProgress = pct, downloadStatus = text) }
                }

            _state.update { it.copy(busyStep = "正在连接本机无线调试…") }
            val (conn, port) = LocalRemoteControlShellHelper.connectLocalAdb(
                manualPort ?: cfg.lastConnectPort.takeIf { it > 0 },
                ::reportTelemetry,
            )
            try {
                LocalRemoteControlHost.stop(appCtx) { }
                RemoteControlForegroundService.requestStop(appCtx)
                _state.update { it.copy(activeLocalPort = port, shellModeActive = true) }
                LocalRemoteControlStore.saveLastConnectPort(port)
                LocalWeChatPluginStore.saveLastConnectPort(port)

                val remoteVer = conn.shell("cat ${LocalRemoteControlShellHelper.REMOTE_DIR}/VERSION 2>/dev/null || true").trim()
                val hasBin = conn.shell("test -x ${LocalRemoteControlShellHelper.REMOTE_BIN} && echo OK || true").trim()
                val pushed = remoteVer != cfg.daemonVersion || hasBin != "OK"
                if (pushed) {
                    _state.update { it.copy(busyStep = "正在推送远控守护程序…") }
                    conn.shell("mkdir -p ${LocalRemoteControlShellHelper.REMOTE_DIR} && ${buildStopCommand()}")
                    delay(200)
                    FileInputStream(localBin).use { fis ->
                        conn.push(fis, LocalRemoteControlShellHelper.REMOTE_BIN, 493)
                    }
                    conn.shell(
                        "chmod 755 ${LocalRemoteControlShellHelper.REMOTE_BIN} && " +
                            "printf '%s' '${cfg.daemonVersion}' > ${LocalRemoteControlShellHelper.REMOTE_DIR}/VERSION",
                    )
                }

                _state.update { it.copy(busyStep = "正在拉起 shell 后台守护进程…") }
                val launchOut = conn.shell(buildLaunchCommand(cfg.serverUrl)).trim()

                _state.update { it.copy(busyStep = "正在等待连接中转服务器…") }
                var status = ShellDaemonStatus()
                repeat(8) {
                    delay(800)
                    status = LocalRemoteControlShellHelper.queryRemoteStatus(conn)
                    if (status.running && status.cli?.online == true) return@repeat
                }
                applyShellStatus(port, status, isStart = true)
                val online = status.running && status.cli?.online == true
                reportTelemetry(
                    if (online) "info" else "warn",
                    "rc_deploy_result",
                    LocalRemoteControlShellHelper.statusDetail(port, status, pushed, launchOut),
                )
            } finally {
                runCatching { conn.close() }
            }
        }
    }

    private fun applyBuiltinSnapshot(snap: BuiltinDaemonSnapshot, notice: String? = null) {
        val cli = snap.cli
        val online = snap.running && cli?.online == true
        val resolvedNotice = notice ?: when {
            online -> "已自动连上云端中转（免配对 · 4G/5G 可用）"
            snap.running -> "内置远控运行中，正在连接服务器…"
            else -> null
        }
        val err = snap.lastError ?: if (snap.running && !online && !cli?.lastError.isNullOrBlank()) cli?.lastError else null
        _state.update {
            it.copy(
                builtinAvailable = snap.binaryAvailable,
                binaryDownloaded = snap.binaryAvailable || it.binaryDownloaded,
                shellModeActive = false,
                daemonRunning = snap.running,
                daemonOnline = online,
                daemonPid = snap.pid,
                deviceId = cli?.deviceId.orEmpty().ifBlank { it.deviceId },
                hostname = cli?.hostname.orEmpty().ifBlank { it.hostname },
                privilegeMode = cli?.privilegeMode.orEmpty().ifBlank { "app" },
                logTail = snap.logTail,
                lastNotice = resolvedNotice,
                lastError = err,
            )
        }
    }

    private fun applyShellStatus(port: Int, status: ShellDaemonStatus, isStart: Boolean) {
        val cli = status.cli
        val online = status.running && cli?.online == true
        val notice = when {
            online && isStart -> "shell 模式远控已上线（PID ${status.pid}），现在可切流量运行"
            online -> "shell 模式在线 · PID ${status.pid}"
            status.running -> "shell 守护进程运行中（PID ${status.pid}），正在重试建连"
            else -> if (isStart) null else "远控受控端当前未运行"
        }
        val err = when {
            !status.running && isStart -> "守护进程未能保持运行，请查看下方日志"
            status.running && !online && !cli?.lastError.isNullOrBlank() -> cli?.lastError
            else -> null
        }
        _state.update {
            it.copy(
                activeLocalPort = port,
                daemonRunning = status.running,
                daemonOnline = online,
                daemonPid = status.pid,
                deviceId = cli?.deviceId.orEmpty(),
                hostname = cli?.hostname.orEmpty(),
                privilegeMode = cli?.privilegeMode.orEmpty().ifBlank { "shell" },
                logTail = status.logTail,
                lastNotice = notice,
                lastError = err,
            )
        }
    }

    private fun launchExclusive(initialStep: String, block: suspend () -> Unit) {
        activeJob?.cancel()
        activeJob = scope.launch {
            _state.update { it.copy(busy = true, busyStep = initialStep, lastError = null, lastNotice = null) }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "remote control daemon operation failed", e)
                reportTelemetry("error", "rc_operation_failed", mapOf(
                    "step" to _state.value.busyStep,
                    "errorClass" to e.javaClass.simpleName,
                    "error" to (e.message ?: e.javaClass.simpleName),
                ))
                _state.update { it.copy(lastError = e.message ?: e.javaClass.simpleName) }
            } finally {
                _state.update { it.copy(busy = false, busyStep = "", downloadProgress = null) }
            }
        }
    }

    private fun reportTelemetry(level: String, event: String, detail: Map<String, String> = emptyMap()) {
        UpdateTelemetryReporter.report(
            level = level,
            type = if (level == "error") "api_error" else "behavior",
            message = event,
            detail = detail,
            page = TELEMETRY_PAGE,
        )
    }
}
