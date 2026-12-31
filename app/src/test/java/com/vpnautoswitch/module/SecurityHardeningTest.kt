package com.vpnautoswitch.module

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 配置脱敏、外部口令摘要与状态通知广播签名的守卫测试。 */
class SecurityHardeningTest {

    @Test
    fun `provider redaction removes external token hash but keeps notify key`() {
        val cfg = Config(
            externalTokenHash = ExternalTokens.hash("top-secret-token"),
            notifyKey = "deadbeef",
            targets = setOf("com.example.app"),
        )
        val json = JSONObject(cfg.redactedForProvider().toJson())
        assertFalse(json.has("extToken"))
        assertFalse(json.has("extTokenHash"))
        assertEquals("deadbeef", json.getString("nkey"))
        assertEquals(1, json.getJSONArray("targets").length())
    }

    @Test
    fun `mirror redaction removes both secrets`() {
        val cfg = Config(externalTokenHash = ExternalTokens.hash("top-secret-token"), notifyKey = "deadbeef")
        val json = JSONObject(cfg.redactedForMirror().toJson())
        assertFalse(json.has("extToken"))
        assertFalse(json.has("extTokenHash"))
        assertFalse(json.has("nkey"))
        assertEquals(Config.SCHEMA, json.getInt("schema"))
    }

    @Test
    fun `config round trip keeps secrets in local storage`() {
        val hash = ExternalTokens.hash("tok")
        val cfg = Config(externalTokenHash = hash, notifyKey = "key")
        val parsed = Config.parse(cfg.toJson())!!
        assertEquals(hash, parsed.externalTokenHash)
        assertEquals("key", parsed.notifyKey)
        // 新格式不再写明文口令字段
        assertFalse(JSONObject(cfg.toJson()).has("extToken"))
    }

    @Test
    fun `legacy plaintext token migrates to hash and is not written back`() {
        val legacy = JSONObject()
            .put("schema", 12)
            .put("extToken", "old-plain-token")
            .toString()
        val parsed = Config.parse(legacy)!!
        assertEquals(ExternalTokens.hash("old-plain-token"), parsed.externalTokenHash)
        assertTrue(ExternalTokens.matches("old-plain-token", parsed.externalTokenHash))
        assertFalse(JSONObject(parsed.toJson()).has("extToken"))
    }

    @Test
    fun `external token matching is exact and disabled when empty`() {
        val hash = ExternalTokens.hash("correct horse")
        assertTrue(ExternalTokens.matches("correct horse", hash))
        assertFalse(ExternalTokens.matches("correct hors", hash))
        assertFalse(ExternalTokens.matches("correct horse ", hash))
        assertFalse(ExternalTokens.matches("", ""))
        assertFalse(ExternalTokens.matches("anything", ""))
        assertEquals(64, hash.length)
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
            externalTokenHash = ExternalTokens.hash("local-token"),
            notifyKey = "local-key",
            language = Config.LANGUAGE_EN,
            targets = setOf("com.example.app"),
        )
        val exported = JSONObject(local.redactedForMirror().toJson())
        assertFalse(exported.has("extToken"))
        assertFalse(exported.has("extTokenHash"))
        assertFalse(exported.has("nkey"))
        assertEquals(1, exported.getJSONArray("targets").length())
        val imported = Config.parse(exported.toString())!!
        val merged = imported.copy(
            language = local.language,
            externalTokenHash = local.externalTokenHash,
            notifyKey = local.notifyKey,
        )
        assertEquals(local.externalTokenHash, merged.externalTokenHash)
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
