package com.vpnautoswitch.module

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ConfigRuleScheduleTest {

    private fun rule(vararg rules: VpnRule) = Config(
        vpnPackage = "com.v2ray.ang",
        rules = rules.toList(),
    )

    @Test
    fun `group schedule fields survive a json round trip`() {
        val r = VpnRule(
            id = "g1",
            label = "白天",
            vpnPackage = "com.example.work",
            scheduleEnabled = true,
            scheduleStart = 9 * 60 + 15,
            scheduleEnd = 22 * 60,
            scheduleDays = setOf(Calendar.MONDAY, Calendar.WEDNESDAY, Calendar.SUNDAY),
        )
        val cfg = rule(r)
        val back = Config.parse(cfg.toJson())
        val parsed = back?.rules?.firstOrNull()!!
        assertTrue(parsed.scheduleEnabled)
        assertEquals(9 * 60 + 15, parsed.scheduleStart)
        assertEquals(22 * 60, parsed.scheduleEnd)
        assertEquals(setOf(Calendar.MONDAY, Calendar.WEDNESDAY, Calendar.SUNDAY), parsed.scheduleDays)
        assertEquals(14, JSONObject(cfg.toJson()).getInt("schema"))
    }

    @Test
    fun `disabling a schedule keeps its time and weekdays`() {
        val r = VpnRule(
            id = "g1",
            vpnPackage = "com.example.work",
            scheduleEnabled = false,
            scheduleStart = 10 * 60,
            scheduleEnd = 20 * 60,
            scheduleDays = setOf(Calendar.MONDAY, Calendar.FRIDAY),
        )
        val obj = r.toJson()
        // 关闭时也写出字段：只翻转 schedOn，用户填过的时间与星期不会因此丢失
        assertFalse(obj.getBoolean("schedOn"))
        assertEquals(10 * 60, obj.getInt("schedStart"))
        assertEquals(20 * 60, obj.getInt("schedEnd"))
        val back = Config.parse(rule(r).toJson())?.rules?.firstOrNull()!!
        assertFalse(back.scheduleEnabled)
        assertEquals(10 * 60, back.scheduleStart)
        assertEquals(20 * 60, back.scheduleEnd)
        assertEquals(setOf(Calendar.MONDAY, Calendar.FRIDAY), back.scheduleDays)
    }

    @Test
    fun `old rule without schedule fields defaults off`() {
        val o = JSONObject(rule(VpnRule(id = "g1", vpnPackage = "com.example.work")).toJson())
        val r = o.getJSONArray("rules").getJSONObject(0)
        listOf("schedOn", "schedStart", "schedEnd", "schedDays").forEach { r.remove(it) }
        val back = Config.parse(o.toString())?.rules?.firstOrNull()!!
        assertFalse(back.scheduleEnabled)
        assertEquals(9 * 60, back.scheduleStart)
        assertEquals(18 * 60, back.scheduleEnd)
        assertTrue(back.scheduleDays.isEmpty())
    }

    @Test
    fun `invalid minutes and weekdays are clamped or dropped`() {
        val o = JSONObject(rule(VpnRule(id = "g1", vpnPackage = "com.example.work")).toJson())
        val arr = o.getJSONArray("rules")
        val r = arr.getJSONObject(0)
        r.put("schedOn", true)
        r.put("schedStart", -30)
        r.put("schedEnd", 5000)
        r.put("schedDays", JSONArray(listOf(0, 1, 7, 9, -1)))
        val back = Config.parse(o.toString())?.rules?.firstOrNull()!!
        assertTrue(back.scheduleEnabled)
        assertEquals(0, back.scheduleStart)
        assertEquals(1439, back.scheduleEnd)
        assertEquals(setOf(1, 7), back.scheduleDays)
    }
}
