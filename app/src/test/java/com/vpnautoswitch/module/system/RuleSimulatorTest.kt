package com.vpnautoswitch.module.system

import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.VpnRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class RuleSimulatorTest {

    private val group = VpnRule(
        id = "g1",
        label = "办公",
        vpnPackage = "com.example.work",
        targets = setOf("com.example.docs"),
    )

    private val base = Config(
        vpnPackage = "com.v2ray.ang",
        targets = setOf("org.mozilla.firefox"),
        rules = listOf(group),
        batteryLowEnabled = true,
        batteryLowThreshold = 15,
    )

    @Test
    fun `disabled module stops at the first gate`() {
        val out = RuleSimulator.simulate(base.copy(enabled = false), SimInput())
        assertEquals("disabled", out.rule)
        assertEquals(listOf(SimGate.DISABLED), out.steps.map { it.gate })
    }

    @Test
    fun `paused stops after enabled`() {
        val out = RuleSimulator.simulate(base, SimInput(paused = true))
        assertEquals("paused", out.rule)
        assertEquals(listOf(SimGate.ENABLED, SimGate.PAUSED), out.steps.map { it.gate })
    }

    @Test
    fun `target app in foreground selects its group`() {
        val out = RuleSimulator.simulate(
            base,
            SimInput(foreground = "com.example.docs", alive = setOf("com.example.docs")),
        )
        assertEquals("target", out.rule)
        assertEquals(SimGate.TARGET, out.steps.last().gate)
        assertTrue(out.detail.contains("办公"))
    }

    @Test
    fun `default group app still counts as target`() {
        val out = RuleSimulator.simulate(base, SimInput(foreground = "org.mozilla.firefox"))
        assertEquals("target", out.rule)
        assertEquals(SimGate.TARGET, out.steps.last().gate)
    }

    @Test
    fun `unrelated foreground app stays idle`() {
        // 不在任何目标清单里的应用打开着，不能算「目标应用命中」
        val out = RuleSimulator.simulate(
            base,
            SimInput(foreground = "com.example.unrelated", alive = setOf("com.example.unrelated")),
        )
        assertEquals("idle", out.rule)
        assertEquals(SimGate.IDLE, out.steps.last().gate)
    }

    @Test
    fun `charge only blocks while unplugged`() {
        val cfg = base.copy(chargeOnly = true)
        val unplugged = RuleSimulator.simulate(cfg, SimInput(charging = false, foreground = "com.example.docs"))
        assertEquals("chargeOnly", unplugged.rule)
        assertEquals(SimGate.CHARGE_ONLY, unplugged.steps.last().gate)

        val plugged = RuleSimulator.simulate(cfg, SimInput(charging = true, foreground = "com.example.docs"))
        assertEquals("target", plugged.rule)
    }

    @Test
    fun `low battery blocks before charge only`() {
        val cfg = base.copy(chargeOnly = true)
        val out = RuleSimulator.simulate(cfg, SimInput(charging = false, batteryLevel = 10, foreground = "com.example.docs"))
        assertEquals("batteryLow", out.rule)
        assertEquals(SimGate.LOW_BATTERY, out.steps.last().gate)
    }

    @Test
    fun `wifi on rule triggers without a target app`() {
        val cfg = base.copy(wifiOn = setOf("HomeWiFi"))
        val out = RuleSimulator.simulate(cfg, SimInput(ssid = "HomeWiFi", transport = 1))
        assertEquals("wifiOn", out.rule)
        assertEquals(SimGate.WIFI_ON, out.steps.last().gate)
    }

    @Test
    fun `wifi off rule blocks connection`() {
        val cfg = base.copy(wifiOff = setOf("OfficeWiFi"))
        val out = RuleSimulator.simulate(
            cfg,
            SimInput(ssid = "OfficeWiFi", transport = 1, foreground = "com.example.docs"),
        )
        assertEquals("wifiOff", out.rule)
        assertEquals(SimGate.WIFI_OFF, out.steps.last().gate)
    }

    @Test
    fun `group schedule window picks the group`() {
        val timed = group.copy(
            scheduleEnabled = true,
            scheduleStart = 9 * 60,
            scheduleEnd = 18 * 60,
            scheduleDays = setOf(Calendar.MONDAY),
        )
        val out = RuleSimulator.simulate(
            base.copy(rules = listOf(timed)),
            SimInput(dayOfWeek = Calendar.MONDAY, minuteOfDay = 10 * 60),
        )
        assertEquals("groupSchedule", out.rule)
        assertEquals(SimGate.GROUP_SCHEDULE, out.steps.last().gate)
        assertEquals("办公", out.steps.last().arg)
    }

    @Test
    fun `network gate rejects disabled network type`() {
        val cfg = base.copy(allowMobile = false)
        val out = RuleSimulator.simulate(
            cfg,
            SimInput(transport = 2, foreground = "com.example.docs", alive = setOf("com.example.docs")),
        )
        assertEquals("networkDisabled", out.rule)
        assertEquals(SimGate.NETWORK_DISABLED, out.steps.last().gate)
    }

    @Test
    fun `manual off blocks and otherwise idle when nothing triggers`() {
        val off = RuleSimulator.simulate(base, SimInput(foreground = "com.example.docs", userOff = true))
        assertEquals("userOff", off.rule)
        assertEquals(SimGate.MANUAL_OFF, off.steps.last().gate)

        val idle = RuleSimulator.simulate(base, SimInput())
        assertEquals("idle", idle.rule)
        assertEquals(SimGate.IDLE, idle.steps.last().gate)
    }

    @Test
    fun `scheduleOffOutside blocks before target apps`() {
        val cfg = base.copy(
            scheduleEnabled = true,
            scheduleOffOutside = true,
            scheduleStart = 9 * 60,
            scheduleEnd = 18 * 60,
        )
        val out = RuleSimulator.simulate(cfg, SimInput(foreground = "com.example.docs", minuteOfDay = 20 * 60))
        assertEquals("scheduleOff", out.rule)
        assertEquals(SimGate.SCHEDULE_OUTSIDE, out.steps.last().gate)
    }

    @Test
    fun `forced group uses global network gate like the engine idle trigger`() {
        // 手动指定的组在引擎里算「无目标也该开」的环境触发，网络闸门只看全局类型开关；
        // 判定链必须同口径，不能让组里应用的「仅移动数据」覆盖把强制组判成 networkDisabled
        val cfg = base.copy(
            networkOverride = mapOf("com.example.docs" to Config.NET_MOBILE),
        )
        val facts = DecisionFacts(
            transport = 1,
            ssidDisplay = null,
            paused = false,
            wifiSuppressed = false,
            batteryLow = false,
            batteryLevel = 80,
            chargeOnlyBlocked = false,
            scheduleEnabled = false,
            scheduleOffOutside = false,
            inWindow = false,
            offAppForeground = null,
            probe = RuleProbe(
                ssid = null,
                isWifi = true,
                aliveTargets = setOf("com.example.docs"),
                foreground = "com.example.docs",
            ),
            forcedRule = group,
        )
        val out = RuleDecisionEngine.decide(cfg, facts)
        assertEquals("target", out.rule)
        assertEquals(SimGate.TARGET, out.steps.last().gate)

        // 全局禁用 Wi-Fi 时仍然要挡住
        val globalOff = RuleDecisionEngine.decide(cfg.copy(allowWifi = false), facts)
        assertEquals("networkDisabled", globalOff.rule)
        assertEquals(SimGate.NETWORK_DISABLED, globalOff.steps.last().gate)
    }
}
