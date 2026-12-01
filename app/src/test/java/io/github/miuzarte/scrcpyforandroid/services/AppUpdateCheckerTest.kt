package io.github.miuzarte.scrcpyforandroid.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
