package io.github.miuzarte.scrcpyforandroid.services

import android.content.Context
import io.github.miuzarte.scrcpyforandroid.nativecore.DirectAdbConnection
import io.github.miuzarte.scrcpyforandroid.nativecore.DirectAdbTransport
import java.io.File

internal data class ShellDaemonStatus(
    val running: Boolean = false,
    val pid: String = "",
    val cli: RemoteControlCliStatus? = null,
    val logTail: String = "",
)

internal object LocalRemoteControlShellHelper {
    const val BIN_NAME = "clawkit-control-daemon"
    const val REMOTE_DIR = LocalRemoteControlStore.REMOTE_DIR
    const val REMOTE_BIN = "$REMOTE_DIR/$BIN_NAME"
    const val REMOTE_IPC = "$REMOTE_DIR/ipc.sock"
    const val REMOTE_LOG = "$REMOTE_DIR/daemon.log"
    private const val SUBDIR = "plugins/clawkit-control"

    fun buildStopCommand(): String =
        "for p in \$(pidof $BIN_NAME 2>/dev/null) \$(pidof ${BIN_NAME.take(15)} 2>/dev/null); do kill \"\$p\" 2>/dev/null || true; done"

    fun buildLaunchCommand(serverUrl: String): String {
        val safeServer = serverUrl.replace("'", "")
        val envPrefix = "CLAWKIT_CONTROL_DATA_DIR=$REMOTE_DIR " +
            "CLAWKIT_CONTROL_IPC=$REMOTE_IPC " +
            "CLAWKIT_CONTROL_SERVER='$safeServer'"
        return "${buildStopCommand()}; sleep 0.3; " +
            "if command -v setsid >/dev/null 2>&1; then " +
            "$envPrefix setsid $REMOTE_BIN --run-foreground >$REMOTE_LOG 2>&1 </dev/null & " +
            "else $envPrefix nohup $REMOTE_BIN --run-foreground >$REMOTE_LOG 2>&1 </dev/null & fi; " +
            "sleep 0.3; echo LAUNCHED"
    }

    fun buildPidQueryCommand(): String =
        "pidof $BIN_NAME 2>/dev/null || pidof ${BIN_NAME.take(15)} 2>/dev/null || true"

    fun binaryFile(context: Context): File = File(File(context.filesDir, SUBDIR), BIN_NAME)

    suspend fun ensureBinaryDownloaded(
        context: Context,
        cfg: LocalRemoteControlConfig,
        onProgress: (Float?, String) -> Unit,
    ): File {
        val target = binaryFile(context)
        val expectedSha = cfg.daemonSha256.trim().lowercase()
        if (target.isFile && target.length() > 512 * 1024L &&
            (expectedSha.isBlank() || LocalWeChatPluginDownloader.sha256Of(target).equals(expectedSha, ignoreCase = true))
        ) {
            return target
        }
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, "$BIN_NAME.part")
        val actualSha = LocalWeChatPluginDownloader.downloadWithSha256(cfg.daemonUrl, part, onProgress)
        if (expectedSha.isNotBlank() && !actualSha.equals(expectedSha, ignoreCase = true)) {
            runCatching { part.delete() }
            error("守护程序 SHA-256 校验失败，请重试")
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
        return target
    }

    fun connectLocalAdb(
        preferredPort: Int?,
        report: (String, String, Map<String, String>) -> Unit,
    ): Pair<DirectAdbConnection, Int> {
        val discovered = DirectAdbTransport.discoverConnectService(timeoutMs = 5_000, includeLanDevices = false)
        val candidates = buildList {
            if (discovered != null) {
                add(discovered)
                add("127.0.0.1" to discovered.second)
            }
            if (preferredPort != null && preferredPort in 1..65535) add("127.0.0.1" to preferredPort)
            val sharedPort = LocalWeChatPluginStore.load().lastConnectPort
            if (sharedPort in 1..65535) add("127.0.0.1" to sharedPort)
        }.distinct()
        if (candidates.isEmpty()) {
            report("warn", "rc_adb_no_candidates", mapOf("preferredPort" to (preferredPort?.toString() ?: "")))
            error("未发现本机无线调试端口（仅高级 shell 模式需要；默认内置模式无需无线调试）")
        }
        val candStr = candidates.joinToString(",") { "${it.first}:${it.second}" }
        var lastErr: Throwable? = null
        for ((host, port) in candidates) {
            try {
                return DirectAdbTransport.connect(host, port, timeoutMs = 5_000) to port
            } catch (e: Throwable) {
                lastErr = e
            }
        }
        report("error", "rc_adb_connect_failed", mapOf(
            "discovered" to (discovered?.let { "${it.first}:${it.second}" } ?: "none"),
            "candidates" to candStr,
            "error" to (lastErr?.message ?: lastErr?.javaClass?.simpleName ?: "unknown"),
        ))
        error("无法连接本机无线调试（${lastErr?.message ?: "连接失败"}）")
    }

    fun queryRemoteStatus(conn: DirectAdbConnection): ShellDaemonStatus {
        val pidOut = conn.shell(buildPidQueryCommand()).trim().split(Regex("\\s+"))
            .firstOrNull { it.all(Char::isDigit) && it.isNotEmpty() }.orEmpty()
        val cli = if (pidOut.isNotEmpty()) {
            LocalRemoteControlStore.parseCliStatusJson(
                conn.shell("CLAWKIT_CONTROL_DATA_DIR=$REMOTE_DIR CLAWKIT_CONTROL_IPC=$REMOTE_IPC $REMOTE_BIN --cli status 2>/dev/null || true"),
            )
        } else null
        return ShellDaemonStatus(
            running = pidOut.isNotEmpty(),
            pid = pidOut,
            cli = cli,
            logTail = conn.shell("tail -n 20 $REMOTE_LOG 2>/dev/null || true").trim(),
        )
    }

    fun statusDetail(port: Int, status: ShellDaemonStatus, pushed: Boolean? = null, launchOut: String = "") =
        buildMap {
            put("port", port.toString())
            if (pushed != null) put("pushed", pushed.toString())
            if (launchOut.isNotEmpty()) put("launchOut", launchOut.take(200))
            put("running", status.running.toString())
            put("online", (status.running && status.cli?.online == true).toString())
            put("pid", status.pid)
            put("deviceId", status.cli?.deviceId.orEmpty())
            put("privilegeMode", status.cli?.privilegeMode.orEmpty())
            put("cliError", status.cli?.lastError.orEmpty())
            put("logTail", status.logTail.takeLast(480))
        }
}
