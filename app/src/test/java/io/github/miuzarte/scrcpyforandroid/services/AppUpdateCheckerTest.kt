package io.github.miuzarte.scrcpyforandroid.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AppUpdateCheckerTest {

    @Test
    fun parseClawKitManifestDetectsNewerVersionAndMetadata() {
        val raw = """
            {
              "code": 200,
              "message": "success",
              "data": {
                "product": "clawkit-remote",
                "current_version": "0.7.3-ssh.3",
                "has_update": true,
                "mandatory": false,
                "latest": {
                  "version": "0.7.4",
                  "notes": ["支持应用内自动检查、SHA-256 校验与一键安装更新"]
                },
                "artifact": {
                  "platform": "android",
                  "arch": "arm64",
                  "channel": "stable",
                  "filename": "ClawKit-Remote-0.7.4-arm64-v8a-release.apk",
                  "size": 28850000,
                  "sha256": "ABCDEF0123456789",
                  "url": "https://msstest.sankuai.com/web-projects/static/hitl-platform/scrcpy-android/ClawKit-Remote-0.7.4-arm64-v8a-release.apk"
                }
              }
            }
        """.trimIndent()

        val info = AppUpdateChecker.parseClawKitManifest(raw, "0.7.3-ssh.3")
        assertTrue(info.hasUpdate)
        assertEquals("0.7.4", info.latestVersion)
        assertEquals("abcdef0123456789", info.sha256)
        assertEquals(28850000L, info.fileSize)
        assertEquals(1, info.notes.size)
        assertTrue(info.downloadUrl.startsWith("https://"))
    }

    @Test
    fun parseClawKitManifestUpToDateReturnsFalse() {
        val raw = """
            {
              "code": 200,
              "data": {
                "has_update": false,
                "latest": {"version": "0.7.4", "notes": []},
                "artifact": {
                  "filename": "ClawKit-Remote-0.7.4-arm64-v8a-release.apk",
                  "url": "https://clawkit.chat/api/releases/clawkit-remote/download/0.7.4/ClawKit-Remote-0.7.4-arm64-v8a-release.apk"
                }
              }
            }
        """.trimIndent()

        val info = AppUpdateChecker.parseClawKitManifest(raw, "0.7.4")
        assertFalse(info.hasUpdate)
        assertEquals("0.7.4", info.latestVersion)
    }

    @Test
    fun compareVersionsHandlesSemverAndSuffixes() {
        assertTrue(AppUpdateChecker.compareVersions("0.7.3-ssh.3", "0.7.4") < 0)
        assertEquals(0, AppUpdateChecker.compareVersions("0.7.4", "v0.7.4"))
        assertTrue(AppUpdateChecker.compareVersions("0.7.5", "0.7.4") > 0)
    }

    @Test
    fun shouldRunCheckRespectsIntervalAndForce() {
        val sample = AppUpdateChecker.ReleaseInfo("0.7.8", "0.7.8", false, "https://clawkit.chat")
        val ready = AppUpdateChecker.State.Ready(sample)
        val interval = AppUpdateChecker.CHECK_INTERVAL_MS

        assertTrue(AppUpdateChecker.shouldRunCheck(AppUpdateChecker.State.Idle, false, 0L, 1_000L, interval))
        assertTrue(AppUpdateChecker.shouldRunCheck(AppUpdateChecker.State.Error, false, 1_000L, 2_000L, interval))
        assertFalse(AppUpdateChecker.shouldRunCheck(AppUpdateChecker.State.Checking, true, 0L, 999_999L, interval))
        assertFalse(AppUpdateChecker.shouldRunCheck(ready, false, 10_000L, 10_000L + interval - 1L, interval))
        assertTrue(AppUpdateChecker.shouldRunCheck(ready, false, 10_000L, 10_000L + interval, interval))
        assertTrue(AppUpdateChecker.shouldRunCheck(ready, true, 10_000L, 10_500L, interval))
    }

    @Test
    fun detectDeviceArchMapsSupportedAbis() {
        assertEquals("arm64", AppUpdateChecker.detectDeviceArch(arrayOf("arm64-v8a", "armeabi-v7a")))
        assertEquals("arm32", AppUpdateChecker.detectDeviceArch(arrayOf("armeabi-v7a")))
        assertEquals("x64", AppUpdateChecker.detectDeviceArch(arrayOf("x86_64", "x86")))
        assertEquals("x86", AppUpdateChecker.detectDeviceArch(arrayOf("x86")))
        assertEquals("arm64", AppUpdateChecker.detectDeviceArch(emptyArray()))
    }

    @Test
    fun verifyCachedApkChecksIntegrity() {
        val temp = File.createTempFile("update-cache-test", ".apk")
        try {
            temp.writeText("clawkit-remote-apk-payload")
            val sha = AppUpdateInstaller.computeFileSha256(temp)
            assertTrue(AppUpdateInstaller.verifyCachedApk(temp, sha))
            assertTrue(AppUpdateInstaller.verifyCachedApk(temp, sha.uppercase()))
            assertFalse(AppUpdateInstaller.verifyCachedApk(temp, "0".repeat(64)))
            temp.writeBytes(ByteArray(0))
            assertFalse(AppUpdateInstaller.verifyCachedApk(temp, ""))
        } finally {
            temp.delete()
        }
    }

    @Test
    fun telemetryReporterSanitizesSecretsAndBuildsValidPayload() {
        val sanitized = UpdateTelemetryReporter.sanitizeValue("HTTP 401 bearer secret123 token=abc999")
        assertFalse(sanitized.contains("secret123"))
        assertFalse(sanitized.contains("abc999"))
        assertTrue(sanitized.contains("[REDACTED]"))

        val payload = UpdateTelemetryReporter.buildPayload(
            level = "WARN",
            type = "api_error",
            message = "update_check_failed: timeout",
            detail = mapOf("version" to "0.7.9"),
            page = "/update",
            appVersion = "0.7.9",
            deviceInfo = "Lenovo TB322FC / Android 15",
            nowMs = 1765180800000L,
        )
        assertTrue(payload.contains("\"source\":\"clawkit-remote\""))
        assertTrue(payload.contains("\"level\":\"warn\""))
        assertTrue(payload.contains("\"type\":\"api_error\""))
        assertTrue(payload.contains("\"appVersion\":\"0.7.9\""))
    }
}
