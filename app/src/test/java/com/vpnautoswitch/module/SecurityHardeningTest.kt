package com.vpnautoswitch.module

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 配置脱敏与状态通知广播签名的守卫测试。 */
class SecurityHardeningTest {

    @Test
    fun `provider redaction removes external token but keeps notify key`() {
        val cfg = Config(
            externalToken = "top-secret-token",
            notifyKey = "deadbeef",
            targets = setOf("com.example.app"),
        )
        val json = JSONObject(cfg.redactedForProvider().toJson())
        assertFalse(json.has("extToken"))
        assertEquals("deadbeef", json.getString("nkey"))
        assertEquals(1, json.getJSONArray("targets").length())
    }

    @Test
    fun `mirror redaction removes both secrets`() {
        val cfg = Config(externalToken = "top-secret-token", notifyKey = "deadbeef")
        val json = JSONObject(cfg.redactedForMirror().toJson())
        assertFalse(json.has("extToken"))
        assertFalse(json.has("nkey"))
        assertEquals(Config.SCHEMA, json.getInt("schema"))
    }

    @Test
    fun `config round trip keeps secrets in local storage`() {
        val cfg = Config(externalToken = "tok", notifyKey = "key")
        val parsed = Config.parse(cfg.toJson())!!
        assertEquals("tok", parsed.externalToken)
        assertEquals("key", parsed.notifyKey)
    }

    @Test
    fun `provider caller whitelist only allows self and system`() {
        assertTrue(Config.isAllowedProviderCaller(1000, 10_123))
        assertTrue(Config.isAllowedProviderCaller(10_123, 10_123))
        assertFalse(Config.isAllowedProviderCaller(10_124, 10_123))
        assertFalse(Config.isAllowedProviderCaller(2000, 10_123))
    }

    @Test
    fun `notify signature verifies exact payload and rejects tampering`() {
        val key = NotifySignature.newKey()
        assertEquals(64, key.length)
        val sig = NotifySignature.sign(key, true, "VPN 自动开关", "VPN 已连接 · 目标应用在前台", "com.vpn", 1234L, false)
        assertTrue(NotifySignature.verify(key, sig, true, "VPN 自动开关", "VPN 已连接 · 目标应用在前台", "com.vpn", 1234L, false))
        assertFalse(NotifySignature.verify(key, sig, false, "VPN 自动开关", "VPN 已连接 · 目标应用在前台", "com.vpn", 1234L, false))
        assertFalse(NotifySignature.verify(key, sig, true, "VPN 自动开关", "VPN 已连接 · 目标应用在前台", "com.vpn", 1235L, false))
        assertFalse(NotifySignature.verify(key, sig, true, "VPN 自动开关", "VPN 已连接 · 目标应用在前台", "com.vpn", 1234L, true))
        assertFalse(NotifySignature.verify(key, sig, true, "VPN 自动开关", "VPN 未连接 · 目标应用在前台", "com.vpn", 1234L, false))
        assertFalse(NotifySignature.verify(key, "deadbeef", true, "VPN 自动开关", "VPN 已连接 · 目标应用在前台", "com.vpn", 1234L, false))
        assertFalse(NotifySignature.verify("", sig, true, "VPN 自动开关", "VPN 已连接 · 目标应用在前台", "com.vpn", 1234L, false))
        assertNotEquals(sig, NotifySignature.sign(NotifySignature.newKey(), true, "VPN 自动开关", "VPN 已连接 · 目标应用在前台", "com.vpn", 1234L, false))
    }

    @Test
    fun `backup export strips secrets and import keeps local ones`() {
        val local = Config(
            externalToken = "local-token",
            notifyKey = "local-key",
            language = Config.LANGUAGE_EN,
            targets = setOf("com.example.app"),
        )
        val exported = JSONObject(local.redactedForMirror().toJson())
        assertFalse(exported.has("extToken"))
        assertFalse(exported.has("nkey"))
        assertEquals(1, exported.getJSONArray("targets").length())
        val imported = Config.parse(exported.toString())!!
        val merged = imported.copy(
            language = local.language,
            externalToken = local.externalToken,
            notifyKey = local.notifyKey,
        )
        assertEquals("local-token", merged.externalToken)
        assertEquals("local-key", merged.notifyKey)
        assertEquals(setOf("com.example.app"), merged.targets)
    }

    @Test
    fun `notify signature payload is injective with separators`() {
        val key = "key"
        val a = NotifySignature.sign(key, true, "a|b", "c", "", 0L, false)
        val b = NotifySignature.sign(key, true, "a", "b|c", "", 0L, false)
        assertNotEquals(a, b)
    }
}
