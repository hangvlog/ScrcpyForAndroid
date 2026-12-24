package io.github.miuzarte.scrcpyforandroid.services

import android.content.Context
import android.util.Log
import io.github.miuzarte.scrcpyforandroid.nativecore.DirectAdbConnection
import io.github.miuzarte.scrcpyforandroid.nativecore.DirectAdbTransport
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
import java.io.File
import java.io.FileInputStream

data class LocalRemoteControlUiState(
    val config: LocalRemoteControlConfig = LocalRemoteControlConfig(),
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
    private const val SUBDIR = "plugins/clawkit-control"
    private const val BIN_NAME = "clawkit-control-daemon"
    private const val REMOTE_DIR = LocalRemoteControlStore.REMOTE_DIR
    private const val REMOTE_BIN = "$REMOTE_DIR/$BIN_NAME"
    private const val REMOTE_IPC = "$REMOTE_DIR/ipc.sock"
    private const val REMOTE_LOG = "$REMOTE_DIR/daemon.log"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(LocalRemoteControlUiState())
    val state: StateFlow<LocalRemoteControlUiState> = _state.asStateFlow()

    @Volatile
    private var activeJob: Job? = null

    fun initialize(context: Context) {
        val cfg = LocalRemoteControlStore.load()
        val bin = binaryFile(context)
        val exists = bin.isFile && bin.length() > 512 * 1024L
        _state.update {
            it.copy(
                config = cfg,
                binaryDownloaded = exists,
                binarySizeBytes = if (exists) bin.length() else 0L,
                activeLocalPort = cfg.lastConnectPort,
            )
        }
    }

    internal fun buildStopCommand(): String =
        "for p in \$(pidof $BIN_NAME 2>/dev/null); do kill \"\$p\" 2>/dev/null || true; done"

    internal fun buildLaunchCommand(serverUrl: String): String {
        val safeServer = serverUrl.replace("'", "")
        return "${buildStopCommand()}; sleep 0.3; " +
            "CLAWKIT_CONTROL_DATA_DIR=$REMOTE_DIR " +
            "CLAWKIT_CONTROL_IPC=$REMOTE_IPC " +
            "CLAWKIT_CONTROL_SERVER='$safeServer' " +
            "nohup $REMOTE_BIN --run-foreground >$REMOTE_LOG 2>&1 </dev/null & " +
            "sleep 0.3; echo LAUNCHED"
    }

    internal fun buildPidQueryCommand(): String =
        "pidof $BIN_NAME 2>/dev/null || true"

    fun deployAndStart(context: Context, manualPort: Int? = null) {
        val appCtx = context.applicationContext
        launchExclusive("正在准备 ClawKit 远控受控端…") {
            val cfg = _state.value.config
            val localBin = ensureBinaryDownloaded(appCtx, cfg)

            _state.update { it.copy(busyStep = "正在连接本机无线调试…") }
            val (conn, port) = connectLocalAdb(manualPort ?: cfg.lastConnectPort.takeIf { it > 0 })
            try {
                _state.update { it.copy(activeLocalPort = port) }
                LocalRemoteControlStore.saveLastConnectPort(port)
                LocalWeChatPluginStore.saveLastConnectPort(port)

                val remoteVer = conn.shell("cat $REMOTE_DIR/VERSION 2>/dev/null || true").trim()
                val hasBin = conn.shell("test -x $REMOTE_BIN && echo OK || true").trim()
                if (remoteVer != cfg.daemonVersion || hasBin != "OK") {
                    _state.update { it.copy(busyStep = "正在推送远控守护程序（约 3.1 MB）…") }
                    conn.shell("mkdir -p $REMOTE_DIR && ${buildStopCommand()}")
                    delay(200)
                    FileInputStream(localBin).use { fis ->
                        conn.push(fis, REMOTE_BIN, 493)
                    }
                    conn.shell("chmod 755 $REMOTE_BIN && printf '%s' '${cfg.daemonVersion}' > $REMOTE_DIR/VERSION")
                }

                _state.update { it.copy(busyStep = "正在拉起后台远控守护进程…") }
                conn.shell(buildLaunchCommand(cfg.serverUrl))

                _state.update { it.copy(busyStep = "正在等待连接中转服务器…") }
                var status = RemoteDaemonStatus()
                repeat(5) {
                    delay(800)
                    status = queryRemoteStatus(conn)
                    if (status.running && status.cli?.online == true) return@repeat
                }
                applyStatus(port, status, isStart = true)
            } finally {
                runCatching { conn.close() }
            }
        }
    }

    fun refreshStatus(manualPort: Int? = null) {
        launchExclusive("正在查询远控受控端状态…") {
            val cfg = _state.value.config
            val (conn, port) = connectLocalAdb(manualPort ?: cfg.lastConnectPort.takeIf { it > 0 })
            try {
                LocalRemoteControlStore.saveLastConnectPort(port)
                val status = queryRemoteStatus(conn)
                applyStatus(port, status, isStart = false)
            } finally {
                runCatching { conn.close() }
            }
        }
    }

    fun stopDaemon(manualPort: Int? = null) {
        launchExclusive("正在停止远控受控端…") {
            val cfg = _state.value.config
            val (conn, port) = connectLocalAdb(manualPort ?: cfg.lastConnectPort.takeIf { it > 0 })
            try {
                LocalRemoteControlStore.saveLastConnectPort(port)
                conn.shell(buildStopCommand())
                delay(400)
                val status = queryRemoteStatus(conn)
                _state.update {
                    it.copy(
                        activeLocalPort = port,
                        daemonRunning = status.running,
                        daemonOnline = false,
                        daemonPid = status.pid,
                        logTail = status.logTail,
                        lastNotice = if (!status.running) "已停止本机远控受控端" else "停止指令已发送，请稍后刷新",
                        lastError = null,
                    )
                }
            } finally {
                runCatching { conn.close() }
            }
        }
    }

    private fun applyStatus(port: Int, status: RemoteDaemonStatus, isStart: Boolean) {
        val cli = status.cli
        val online = status.running && cli?.online == true
        val notice = when {
            online && isStart ->
                "本机远控已连上服务器（PID ${status.pid} · ${cli?.privilegeMode.orEmpty().ifBlank { "shell" }}），现在可断开 Wi-Fi 切流量运行"
            online ->
                "在线中 · PID ${status.pid} · ${cli?.hostname.orEmpty().ifBlank { "Android" }}"
            status.running ->
                "守护进程运行中（PID ${status.pid}），正在重试连接服务器"
            else ->
                if (isStart) null else "远控受控端当前未运行"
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
                privilegeMode = cli?.privilegeMode.orEmpty(),
                logTail = status.logTail,
                lastNotice = notice,
                lastError = err,
            )
        }
    }

    private fun launchExclusive(initialStep: String, block: suspend () -> Unit) {
        activeJob?.cancel()
        activeJob = scope.launch {
            _state.update {
                it.copy(
                    busy = true,
                    busyStep = initialStep,
                    lastError = null,
                    lastNotice = null,
                )
            }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "remote control daemon operation failed", e)
                _state.update { it.copy(lastError = e.message ?: e.javaClass.simpleName) }
            } finally {
                _state.update { it.copy(busy = false, busyStep = "", downloadProgress = null) }
            }
        }
    }

    private suspend fun ensureBinaryDownloaded(context: Context, cfg: LocalRemoteControlConfig): File {
        val target = binaryFile(context)
        val expectedSha = cfg.daemonSha256.trim().lowercase()
        if (target.isFile && target.length() > 512 * 1024L) {
            if (expectedSha.isBlank() ||
                LocalWeChatPluginDownloader.sha256Of(target).equals(expectedSha, ignoreCase = true)
            ) {
                _state.update { it.copy(binaryDownloaded = true, binarySizeBytes = target.length()) }
                return target
            }
            runCatching { target.delete() }
        }

        target.parentFile?.mkdirs()
        val part = File(target.parentFile, "$BIN_NAME.part")
        _state.update {
            it.copy(
                busyStep = "正在下载远控守护程序…",
                downloadProgress = 0f,
                downloadStatus = "准备下载…",
            )
        }
        val actualSha = LocalWeChatPluginDownloader.downloadWithSha256(cfg.daemonUrl, part) { pct, text ->
            _state.update { it.copy(downloadProgress = pct, downloadStatus = text) }
        }
        if (expectedSha.isNotBlank() && !actualSha.equals(expectedSha, ignoreCase = true)) {
            runCatching { part.delete() }
            error("守护程序 SHA-256 校验失败，请重试")
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
        _state.update {
            it.copy(
                binaryDownloaded = true,
                binarySizeBytes = target.length(),
                downloadProgress = null,
                downloadStatus = "",
            )
        }
        return target
    }

    private fun connectLocalAdb(preferredPort: Int?): Pair<DirectAdbConnection, Int> {
        val discovered = DirectAdbTransport.discoverConnectService(
            timeoutMs = 5_000,
            includeLanDevices = false,
        )
        val candidates = buildList {
            if (discovered != null) {
                add(discovered)
                add("127.0.0.1" to discovered.second)
            }
            if (preferredPort != null && preferredPort in 1..65535) {
                add("127.0.0.1" to preferredPort)
            }
            val sharedPort = LocalWeChatPluginStore.load().lastConnectPort
            if (sharedPort in 1..65535) {
                add("127.0.0.1" to sharedPort)
            }
        }.distinct()

        if (candidates.isEmpty()) {
            error("未发现本机无线调试端口：请连任意 Wi-Fi，在「开发者选项」开启「无线调试」并完成下方本机配对，或手填当前无线调试端口")
        }

        var lastErr: Throwable? = null
        for ((host, port) in candidates) {
            try {
                val conn = DirectAdbTransport.connect(host, port, timeoutMs = 5_000)
                return conn to port
            } catch (e: Throwable) {
                lastErr = e
            }
        }
        error("无法连接本机无线调试（${lastErr?.message ?: "连接失败"}）：请确认已开启「无线调试」并完成 6 位码自配对")
    }

    private data class RemoteDaemonStatus(
        val running: Boolean = false,
        val pid: String = "",
        val cli: RemoteControlCliStatus? = null,
        val logTail: String = "",
    )

    private fun queryRemoteStatus(conn: DirectAdbConnection): RemoteDaemonStatus {
        val pidOut = conn.shell(buildPidQueryCommand())
            .trim()
            .split(Regex("\\s+"))
            .firstOrNull { it.all(Char::isDigit) && it.isNotEmpty() }
            .orEmpty()
        val cli = if (pidOut.isNotEmpty()) {
            val raw = conn.shell(
                "CLAWKIT_CONTROL_DATA_DIR=$REMOTE_DIR CLAWKIT_CONTROL_IPC=$REMOTE_IPC $REMOTE_BIN --cli status 2>/dev/null || true",
            )
            LocalRemoteControlStore.parseCliStatusJson(raw)
        } else {
            null
        }
        val logTail = conn.shell("tail -n 20 $REMOTE_LOG 2>/dev/null || true").trim()
        return RemoteDaemonStatus(
            running = pidOut.isNotEmpty(),
            pid = pidOut,
            cli = cli,
            logTail = logTail,
        )
    }

    private fun binaryFile(context: Context): File =
        File(File(context.filesDir, SUBDIR), BIN_NAME)
}
