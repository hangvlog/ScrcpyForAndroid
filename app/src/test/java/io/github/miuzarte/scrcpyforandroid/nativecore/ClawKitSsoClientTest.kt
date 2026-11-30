package io.github.miuzarte.scrcpyforandroid.nativecore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClawKitSsoClientTest {

    @Test
    fun parseBeginAndPollResponses() {
        val begin = ClawKitSsoClient.parseBeginResponse(
            """
            {
              "state": "state_1234567890abcdef1234567890abcdef",
              "poll_token": "poll_1234567890abcdef1234567890abcdef",
              "login_url": "https://clawkit.chat/auth?client_id=clawkit-remote&state=abc",
              "expires_in": 300
            }
            """.trimIndent(),
        )
        assertEquals("state_1234567890abcdef1234567890abcdef", begin.state)
        assertEquals(300, begin.expiresInSec)

        val pending = ClawKitSsoClient.parsePollResponse("""{"pending": true}""")
        assertTrue(pending is SsoPollResult.Pending)

        val done = ClawKitSsoClient.parsePollResponse(
            """
            {
              "token": "eyJhbGciOiJIUzI1NiJ9.payload.sig",
              "refresh_token": "sid.secret_refresh_token",
              "user": {"id": 4, "username": "hang", "nickname": "Hang"}
            }
            """.trimIndent(),
        )
        assertTrue(done is SsoPollResult.Authenticated)
        val tokens = (done as SsoPollResult.Authenticated).tokens
        assertEquals("hang", tokens.username)
        assertEquals("Hang", tokens.nickname)
        assertEquals("sid.secret_refresh_token", tokens.refreshToken)
    }

    @Test
    fun parseBootstrapResponseExtractsProfilesAndAdbSync() {
        val parsed = ClawKitSsoClient.parseBootstrapResponse(
            """
            {
              "code": 1,
              "data": {
                "user": {"id": 4, "username": "hang", "nickname": "Hang", "role": "admin"},
                "profiles": [
                  {
                    "host_id": "k60",
                    "name": "K60 Ultra (SSH)",
                    "sshHost": "152.136.14.113",
                    "sshPort": 22,
                    "sshUser": "k60mac",
                    "hostKeyFingerprint": "SHA256:wvrmHma/m38WB3C8y95xz+QSvvtC1//u0AP+nD5ytAs",
                    "remoteBindHost": "127.0.0.1",
                    "remoteBindPort": 15555,
                    "privateKey": "-----BEGIN OPENSSH PRIVATE KEY-----\nTEST\n-----END OPENSSH PRIVATE KEY-----",
                    "wakeUrl": "https://clawkit.chat/api/admin/wechat/hosts/k60/remote-tunnel/start",
                    "stopUrl": "https://clawkit.chat/api/admin/wechat/hosts/k60/remote-tunnel/stop",
                    "wakeToken": "rt_tok_example_12345678901234567890",
                    "wakeWaitSeconds": 18,
                    "autoStopOnDisconnect": false,
                    "startScrcpyOnConnect": true,
                    "openFullscreenOnStart": true
                  }
                ],
                "adb_key_sync": {
                  "k60": {
                    "status": "succeeded",
                    "result": {"added": true, "already_present": false}
                  }
                }
              }
            }
            """.trimIndent(),
        )
        assertEquals("hang", parsed.username)
        assertEquals(1, parsed.profiles.size)
        assertEquals("K60 Ultra (SSH)", parsed.profiles[0].name)
        assertEquals("152.136.14.113", parsed.profiles[0].sshHost)
        assertEquals(1, parsed.adbKeySync.size)
        assertEquals("succeeded", parsed.adbKeySync[0].status)
        assertTrue(parsed.adbKeySync[0].added)
    }

    @Test
    fun extractErrorMessagePrefersFastApiDetail() {
        assertEquals(
            "需要管理员权限",
            ClawKitSsoClient.extractErrorMessage(403, """{"detail": "需要管理员权限"}"""),
        )
        assertEquals("HTTP 502", ClawKitSsoClient.extractErrorMessage(502, "bad gateway"))
    }
}
