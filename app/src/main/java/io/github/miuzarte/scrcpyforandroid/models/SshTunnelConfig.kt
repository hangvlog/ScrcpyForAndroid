package io.github.miuzarte.scrcpyforandroid.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.Base64

@Serializable
data class SshTunnelConfig(
    val enabled: Boolean = false,
    val sshHost: String = "",
    val sshPort: Int = DEFAULT_SSH_PORT,
    val sshUser: String = "",
    val hostKeyFingerprint: String = "",
    val remoteBindHost: String = DEFAULT_REMOTE_BIND_HOST,
    val remoteBindPort: Int = DEFAULT_REMOTE_BIND_PORT,
    val wakeUrl: String = "",
    val stopUrl: String = "",
    val wakeWaitSeconds: Int = DEFAULT_WAKE_WAIT_SECONDS,
    val autoStopOnDisconnect: Boolean = false,
) {
    fun normalized(): SshTunnelConfig = copy(
        sshHost = sshHost.trim(),
        sshPort = sshPort.coerceIn(1, 65535),
        sshUser = sshUser.trim(),
        hostKeyFingerprint = normalizeHostKeyFingerprint(hostKeyFingerprint),
        remoteBindHost = remoteBindHost.trim().ifBlank { DEFAULT_REMOTE_BIND_HOST },
        remoteBindPort = remoteBindPort.coerceIn(1, 65535),
        wakeUrl = wakeUrl.trim(),
        stopUrl = stopUrl.trim(),
        wakeWaitSeconds = wakeWaitSeconds.coerceIn(3, 60),
    )

    fun displaySummary(): String {
        val userPart = sshUser.trim().takeIf { it.isNotBlank() }?.let { "$it@" }.orEmpty()
        val hostPart = sshHost.trim().ifBlank { "ssh" }
        val portPart = if (sshPort != DEFAULT_SSH_PORT) ":$sshPort" else ""
        val targetHost = remoteBindHost.trim().ifBlank { DEFAULT_REMOTE_BIND_HOST }
        return "SSH · $userPart$hostPart$portPart -> $targetHost:$remoteBindPort"
    }

    fun validateForConnect(): String? {
        if (!enabled) return "SSH tunnel is not enabled"
        if (sshHost.isBlank()) return "SSH host is empty"
        if (sshPort !in 1..65535) return "Invalid SSH port: $sshPort"
        if (sshUser.isBlank()) return "SSH username is empty"
        if (remoteBindPort !in 1..65535) return "Invalid target forward port: $remoteBindPort"
        val normalizedFp = normalizeHostKeyFingerprint(hostKeyFingerprint)
        if (normalizedFp.isBlank()) {
            return "SSH host key SHA-256 fingerprint is required"
        }
        if (!normalizedFp.startsWith("SHA256:")) {
            return "SSH host key fingerprint must be SHA256:... or OpenSSH public key line"
        }
        if (wakeUrl.isNotBlank() && !wakeUrl.startsWith("https://") && !wakeUrl.startsWith("http://")) {
            return "Wake URL must start with https:// or http://"
        }
        if (stopUrl.isNotBlank() && !stopUrl.startsWith("https://") && !stopUrl.startsWith("http://")) {
            return "Stop URL must start with https:// or http://"
        }
        return null
    }

    companion object {
        const val DEFAULT_SSH_PORT = 22
        const val DEFAULT_REMOTE_BIND_HOST = "127.0.0.1"
        const val DEFAULT_REMOTE_BIND_PORT = 15555
        const val DEFAULT_WAKE_WAIT_SECONDS = 18

        /**
         * Accepts either:
         * - OpenSSH fingerprint: "SHA256:xxxx..." (base64 without padding)
         * - Full OpenSSH host public key line: "ssh-ed25519 AAAA... [comment]"
         * Returns normalized "SHA256:<unpadded-base64>" or trimmed input if unparseable.
         */
        fun normalizeHostKeyFingerprint(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return ""
            if (trimmed.startsWith("SHA256:", ignoreCase = true)) {
                val b64 = trimmed.substring(7).trim().trimEnd('=')
                return if (b64.isNotBlank()) "SHA256:$b64" else ""
            }
            val parts = trimmed.split(Regex("\\s+"))
            if (parts.size >= 2 && (parts[0].startsWith("ssh-") || parts[0].startsWith("ecdsa-"))) {
                val decoded = runCatching { Base64.getDecoder().decode(parts[1]) }.getOrNull()
                if (decoded != null && decoded.isNotEmpty()) {
                    return computeSha256Fingerprint(decoded)
                }
            }
            return trimmed
        }

        fun computeSha256Fingerprint(keyBlob: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(keyBlob)
            val b64 = Base64.getEncoder().withoutPadding().encodeToString(digest)
            return "SHA256:$b64"
        }
    }
}

@Serializable
data class SshTunnelImportPayload(
    val name: String = "",
    val sshHost: String = "",
    val sshPort: Int = SshTunnelConfig.DEFAULT_SSH_PORT,
    val sshUser: String = "",
    val hostKeyFingerprint: String = "",
    val remoteBindHost: String = SshTunnelConfig.DEFAULT_REMOTE_BIND_HOST,
    val remoteBindPort: Int = SshTunnelConfig.DEFAULT_REMOTE_BIND_PORT,
    val privateKey: String = "",
    val passphrase: String = "",
    val wakeUrl: String = "",
    val stopUrl: String = "",
    val wakeToken: String = "",
    val wakeWaitSeconds: Int = SshTunnelConfig.DEFAULT_WAKE_WAIT_SECONDS,
    val autoStopOnDisconnect: Boolean = false,
    val startScrcpyOnConnect: Boolean = true,
    val openFullscreenOnStart: Boolean = true,
) {
    fun toTunnelConfig(): SshTunnelConfig = SshTunnelConfig(
        enabled = true,
        sshHost = sshHost,
        sshPort = sshPort,
        sshUser = sshUser,
        hostKeyFingerprint = hostKeyFingerprint,
        remoteBindHost = remoteBindHost,
        remoteBindPort = remoteBindPort,
        wakeUrl = wakeUrl,
        stopUrl = stopUrl,
        wakeWaitSeconds = wakeWaitSeconds,
        autoStopOnDisconnect = autoStopOnDisconnect,
    ).normalized()

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        fun parse(raw: String): SshTunnelImportPayload {
            val cleaned = raw.trim()
            require(cleaned.startsWith("{")) { "Clipboard content is not a valid SSH tunnel JSON object" }
            val payload = json.decodeFromString<SshTunnelImportPayload>(cleaned)
            val config = payload.toTunnelConfig()
            val error = config.validateForConnect()
            require(error == null) { error ?: "Invalid SSH tunnel config" }
            require(payload.privateKey.isNotBlank()) { "SSH tunnel JSON must include privateKey" }
            return payload
        }
    }
}
