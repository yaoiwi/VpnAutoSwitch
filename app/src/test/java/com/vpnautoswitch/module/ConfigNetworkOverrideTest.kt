package com.vpnautoswitch.module

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigNetworkOverrideTest {

    @Test
    fun `app without override follows the global switches`() {
        val config = Config(networkOverride = mapOf("a" to Config.NET_MOBILE))
        assertEquals(Config.NET_FOLLOW, config.networkModeOf("b"))
        assertEquals(Config.NET_MOBILE, config.networkModeOf("a"))
    }

    @Test
    fun `empty value in the map is treated as follow global`() {
        // 手改配置可能留下空串，语义要和「不在表里」一致
        val config = Config(networkOverride = mapOf("a" to ""))
        assertEquals(Config.NET_FOLLOW, config.networkModeOf("a"))
    }

    @Test
    fun `uninstalled package takes its override with it`() {
        val config = Config(
            targets = linkedSetOf("a", "b"),
            networkOverride = mapOf("a" to Config.NET_ANY, "b" to Config.NET_WIFI),
        )
        val next = config.withoutPackages(setOf("a"))
        assertEquals(mapOf("b" to Config.NET_WIFI), next.networkOverride)
    }

    @Test
    fun `moving an app to the off list clears its override`() {
        // 「打开时关闭」优先，留着覆盖没有意义，还会在导出配置里变成孤儿字段
        val config = Config(
            targets = linkedSetOf("a"),
            networkOverride = mapOf("a" to Config.NET_WIFI),
        )
        val (next, _) = RuleConflicts.keepOff(config, setOf("a"))
        assertTrue(next.networkOverride.isEmpty())
    }

    @Test
    fun `new installs keep both switches on and no overrides`() {
        // 升级上来的默认行为必须和 1.8.5 完全一致：两个网络都允许、没有单应用覆盖
        val config = Config()
        assertTrue(config.allowWifi)
        assertTrue(config.allowMobile)
        assertTrue(config.networkOverride.isEmpty())
    }

    @Test
    fun `schema is bumped for the new fields`() {
        // 11 = 界面语言（lang），供 system_server 侧 Toast 跟随 App 语言。
        // 缺省 system，和 10 的行为一致；旧版模块读到只会忽略这个键
        assertEquals(11, Config.SCHEMA)
        val legacy = Config.parse("""{"app":"vpn-autoswitch","schema":8}""")
        assertFalse(legacy!!.closeOnBackground)
        assertTrue(legacy.closeOnBackgroundApps.isEmpty())
        assertEquals(Config.LANGUAGE_SYSTEM, legacy.language)
    }

    @Test
    fun `language survives round trip and rejects unknown values`() {
        assertEquals("en", Config.parse("""{"app":"vpn-autoswitch","schema":11,"lang":"en"}""")!!.language)
        assertEquals("zh", Config.parse("""{"app":"vpn-autoswitch","schema":11,"lang":"zh"}""")!!.language)
        assertEquals(
            Config.LANGUAGE_SYSTEM,
            Config.parse("""{"app":"vpn-autoswitch","schema":11,"lang":"klingon"}""")!!.language,
        )
        assertEquals("en", JSONObject(Config(language = Config.LANGUAGE_EN).toJson()).getString("lang"))
    }

    @Test
    fun `background close whitelist round trips and requires the global master switch`() {
        val original = Config(
            closeOnBackground = true,
            closeOnBackgroundApps = linkedSetOf("com.a"),
        )
        val parsed = Config.parse(original.toJson())
        assertNotNull(parsed)
        assertEquals(setOf("com.a"), parsed!!.closeOnBackgroundApps)
        assertTrue(parsed.closeOnBackgroundOf("com.a"))
        // 未勾选（从未设置过）的应用默认不生效
        assertFalse(parsed.closeOnBackgroundOf("com.b"))
        // 全局总闸关掉后，名单里勾了也不生效
        assertFalse(parsed.copy(closeOnBackground = false).closeOnBackgroundOf("com.a"))
    }

    @Test
    fun `legacy per-app overrides migrate only enabled entries into the whitelist`() {
        val legacy = Config.parse(
            """{"app":"vpn-autoswitch","schema":10,"closeOnBg":true,"closeOnBgOverride":{"com.a":true,"com.b":false,"com.c":"on","com.d":"off"}}"""
        )
        assertNotNull(legacy)
        assertEquals(setOf("com.a", "com.c"), legacy!!.closeOnBackgroundApps)
        assertTrue(legacy.closeOnBackgroundOf("com.a"))
        assertFalse(legacy.closeOnBackgroundOf("com.b"))
    }

    @Test
    fun `background whitelist drops apps that are no longer targets`() {
        val rule = VpnRule(id = "r1", vpnPackage = "vpn.c", targets = linkedSetOf("r.app"))
        val config = Config(
            targets = linkedSetOf("a", "b"),
            rules = listOf(rule),
            closeOnBackgroundApps = linkedSetOf("a", "b", "r.app"),
        )
        // 默认组里移掉 b：只剩 a 和规则组目标
        val (kept, _) = RuleConflicts.keepOn(config, setOf("a"))
        assertEquals(setOf("a", "r.app"), kept.closeOnBackgroundApps)
        // 移入「打开时关闭」也清掉
        val (off, _) = RuleConflicts.keepOff(config, setOf("b"))
        assertEquals(setOf("a", "r.app"), off.closeOnBackgroundApps)
        // 卸载清理带走对应项
        assertEquals(setOf("b", "r.app"), config.withoutPackages(setOf("a")).closeOnBackgroundApps)
        // 直接 prune 时按默认组 + 规则组一起保留
        assertEquals(setOf("a", "b", "r.app"), config.pruneBackgroundApps().closeOnBackgroundApps)
    }

    @Test
    fun `battery fields round trip and clamp threshold`() {
        val original = Config(batteryLowEnabled = true, batteryLowThreshold = 35)
        val parsed = Config.parse(original.toJson())
        assertNotNull(parsed)
        assertTrue(parsed!!.batteryLowEnabled)
        assertEquals(35, parsed.batteryLowThreshold)
        // 越界阈值被夹回合法区间，旧配置缺键时默认关、默认 20
        val clamped = Config.parse(Config(batteryLowThreshold = 999).toJson())
        assertEquals(50, clamped!!.batteryLowThreshold)
        val legacy = Config.parse("""{"app":"vpn-autoswitch","schema":7}""")
        assertFalse(legacy!!.batteryLowEnabled)
        assertEquals(20, legacy.batteryLowThreshold)
    }
}
