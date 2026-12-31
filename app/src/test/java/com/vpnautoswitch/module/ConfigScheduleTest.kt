package com.vpnautoswitch.module

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ConfigScheduleTest {

    @Test
    fun `schedule survives a json round trip`() {
        val cfg = Config(
            vpnPackage = "com.v2ray.ang",
            scheduleEnabled = true,
            scheduleStart = 9 * 60 + 30,
            scheduleEnd = 18 * 60,
            scheduleDays = setOf(Calendar.MONDAY, Calendar.WEDNESDAY, Calendar.FRIDAY),
            scheduleOffOutside = true,
        )
        val back = Config.parse(cfg.toJson())
        assertTrue(back?.scheduleEnabled == true)
        assertEquals(9 * 60 + 30, back?.scheduleStart)
        assertEquals(18 * 60, back?.scheduleEnd)
        assertEquals(setOf(Calendar.MONDAY, Calendar.WEDNESDAY, Calendar.FRIDAY), back?.scheduleDays)
        assertTrue(back?.scheduleOffOutside == true)
        assertEquals(13, JSONObject(cfg.toJson()).getInt("schema"))
    }

    @Test
    fun `old config defaults schedule off`() {
        // 没有 sched 键的老配置：时段功能必须是关的，行为不变
        val o = JSONObject(Config(vpnPackage = "com.v2ray.ang").toJson())
        listOf("schedOn", "schedStart", "schedEnd", "schedDays", "schedOffOutside").forEach {
            o.remove(it)
        }
        val back = Config.parse(o.toString())
        assertFalse(back?.scheduleEnabled == true)
        assertFalse(back?.scheduleOffOutside == true)
        assertTrue(back?.scheduleDays?.isEmpty() == true)
    }

    @Test
    fun `illegal weekdays are dropped`() {
        val o = JSONObject(Config().toJson())
        o.put("schedDays", org.json.JSONArray(listOf(1, 7, 0, 9, -1)))
        val back = Config.parse(o.toString())
        assertEquals(setOf(1, 7), back?.scheduleDays)
    }
}
