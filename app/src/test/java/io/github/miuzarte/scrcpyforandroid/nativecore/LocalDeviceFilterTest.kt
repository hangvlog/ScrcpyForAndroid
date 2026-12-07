package io.github.miuzarte.scrcpyforandroid.nativecore

import io.github.miuzarte.scrcpyforandroid.models.ConnectionTarget
import io.github.miuzarte.scrcpyforandroid.models.DeviceShortcut
import io.github.miuzarte.scrcpyforandroid.models.SshTunnelConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalDeviceFilterTest {

    @Test
    fun rejectsBlankAndMissingHostLanTargets() {
        assertNull(ConnectionTarget.unmarshalFrom(""))
        assertNull(ConnectionTarget.unmarshalFrom("   "))
        assertNull(ConnectionTarget.unmarshalFrom(":5555"))
        assertNull(ConnectionTarget.unmarshalFrom("[]"))

        val valid = ConnectionTarget.unmarshalFrom("192.168.1.113:5555")
        assertEquals("192.168.1.113", valid?.host)
        assertEquals(5555, valid?.port)
    }

    @Test
    fun filtersLoopbackSelfDeviceAndBlankNonSshShortcutsOnly() {
        val localIps = setOf("127.0.0.1", "localhost", "::1", "192.168.1.88")
        assertTrue(LocalDeviceFilter.isLocalDeviceHost("127.0.0.1", localIps))
        assertTrue(LocalDeviceFilter.isLocalDeviceHost("192.168.1.88", localIps))
        assertTrue(LocalDeviceFilter.isLocalDeviceHost("localhost", localIps))
        assertFalse(LocalDeviceFilter.isLocalDeviceHost("192.168.1.113", localIps))

        val blankPortOnlyShortcut = DeviceShortcut(
            name = "",
            addresses = listOf(":5555"),
        )
        assertTrue(LocalDeviceFilter.isInvalidEmptyShortcut(blankPortOnlyShortcut))
        assertTrue(LocalDeviceFilter.shouldAutoPurgeShortcut(blankPortOnlyShortcut, localIps))

        val emptyAddressShortcut = DeviceShortcut(
            name = "",
            addresses = listOf(""),
        )
        assertTrue(LocalDeviceFilter.isInvalidEmptyShortcut(emptyAddressShortcut))
        assertTrue(LocalDeviceFilter.shouldAutoPurgeShortcut(emptyAddressShortcut, localIps))

        val selfLanShortcut = DeviceShortcut(
            name = "MyOwnPhone",
            addresses = listOf("192.168.1.88:37451"),
        )
        assertTrue(LocalDeviceFilter.shouldAutoPurgeShortcut(selfLanShortcut, localIps))

        val loopbackShortcut = DeviceShortcut(
            name = "Local",
            addresses = listOf("127.0.0.1:5555"),
        )
        assertTrue(LocalDeviceFilter.shouldAutoPurgeShortcut(loopbackShortcut, localIps))

        val staleSelfOnCellular = DeviceShortcut(
            name = "24117RK2CC (8E869140)",
            addresses = listOf("192.168.1.99:41234"),
        )
        assertTrue(LocalDeviceFilter.shouldAutoPurgeShortcut(staleSelfOnCellular, localIps, "24117RK2CC"))

        val staleSelfByDeviceAlias = DeviceShortcut(
            name = "corot (ABC123)",
            addresses = listOf("192.168.1.99:41234"),
        )
        assertTrue(
            LocalDeviceFilter.shouldAutoPurgeShortcut(
                staleSelfByDeviceAlias,
                localIps,
                "23078RKD5C",
                extraSelfNames = listOf("corot"),
            ),
        )

        val otherLanShortcut = DeviceShortcut(
            name = "K60 LAN",
            addresses = listOf("192.168.1.113:5555"),
        )
        assertFalse(LocalDeviceFilter.shouldAutoPurgeShortcut(otherLanShortcut, localIps, "24117RK2CC"))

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
        assertFalse(LocalDeviceFilter.isInvalidEmptyShortcut(sshRemoteShortcut))
        assertFalse(LocalDeviceFilter.shouldAutoPurgeShortcut(sshRemoteShortcut, localIps))

        val y700SshShortcut = DeviceShortcut(
            name = "拯救者 Y700 (SSH)",
            addresses = listOf(""),
            sshTunnel = SshTunnelConfig(
                enabled = true,
                sshHost = "152.136.14.113",
                sshUser = "y700mac",
                remoteBindPort = 15556,
                hostKeyFingerprint = "SHA256:test",
            ),
        )
        assertFalse(LocalDeviceFilter.shouldAutoPurgeShortcut(y700SshShortcut, localIps))
    }
}
