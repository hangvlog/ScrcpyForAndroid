package io.github.miuzarte.scrcpyforandroid.nativecore

import io.github.miuzarte.scrcpyforandroid.models.DeviceShortcut
import io.github.miuzarte.scrcpyforandroid.models.SshTunnelConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalDeviceFilterTest {

    @Test
    fun filtersLoopbackAndCurrentDeviceLanIpOnly() {
        val localIps = setOf("127.0.0.1", "localhost", "::1", "192.168.1.88")
        assertTrue(LocalDeviceFilter.isLocalDeviceHost("127.0.0.1", localIps))
        assertTrue(LocalDeviceFilter.isLocalDeviceHost("192.168.1.88", localIps))
        assertTrue(LocalDeviceFilter.isLocalDeviceHost("localhost", localIps))
        assertFalse(LocalDeviceFilter.isLocalDeviceHost("192.168.1.113", localIps))

        val selfLanShortcut = DeviceShortcut(
            name = "MyOwnPhone",
            addresses = listOf("192.168.1.88:37451"),
        )
        assertTrue(LocalDeviceFilter.isSelfDeviceShortcut(selfLanShortcut, localIps))

        val loopbackShortcut = DeviceShortcut(
            name = "Local",
            addresses = listOf("127.0.0.1:5555"),
        )
        assertTrue(LocalDeviceFilter.isSelfDeviceShortcut(loopbackShortcut, localIps))

        val staleSelfOnCellular = DeviceShortcut(
            name = "24117RK2CC (8E869140)",
            addresses = listOf("192.168.1.99:41234"),
        )
        assertTrue(LocalDeviceFilter.isSelfDeviceShortcut(staleSelfOnCellular, localIps, "24117RK2CC"))

        val otherLanShortcut = DeviceShortcut(
            name = "K60 LAN",
            addresses = listOf("192.168.1.113:5555"),
        )
        assertFalse(LocalDeviceFilter.isSelfDeviceShortcut(otherLanShortcut, localIps, "24117RK2CC"))

        val sshRemoteShortcut = DeviceShortcut(
            name = "K60 Ultra (SSH)",
            addresses = listOf(""),
            sshTunnel = SshTunnelConfig(
                enabled = true,
                sshHost = "152.136.14.113",
                sshUser = "k60mac",
                hostKeyFingerprint = "SHA256:test",
            ),
        )
        assertFalse(LocalDeviceFilter.isSelfDeviceShortcut(sshRemoteShortcut, localIps))
    }
}
