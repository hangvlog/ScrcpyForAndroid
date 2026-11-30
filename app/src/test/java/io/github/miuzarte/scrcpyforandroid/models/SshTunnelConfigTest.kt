package io.github.miuzarte.scrcpyforandroid.models

import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import io.github.miuzarte.scrcpyforandroid.nativecore.PinnedFingerprintHostKeyRepository
import io.github.miuzarte.scrcpyforandroid.nativecore.RemoteWakeClient
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.util.OpenSSHPrivateKeyUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import java.util.Base64

class SshTunnelConfigTest {

    @Test
    fun normalizeFingerprintAcceptsSha256AndOpenSshPublicKey() {
        assertEquals(
            "SHA256:wvrmHma/m38WB3C8y95xz+QSvvtC1//u0AP+nD5ytAs",
            SshTunnelConfig.normalizeHostKeyFingerprint("  sha256:wvrmHma/m38WB3C8y95xz+QSvvtC1//u0AP+nD5ytAs= "),
        )
        val rawKey = "fake-ssh-ed25519-key-blob".toByteArray(Charsets.UTF_8)
        val expected = SshTunnelConfig.computeSha256Fingerprint(rawKey)
        val pubLine = "ssh-ed25519 ${Base64.getEncoder().encodeToString(rawKey)} root@vps"
        assertEquals(expected, SshTunnelConfig.normalizeHostKeyFingerprint(pubLine))
    }

    @Test
    fun pinnedHostKeyRepositoryMatchesExactSha256Only() {
        val rawKey = "server-ed25519-host-key-bytes".toByteArray(Charsets.UTF_8)
        val expectedFp = SshTunnelConfig.computeSha256Fingerprint(rawKey)
        val repo = PinnedFingerprintHostKeyRepository(expectedFp)

        assertEquals(HostKeyRepository.OK, repo.check("152.136.14.113", rawKey))
        assertEquals(expectedFp, repo.lastObservedFingerprint)

        val tampered = "different-host-key-bytes".toByteArray(Charsets.UTF_8)
        assertEquals(HostKeyRepository.CHANGED, repo.check("152.136.14.113", tampered))
        assertEquals(SshTunnelConfig.computeSha256Fingerprint(tampered), repo.lastObservedFingerprint)
    }

    @Test
    fun importPayloadParsesAndValidates() {
        val raw = """
            {
              "name": "K60 Ultra",
              "sshHost": "152.136.14.113",
              "sshPort": 22,
              "sshUser": "k60mac",
              "hostKeyFingerprint": "SHA256:wvrmHma/m38WB3C8y95xz+QSvvtC1//u0AP+nD5ytAs",
              "remoteBindHost": "127.0.0.1",
              "remoteBindPort": 15555,
              "privateKey": "-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n-----END OPENSSH PRIVATE KEY-----",
              "wakeUrl": "https://clawkit.chat/api/admin/wechat/hosts/k60/remote-tunnel/start",
              "wakeToken": "tok_test_123456"
            }
        """.trimIndent()
        val parsed = SshTunnelImportPayload.parse(raw)
        val cfg = parsed.toTunnelConfig()
        assertTrue(cfg.enabled)
        assertEquals("152.136.14.113", cfg.sshHost)
        assertEquals("k60mac", cfg.sshUser)
        assertEquals(15555, cfg.remoteBindPort)
        assertNull(cfg.validateForConnect())
        assertEquals("SSH · k60mac@152.136.14.113 -> 127.0.0.1:15555", cfg.displaySummary())
    }

    @Test
    fun deviceShortcutsIsolateMultipleSshDevicesAndMatchByShortcutId() {
        val first = DeviceShortcut(
            name = "K60",
            addresses = listOf(""),
            sshTunnel = SshTunnelConfig(enabled = true, sshHost = "1.2.3.4", sshUser = "u1", hostKeyFingerprint = "SHA256:aaa"),
        )
        val second = DeviceShortcut(
            name = "K90",
            addresses = listOf(""),
            sshTunnel = SshTunnelConfig(enabled = true, sshHost = "5.6.7.8", sshUser = "u2", hostKeyFingerprint = "SHA256:bbb"),
        )
        val list = DeviceShortcuts(emptyList()).upsert(first).upsert(second)
        assertEquals(2, list.size)

        val d1 = list[0]
        val d2 = list[1]
        val target = ConnectionTarget(
            host = "127.0.0.1",
            port = 43210,
            connectionType = DeviceConnectionType.SSH_TUNNEL,
            shortcutId = d1.id,
            displayLabel = d1.displaySubtitle,
        )
        assertTrue(d1.matchesAddress(target))
        assertFalse(d2.matchesAddress(target))

        // Round-trip JSON serialization preserves sshTunnel fields
        val roundTripped = DeviceShortcuts.unmarshalFrom(list.marshalToString())
        assertEquals(2, roundTripped.size)
        assertEquals("1.2.3.4", roundTripped[0].sshTunnel?.sshHost)
        assertTrue(roundTripped[0].isSshTunnelEnabled)
    }

    @Test
    fun jschCanLoadOpenSshEd25519PrivateKeyInMemory() {
        val gen = Ed25519KeyPairGenerator()
        gen.init(Ed25519KeyGenerationParameters(SecureRandom()))
        val kp = gen.generateKeyPair()
        val rawOpenSsh = OpenSSHPrivateKeyUtil.encodePrivateKey(kp.private)
        val pem = buildString {
            appendLine("-----BEGIN OPENSSH PRIVATE KEY-----")
            Base64.getMimeEncoder(70, "\n".toByteArray()).encodeToString(rawOpenSsh).let { appendLine(it) }
            appendLine("-----END OPENSSH PRIVATE KEY-----")
        }

        val jsch = JSch()
        val privBytes = pem.toByteArray(Charsets.UTF_8)
        jsch.addIdentity("test-ed25519", privBytes, null, null)
        assertNotNull(jsch.identityNames)
        assertTrue(jsch.identityNames.contains("test-ed25519"))
    }

    @Test
    fun remoteWakeClientParsesTunnelRunningFlag() {
        assertTrue(RemoteWakeClient.parseTunnelRunning("""{"code":200,"data":{"tunnel_running":true}}"""))
        assertFalse(RemoteWakeClient.parseTunnelRunning("""{"code":200,"data":{"tunnel_running":false}}"""))
        assertFalse(RemoteWakeClient.parseTunnelRunning("not-json"))
    }
}
