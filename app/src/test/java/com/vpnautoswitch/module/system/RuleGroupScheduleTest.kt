package com.vpnautoswitch.module.system

import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.VpnRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

class RuleGroupScheduleTest {

    private val day = VpnRule(
        id = "g1",
        label = "白天办公",
        vpnPackage = "com.example.work",
        targets = setOf("com.example.docs"),
        scheduleEnabled = true,
        scheduleStart = 9 * 60,
        scheduleEnd = 18 * 60,
        scheduleDays = setOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY),
    )

    private val night = VpnRule(
        id = "g2",
        label = "夜间",
        vpnPackage = "com.example.night",
        scheduleEnabled = true,
        scheduleStart = 22 * 60,
        scheduleEnd = 6 * 60,
    )

    private fun cfg(vararg rules: VpnRule) = Config(
        vpnPackage = "com.v2ray.ang",
        targets = setOf("org.mozilla.firefox"),
        rules = rules.toList(),
    )

    @Test
    fun `schedule group hits when inside its window`() {
        val hit = cfg(day).hitGroup(
            RuleProbe(null, false, emptySet(), dayOfWeek = Calendar.MONDAY, minuteOfDay = 10 * 60),
        )
        assertEquals("g1", hit?.rule?.id)
        assertEquals(REASON_SCHEDULE, hit?.reason)
        assertEquals(emptyList<String>(), hit?.matched)
    }

    @Test
    fun `schedule group stays out outside its window or on other days`() {
        val c = cfg(day)
        assertNull(c.hitGroup(RuleProbe(null, false, emptySet(), dayOfWeek = Calendar.MONDAY, minuteOfDay = 8 * 60)))
        assertNull(c.hitGroup(RuleProbe(null, false, emptySet(), dayOfWeek = Calendar.MONDAY, minuteOfDay = 18 * 60)))
        assertNull(c.hitGroup(RuleProbe(null, false, emptySet(), dayOfWeek = Calendar.THURSDAY, minuteOfDay = 10 * 60)))
    }

    @Test
    fun `schedule group is off when not enabled or probe has no time`() {
        val off = day.copy(scheduleEnabled = false)
        assertNull(cfg(off).hitGroup(RuleProbe(null, false, emptySet(), dayOfWeek = Calendar.MONDAY, minuteOfDay = 10 * 60)))
        // dayOfWeek = 0 表示调用方没给时间（例如老测试），不能误判成窗口内
        assertNull(cfg(day).hitGroup(RuleProbe(null, false, emptySet())))
    }

    @Test
    fun `overnight schedule wraps past midnight`() {
        val c = cfg(night)
        assertEquals("g2", c.hitGroup(RuleProbe(null, false, emptySet(), dayOfWeek = Calendar.MONDAY, minuteOfDay = 23 * 60))?.rule?.id)
        assertEquals("g2", c.hitGroup(RuleProbe(null, false, emptySet(), dayOfWeek = Calendar.TUESDAY, minuteOfDay = 3 * 60))?.rule?.id)
        assertNull(c.hitGroup(RuleProbe(null, false, emptySet(), dayOfWeek = Calendar.TUESDAY, minuteOfDay = 12 * 60)))
    }

    @Test
    fun `wifi and app hits take priority over a schedule group listed first`() {
        val wifi = VpnRule(
            id = "g3",
            label = "家里",
            vpnPackage = "com.example.home",
            wifiOn = setOf("HomeWiFi"),
        )
        val app = VpnRule(
            id = "g4",
            label = "团队",
            vpnPackage = "com.example.teams",
            targets = setOf("com.example.chat"),
        )
        val c = cfg(day, wifi, app)
        val byWifi = c.hitGroup(
            RuleProbe(
                ssid = "HomeWiFi",
                isWifi = true,
                aliveTargets = emptySet(),
                dayOfWeek = Calendar.MONDAY,
                minuteOfDay = 10 * 60,
            ),
        )
        assertEquals("g3", byWifi?.rule?.id)
        assertEquals(REASON_WIFI, byWifi?.reason)

        val byApp = c.hitGroup(
            RuleProbe(
                ssid = null,
                isWifi = false,
                aliveTargets = setOf("com.example.chat"),
                foreground = "com.example.chat",
                dayOfWeek = Calendar.MONDAY,
                minuteOfDay = 10 * 60,
            ),
        )
        assertEquals("g4", byApp?.rule?.id)
        assertEquals(REASON_TARGET, byApp?.reason)
    }

    @Test
    fun `earlier schedule group wins when two windows overlap`() {
        val second = night.copy(
            id = "g9",
            scheduleEnabled = true,
            scheduleStart = 0,
            scheduleEnd = 24 * 60 - 1,
            scheduleDays = emptySet(),
        )
        val hit = cfg(day, second).hitGroup(
            RuleProbe(null, false, emptySet(), dayOfWeek = Calendar.MONDAY, minuteOfDay = 10 * 60),
        )
        assertEquals("g1", hit?.rule?.id)
    }
}
