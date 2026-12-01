package io.github.miuzarte.scrcpyforandroid.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalWeChatPluginStoreTest {

    @Test
    fun parseCompactWeChatCloudJsonBuildsCallbackAndDeviceApi() {
        val raw = """
            {
              "base_url": "https://clawkit.chat",
              "device": "k90",
              "secret": "0123456789abcdef0123456789abcdef01234567"
            }
        """.trimIndent()

        val cfg = LocalWeChatPluginStore.parseConfigJson(raw)
        assertEquals("k90", cfg.device)
        assertEquals("android-k90", cfg.sourceId)
        assertEquals("https://clawkit.chat/api/admin/wechat/callback/k90", cfg.callbackUrl)
        assertEquals("https://clawkit.chat/api/admin/wechat/devices/k90", cfg.deviceApiBase)
        assertTrue(cfg.isConfigured)
    }

    @Test
    fun renderBridgeConfigJsonEnforcesNoRootMode() {
        val cfg = LocalWeChatPluginConfig(
            device = "k90",
            sourceId = "android-k90",
            callbackUrl = "https://clawkit.chat/api/admin/wechat/callback/k90",
            secret = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            androidUser = 0,
        )
        val rendered = LocalWeChatPluginStore.renderBridgeConfigJson(cfg)
        assertTrue(rendered.contains("\"no_root\": true"))
        assertTrue(rendered.contains("\"human_guard_enabled\": false"))
        assertTrue(rendered.contains("\"moments_sync_enabled\": false"))
        assertTrue(rendered.contains("/data/local/tmp/clawkit-wechat-plugin/ocr/rapidocr-cli"))
    }

    @Test
    fun invalidShortSecretIsRejected() {
        val raw = """{"device": "k90", "secret": "short"}"""
        val result = runCatching { LocalWeChatPluginStore.parseConfigJson(raw) }
        assertFalse(result.isSuccess)
    }
}
