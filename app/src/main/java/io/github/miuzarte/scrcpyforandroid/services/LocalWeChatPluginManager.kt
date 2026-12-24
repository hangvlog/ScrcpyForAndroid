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
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

data class LocalWeChatPluginUiState(
    val config: LocalWeChatPluginConfig = LocalWeChatPluginConfig(),
    val bundleDownloaded: Boolean = false,
    val bundleSizeBytes: Long = 0L,
    val downloadProgress: Float? = null,
    val downloadStatus: String = "",
    val busy: Boolean = false,
    val busyStep: String = "",
    val daemonRunning: Boolean = false,
    val daemonPid: String = "",
    val remoteVersion: String = "",
    val activeLocalPort: Int = 0,
    val logTail: String = "",
    val lastNotice: String? = null,
    val lastError: String? = null,
)

object LocalWeChatPluginManager {
    private const val TAG = "LocalWeChatPlugin"
    private const val PLUGIN_SUBDIR = "plugins/wechat-noroot"
    private const val BUNDLE_FILENAME = "wechat-bridge-noroot-v1-arm64.tar.gz"
    private const val REMOTE_DIR = LocalWeChatPluginStore.REMOTE_PLUGIN_DIR

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(LocalWeChatPluginUiState())
    val state: StateFlow<LocalWeChatPluginUiState> = _state.asStateFlow()

    @Volatile
    private var activeJob: Job? = null

    fun initialize(context: Context) {
        val cfg = LocalWeChatPluginStore.load()
        val bundle = bundleFile(context)
        val exists = bundle.isFile && bundle.length() > 1024 * 1024L
        _state.update {
            it.copy(
                config = cfg,
                bundleDownloaded = exists,
                bundleSizeBytes = if (exists) bundle.length() else 0L,
                activeLocalPort = cfg.lastConnectPort,
            )
        }
    }

    fun updateConfig(config: LocalWeChatPluginConfig, notice: String? = null) {
        LocalWeChatPluginStore.save(config)
        _state.update {
            it.copy(
                config = config,
                lastNotice = notice,
                lastError = null,
            )
        }
    }

    fun importConfigFromJson(raw: String): Result<LocalWeChatPluginConfig> = runCatching {
        val parsed = LocalWeChatPluginStore.parseConfigJson(raw, _state.value.config)
        updateConfig(parsed, notice = "已导入设备 ${parsed.device} 的云端凭据")
        parsed
    }.onFailure { err ->
        _state.update { it.copy(lastError = "导入失败：${err.message}", lastNotice = null) }
    }

    fun clearBanner() {
        _state.update { it.copy(lastError = null, lastNotice = null) }
    }

    fun downloadBundleOnly(context: Context) {
        val appCtx = context.applicationContext
        launchExclusive("正在下载插件包…") {
            ensureBundleDownloaded(appCtx)
            _state.update { it.copy(lastNotice = "插件包已下载并通过 SHA-256 校验") }
        }
    }

    suspend fun discoverLocalPairingEndpoint(): Pair<String, Int>? = withContext(Dispatchers.IO) {
        DirectAdbTransport.discoverPairingService(timeoutMs = 8_000, includeLanDevices = false)
    }

    suspend fun pairLocalDevice(host: String, port: Int, code: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val res = DirectAdbTransport.pair(host, port, code)
                if (!res.success) {
                    error("无线调试配对未通过，请确认 6 位配对码与端口正确")
                }
                UpdateTelemetryReporter.report(
                    level = "info",
                    type = "behavior",
                    message = "rc_local_pair_ok",
                    detail = mapOf("port" to port.toString()),
                    page = "/plugins/remote-control",
                )
                _state.update { it.copy(lastNotice = "本机无线调试配对成功，可直接一键启动插件", lastError = null) }
            }.onFailure { err ->
                UpdateTelemetryReporter.report(
                    level = "error",
                    type = "api_error",
                    message = "rc_local_pair_failed",
                    detail = mapOf(
                        "port" to port.toString(),
                        "error" to (err.message ?: err.javaClass.simpleName),
                    ),
                    page = "/plugins/remote-control",
                )
                _state.update { it.copy(lastError = "配对失败：${err.message}", lastNotice = null) }
            }
        }

    fun deployAndStart(context: Context, manualPort: Int? = null) {
        val appCtx = context.applicationContext
        launchExclusive("正在准备插件环境…") {
            val cfg = _state.value.config
            if (!cfg.isConfigured) {
                error("请先导入或填写云端设备凭据（device 与 32 位以上 secret）")
            }

            val localBundle = ensureBundleDownloaded(appCtx)
            _state.update { it.copy(busyStep = "正在连接本机无线调试…") }
            val (conn, port) = connectLocalAdb(manualPort ?: cfg.lastConnectPort.takeIf { it > 0 })
            try {
                _state.update { it.copy(activeLocalPort = port) }
                LocalWeChatPluginStore.saveLastConnectPort(port)

                val remoteVer = conn.shell("cat $REMOTE_DIR/VERSION 2>/dev/null || true").trim()
                val hasBin = conn.shell("test -x $REMOTE_DIR/wechat-bridge && test -x $REMOTE_DIR/ocr/rapidocr-cli && echo OK || true").trim()
                if (remoteVer != cfg.bundleVersion || hasBin != "OK") {
                    _state.update { it.copy(busyStep = "正在推送插件包到手机（约 26 MB）…") }
                    conn.shell("mkdir -p $REMOTE_DIR/state")
                    FileInputStream(localBundle).use { fis ->
                        conn.push(fis, "$REMOTE_DIR/bundle.tar.gz", 420)
                    }
                    _state.update { it.copy(busyStep = "正在解压插件与端侧 OCR 模型…") }
                    val unpackOut = conn.shell(
                        "tar -xzf $REMOTE_DIR/bundle.tar.gz -C $REMOTE_DIR && " +
                            "rm -f $REMOTE_DIR/bundle.tar.gz && " +
                            "chmod 755 $REMOTE_DIR/wechat-bridge $REMOTE_DIR/ocr/rapidocr-cli $REMOTE_DIR/ocr/libonnxruntime.so && " +
                            "echo UNPACK_OK",
                    )
                    if (!unpackOut.contains("UNPACK_OK")) {
                        error("插件解压失败：${unpackOut.take(180)}")
                    }
                }

                _state.update { it.copy(busyStep = "正在写入配置并拉起后台守护进程…") }
                val cfgBytes = LocalWeChatPluginStore.renderBridgeConfigJson(cfg).toByteArray(Charsets.UTF_8)
                conn.push(cfgBytes, "$REMOTE_DIR/config.json", 384)

                // Stop any existing plugin instance and launch detached from this ADB shell session.
                conn.shell(
                    "pkill -f '$REMOTE_DIR/wechat-bridge' 2>/dev/null || true; " +
                        "pkill -f '$REMOTE_DIR/ocr/rapidocr-cli' 2>/dev/null || true; " +
                        "sleep 0.3; " +
                        "nohup $REMOTE_DIR/wechat-bridge --no-root --config $REMOTE_DIR/config.json " +
                        ">$REMOTE_DIR/bridge.log 2>&1 </dev/null & " +
                        "sleep 0.3; echo LAUNCHED",
                )

                delay(1_200)
                val status = queryRemoteStatus(conn)
                _state.update {
                    it.copy(
                        daemonRunning = status.running,
                        daemonPid = status.pid,
                        remoteVersion = status.version,
                        logTail = status.logTail,
                        lastNotice = if (status.running) {
                            "本机微信托管插件已启动（PID ${status.pid}），现在可断开 Wi-Fi 使用流量运行"
                        } else {
                            null
                        },
                        lastError = if (!status.running) {
                            "守护进程未能保持运行，请检查下方运行日志"
                        } else {
                            null
                        },
                    )
                }
            } finally {
                runCatching { conn.close() }
            }
        }
    }

    fun refreshStatus(manualPort: Int? = null) {
        launchExclusive("正在查询本机插件状态…") {
            val cfg = _state.value.config
            val (conn, port) = connectLocalAdb(manualPort ?: cfg.lastConnectPort.takeIf { it > 0 })
            try {
                LocalWeChatPluginStore.saveLastConnectPort(port)
                val status = queryRemoteStatus(conn)
                _state.update {
                    it.copy(
                        activeLocalPort = port,
                        daemonRunning = status.running,
                        daemonPid = status.pid,
                        remoteVersion = status.version,
                        logTail = status.logTail,
                        lastNotice = if (status.running) {
                            "插件运行中（PID ${status.pid}）"
                        } else {
                            "插件当前未运行"
                        },
                    )
                }
            } finally {
                runCatching { conn.close() }
            }
        }
    }

    fun stopDaemon(manualPort: Int? = null) {
        launchExclusive("正在停止本机插件…") {
            val cfg = _state.value.config
            val (conn, port) = connectLocalAdb(manualPort ?: cfg.lastConnectPort.takeIf { it > 0 })
            try {
                LocalWeChatPluginStore.saveLastConnectPort(port)
                conn.shell(
                    "pkill -f '$REMOTE_DIR/wechat-bridge' 2>/dev/null || true; " +
                        "pkill -f '$REMOTE_DIR/ocr/rapidocr-cli' 2>/dev/null || true",
                )
                delay(400)
                val status = queryRemoteStatus(conn)
                _state.update {
                    it.copy(
                        activeLocalPort = port,
                        daemonRunning = status.running,
                        daemonPid = status.pid,
                        remoteVersion = status.version,
                        logTail = status.logTail,
                        lastNotice = if (!status.running) "已停止本机微信托管插件" else "停止指令已发送，请稍后刷新",
                    )
                }
            } finally {
                runCatching { conn.close() }
            }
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
                Log.w(TAG, "plugin operation failed", e)
                _state.update {
                    it.copy(lastError = e.message ?: e.javaClass.simpleName)
                }
            } finally {
                _state.update {
                    it.copy(busy = false, busyStep = "", downloadProgress = null)
                }
            }
        }
    }

    private suspend fun ensureBundleDownloaded(context: Context): File {
        val cfg = _state.value.config
        val target = bundleFile(context)
        val expectedSha = cfg.bundleSha256.trim().lowercase()

        if (target.isFile && target.length() > 1024 * 1024L) {
            if (expectedSha.isBlank() || LocalWeChatPluginDownloader.sha256Of(target).equals(expectedSha, ignoreCase = true)) {
                _state.update {
                    it.copy(bundleDownloaded = true, bundleSizeBytes = target.length())
                }
                return target
            }
            runCatching { target.delete() }
        }

        target.parentFile?.mkdirs()
        val part = File(target.parentFile, "$BUNDLE_FILENAME.part")
        _state.update {
            it.copy(
                busyStep = "正在下载无 Root 插件包…",
                downloadProgress = 0f,
                downloadStatus = "准备下载…",
            )
        }
        val actualSha = LocalWeChatPluginDownloader.downloadWithSha256(cfg.bundleUrl, part) { pct, text ->
            _state.update { it.copy(downloadProgress = pct, downloadStatus = text) }
        }
        if (expectedSha.isNotBlank() && !actualSha.equals(expectedSha, ignoreCase = true)) {
            runCatching { part.delete() }
            error("插件包 SHA-256 校验失败，请重试下载")
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
        _state.update {
            it.copy(
                bundleDownloaded = true,
                bundleSizeBytes = target.length(),
                downloadProgress = null,
                downloadStatus = "",
            )
        }
        return target
    }

    private fun connectLocalAdb(preferredPort: Int?): Pair<DirectAdbConnection, Int> {
        // 1. Try mDNS discovery restricted strictly to the current phone itself.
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
        }.distinct()

        if (candidates.isEmpty()) {
            error("未发现本机无线调试端口：请连上 Wi-Fi，在「开发者选项」开启「无线调试」并完成首次配对，或手动填写当前无线调试端口")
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
        error("无法连接本机无线调试（${lastErr?.message ?: "连接失败"}）：请确认已开启「无线调试」并完成本机 6 位码配对")
    }

    private data class RemoteStatus(
        val running: Boolean,
        val pid: String,
        val version: String,
        val logTail: String,
    )

    private fun queryRemoteStatus(conn: DirectAdbConnection): RemoteStatus {
        val pidOut = conn.shell("pidof wechat-bridge 2>/dev/null || pgrep -f '$REMOTE_DIR/wechat-bridge' 2>/dev/null || true")
            .trim()
            .split(Regex("\\s+"))
            .firstOrNull { it.all(Char::isDigit) && it.isNotEmpty() }
            .orEmpty()
        val version = conn.shell("cat $REMOTE_DIR/VERSION 2>/dev/null || true").trim()
        val logTail = conn.shell("tail -n 30 $REMOTE_DIR/bridge.log 2>/dev/null || true").trim()
        return RemoteStatus(
            running = pidOut.isNotEmpty(),
            pid = pidOut,
            version = version,
            logTail = logTail,
        )
    }

    private fun bundleFile(context: Context): File =
        File(File(context.filesDir, PLUGIN_SUBDIR), BUNDLE_FILENAME)
}
