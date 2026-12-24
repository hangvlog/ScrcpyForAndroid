package io.github.miuzarte.scrcpyforandroid.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalRemoteControlStoreTest {

    @Test
    fun parseCliStatusJsonExtractsOnlineAndDeviceMetadata() {
        val raw = """
            {
              "status": "status",
              "data": {
                "device_id": "c2517fdc-a58b-4d84-9fb1-b079a84dd227",
                "hostname": "REDMI K90 (2510DRK44C)",
                "online": true,
                "guest_mode": true,
                "privilege_mode": "shell"
              }
            }
        """.trimIndent()

        val parsed = LocalRemoteControlStore.parseCliStatusJson(raw)
        assertNotNull(parsed)
        assertTrue(parsed!!.online)
        assertTrue(parsed.guestMode)
        assertEquals("c2517fdc-a58b-4d84-9fb1-b079a84dd227", parsed.deviceId)
        assertEquals("REDMI K90 (2510DRK44C)", parsed.hostname)
        assertEquals("shell", parsed.privilegeMode)
    }

    @Test
    fun parseCliStatusJsonHandlesOfflineAndGarbage() {
        assertNull(LocalRemoteControlStore.parseCliStatusJson(""))
        assertNull(LocalRemoteControlStore.parseCliStatusJson("not json"))

        val offline = LocalRemoteControlStore.parseCliStatusJson(
            """{"status":"status","data":{"online":false,"last_error":"network down"}}""",
        )
        assertNotNull(offline)
        assertFalse(offline!!.online)
        assertEquals("network down", offline.lastError)
    }

    @Test
    fun defaultDaemonUrlAndSha256AreValid() {
        assertTrue(LocalRemoteControlStore.DEFAULT_DAEMON_URL.startsWith("https://msstest.sankuai.com/"))
        assertEquals(64, LocalRemoteControlStore.DEFAULT_DAEMON_SHA256.length)
        assertTrue(LocalRemoteControlConfig().autoStart)
    }

    @Test
    fun shellCommandsAvoidToyboxSelfKillPatterns() {
        val stop = LocalRemoteControlManager.buildStopCommand()
        val launch = LocalRemoteControlManager.buildLaunchCommand("https://clawkit.chat")
        val pidQuery = LocalRemoteControlManager.buildPidQueryCommand()
        assertFalse(stop.contains("pkill -f"))
        assertFalse(launch.contains("pkill -f"))
        assertFalse(pidQuery.contains("pgrep -f"))
        assertTrue(launch.contains("pidof clawkit-control-daemon"))
        assertTrue(launch.contains("setsid /data/local/tmp/clawkit-control/clawkit-control-daemon --run-foreground"))
        assertTrue(launch.contains("nohup /data/local/tmp/clawkit-control/clawkit-control-daemon --run-foreground"))
        assertTrue(pidQuery.contains("pidof clawkit-control-daemon"))
        assertTrue(pidQuery.contains("pidof clawkit-control"))
    }
}
