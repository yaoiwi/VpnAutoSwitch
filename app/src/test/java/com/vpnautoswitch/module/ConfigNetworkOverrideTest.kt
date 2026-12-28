package com.vpnautoswitch.module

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
        // 10 = 单应用「退出后自动断开」覆盖（closeOnBgOverride）。缺省空，和 9 完全一样；
        // 旧版模块读到只会忽略这个对象，行为不变
        assertEquals(10, Config.SCHEMA)
        val legacy = Config.parse("""{"app":"vpn-autoswitch","schema":8}""")
        assertFalse(legacy!!.closeOnBackground)
        assertTrue(legacy.closeOnBackgroundOverride.isEmpty())
    }

    @Test
    fun `background close overrides round trip and fall back to global`() {
        val original = Config(
            closeOnBackground = false,
            closeOnBackgroundOverride = mapOf("com.a" to true, "com.b" to false),
        )
        val parsed = Config.parse(original.toJson())
        assertNotNull(parsed)
        assertEquals(mapOf("com.a" to true, "com.b" to false), parsed!!.closeOnBackgroundOverride)
        assertTrue(parsed.closeOnBackgroundOf("com.a"))
        assertFalse(parsed.closeOnBackgroundOf("com.b"))
        // 没单独设过的应用跟随全局
        assertFalse(parsed.closeOnBackgroundOf("com.c"))
        assertTrue(parsed.copy(closeOnBackground = true).closeOnBackgroundOf("com.c"))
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
