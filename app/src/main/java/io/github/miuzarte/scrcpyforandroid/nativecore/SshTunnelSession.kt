package io.github.miuzarte.scrcpyforandroid.nativecore

import android.util.Log
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UserInfo
import io.github.miuzarte.scrcpyforandroid.models.SshTunnelConfig
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.util.Base64
import java.util.Properties
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class ActiveSshTunnel(
    val deviceId: String,
    val localHost: String,
    val localPort: Int,
    val displayLabel: String,
    val stopUrl: String,
    val wakeToken: String,
    val autoStopOnDisconnect: Boolean,
    val wakeTriggered: Boolean,
    val remoteAlreadyRunning: Boolean,
)

internal class PinnedFingerprintHostKeyRepository(
    expectedFingerprintRaw: String,
) : HostKeyRepository {
    val expectedFingerprint: String =
        SshTunnelConfig.normalizeHostKeyFingerprint(expectedFingerprintRaw)

    @Volatile
    var lastObservedFingerprint: String? = null
        private set

    override fun check(host: String?, key: ByteArray?): Int {
        if (key == null || key.isEmpty()) return HostKeyRepository.NOT_INCLUDED
        val actual = SshTunnelConfig.computeSha256Fingerprint(key)
        lastObservedFingerprint = actual
        return if (expectedFingerprint.isNotBlank() && actual == expectedFingerprint) {
            HostKeyRepository.OK
        } else {
            HostKeyRepository.CHANGED
        }
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
    override fun remove(host: String?, type: String?) = Unit
    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
    override fun getKnownHostsRepositoryID(): String = "pinned-sha256"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}

/**
 * App-wide singleton managing the active SSH local port-forwarding tunnel (-L)
 * for remote ADB connections over an isolated VPS loopback listener.
 *
 * Uses pure-Java mwiede/jsch + BouncyCastle (Ed25519/RSA/ECDSA) with strict
 * SHA-256 host key pinning and in-memory private keys from Keystore storage.
 */
object SshTunnelSession {
    private const val TAG = "SshTunnelSession"
    private const val SSH_CONNECT_TIMEOUT_MS = 15_000
    private const val SERVER_ALIVE_INTERVAL_MS = 15_000
    private const val SERVER_ALIVE_COUNT_MAX = 3

    private val lock = Any()
    private val pendingSession = AtomicReference<Session?>(null)

    @Volatile
    private var activeSession: Session? = null

    @Volatile
    private var activeTunnel: ActiveSshTunnel? = null

    val currentTunnel: ActiveSshTunnel? get() = activeTunnel

    fun isAlive(): Boolean {
        val s = activeSession ?: return false
        return runCatching { s.isConnected }.getOrDefault(false)
    }

    /**
     * Opens an SSH local port-forward 127.0.0.1:<ephemeral> -> remoteBindHost:remoteBindPort.
     * Optionally triggers [SshTunnelConfig.wakeUrl] before connecting so an idle rooted host
     * brings up adbd + reverse tunnel on demand.
     */
    fun openTunnel(
        deviceId: String,
        rawConfig: SshTunnelConfig,
        credentials: SshTunnelCredentials,
    ): ActiveSshTunnel {
        val config = rawConfig.normalized()
        val validationError = config.validateForConnect()
        require(validationError == null) { validationError ?: "Invalid SSH tunnel configuration" }
        require(credentials.hasPrivateKey) {
            "SSH private key is missing for this device. Import or paste a private key first."
        }

        // 1. Fire optional on-demand wake in parallel with JSch SSH handshake so both
        //    complete concurrently instead of paying wake + SSH latency sequentially.
        val wakeExecutor = if (config.wakeUrl.isNotBlank()) Executors.newSingleThreadExecutor() else null
        val wakeFuture = wakeExecutor?.submit(Callable {
            Log.i(TAG, "openTunnel(): triggering wake endpoint for device=$deviceId")
            RemoteWakeClient.postAction(
                url = config.wakeUrl,
                bearerToken = credentials.wakeToken,
                bodyJson = """{"reason":"scrcpy-android-connect"}""",
            )
        })

        // 2. Build JSch session with low-latency TCP_NODELAY socket and fast mobile ciphers.
        val jsch = JSch()
        val hostKeyRepo = PinnedFingerprintHostKeyRepository(config.hostKeyFingerprint)
        jsch.hostKeyRepository = hostKeyRepo

        val privBytes = credentials.privateKeyPem.toByteArray(Charsets.UTF_8)
        val passBytes = credentials.passphrase.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
        jsch.addIdentity("scrcpy-ssh-$deviceId", privBytes, null, passBytes)

        val session = jsch.getSession(config.sshUser, config.sshHost, config.sshPort).apply {
            val props = Properties().apply {
                put("StrictHostKeyChecking", "yes")
                put("PreferredAuthentications", "publickey")
                put("MaxAuthTries", "2")
                put("server_host_key", "ssh-ed25519,ecdsa-sha2-nistp256,rsa-sha2-512,rsa-sha2-256")
                put("PubkeyAcceptedAlgorithms", "ssh-ed25519,ecdsa-sha2-nistp256,rsa-sha2-512,rsa-sha2-256")
                put("cipher.c2s", "chacha20-poly1305@openssh.com,aes128-gcm@openssh.com,aes128-ctr,aes256-gcm@openssh.com,aes256-ctr")
                put("cipher.s2c", "chacha20-poly1305@openssh.com,aes128-gcm@openssh.com,aes128-ctr,aes256-gcm@openssh.com,aes256-ctr")
                put("compression.s2c", "none")
                put("compression.c2s", "none")
            }
            setConfig(props)
            setSocketFactory(LowLatencySshSocketFactory)
            serverAliveInterval = SERVER_ALIVE_INTERVAL_MS
            serverAliveCountMax = SERVER_ALIVE_COUNT_MAX
        }

        synchronized(lock) {
            disconnectLocked()
            pendingSession.set(session)
        }

        try {
            Log.i(TAG, "openTunnel(): connecting ${config.sshUser}@${config.sshHost}:${config.sshPort}")
            session.connect(SSH_CONNECT_TIMEOUT_MS)
            val localPort = session.setPortForwardingL(
                "127.0.0.1",
                0,
                config.remoteBindHost,
                config.remoteBindPort,
            )

            var wakeTriggered = false
            var remoteAlreadyRunning = false
            if (wakeFuture != null) {
                val wakeRes = wakeFuture.get(12, TimeUnit.SECONDS)
                if (!wakeRes.ok) {
                    throw IllegalStateException("Remote wake failed (${wakeRes.statusCode}): ${wakeRes.message}")
                }
                wakeTriggered = true
                remoteAlreadyRunning = wakeRes.tunnelRunning
                Log.i(TAG, "openTunnel(): wake ok, tunnelRunning=$remoteAlreadyRunning")
            }

            val tunnel = ActiveSshTunnel(
                deviceId = deviceId,
                localHost = "127.0.0.1",
                localPort = localPort,
                displayLabel = config.displaySummary(),
                stopUrl = config.stopUrl,
                wakeToken = credentials.wakeToken,
                autoStopOnDisconnect = config.autoStopOnDisconnect,
                wakeTriggered = wakeTriggered,
                remoteAlreadyRunning = remoteAlreadyRunning,
            )
            synchronized(lock) {
                pendingSession.set(null)
                activeSession = session
                activeTunnel = tunnel
            }
            Log.i(
                TAG,
                "openTunnel(): established 127.0.0.1:$localPort -> ${config.remoteBindHost}:${config.remoteBindPort}",
            )
            return tunnel
        } catch (e: Exception) {
            synchronized(lock) {
                pendingSession.compareAndSet(session, null)
            }
            runCatching { session.disconnect() }
            val observed = hostKeyRepo.lastObservedFingerprint
            if (observed != null && observed != hostKeyRepo.expectedFingerprint) {
                throw IllegalStateException(
                    "SSH host key mismatch! Expected ${hostKeyRepo.expectedFingerprint}, got $observed",
                    e,
                )
            }
            throw IllegalStateException("SSH tunnel failed: ${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            wakeExecutor?.shutdownNow()
            privBytes.fill(0)
            passBytes?.fill(0)
        }
    }

    /** Force-interrupts an in-flight SSH connect (safe from any thread). */
    fun abortPendingConnect() {
        val pending = pendingSession.getAndSet(null)
        if (pending != null) {
            Log.i(TAG, "abortPendingConnect(): disconnecting pending SSH session")
            runCatching { pending.disconnect() }
        }
    }

    /** Closes the active SSH tunnel and optionally notifies the remote stop endpoint. */
    fun disconnect(triggerStopOverride: Boolean? = null) {
        val prev = synchronized(lock) {
            disconnectLocked()
        }
        if (prev != null) {
            val shouldStop = triggerStopOverride ?: prev.autoStopOnDisconnect
            if (shouldStop && prev.stopUrl.isNotBlank()) {
                runCatching {
                    RemoteWakeClient.postAction(
                        url = prev.stopUrl,
                        bearerToken = prev.wakeToken,
                        bodyJson = """{"reason":"scrcpy-android-disconnect"}""",
                    )
                }.onFailure {
                    Log.w(TAG, "disconnect(): remote stop call failed", it)
                }
            }
        }
    }

    private fun disconnectLocked(): ActiveSshTunnel? {
        abortPendingConnect()
        val prev = activeTunnel
        val s = activeSession
        activeTunnel = null
        activeSession = null
        if (s != null) {
            Log.i(TAG, "disconnectLocked(): closing SSH session")
            runCatching { s.disconnect() }
        }
        return prev
    }

    /** Utility used by unit tests & UI to verify OpenSSH host key blobs. */
    internal fun decodeOpenSshKeyBase64(b64: String): ByteArray = Base64.getDecoder().decode(b64.trim())
}

private object LowLatencySshSocketFactory : SocketFactory {
    override fun createSocket(host: String, port: Int): Socket = Socket(host, port).apply {
        tcpNoDelay = true
        runCatching { sendBufferSize = 256 * 1024 }
        runCatching { receiveBufferSize = 256 * 1024 }
    }

    override fun getInputStream(socket: Socket): InputStream = socket.getInputStream()
    override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()
}
