package com.vpnautoswitch.module.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class SchedulePolicyTest {

    private val weekdays = setOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY,
        Calendar.THURSDAY, Calendar.FRIDAY)

    @Test
    fun `simple window covers business hours`() {
        val start = 9 * 60
        val end = 18 * 60
        assertTrue(SchedulePolicy.inWindow(Calendar.MONDAY, 9 * 60, weekdays, start, end))
        assertTrue(SchedulePolicy.inWindow(Calendar.WEDNESDAY, 13 * 60, weekdays, start, end))
        assertFalse(SchedulePolicy.inWindow(Calendar.WEDNESDAY, 8 * 60 + 59, weekdays, start, end))
        // 终点不含
        assertFalse(SchedulePolicy.inWindow(Calendar.WEDNESDAY, 18 * 60, weekdays, start, end))
        // 周末不在允许集合
        assertFalse(SchedulePolicy.inWindow(Calendar.SATURDAY, 13 * 60, weekdays, start, end))
    }

    @Test
    fun `empty days means every day`() {
        val empty = emptySet<Int>()
        // 窗口 10:00–13:20：周六中午在内，9 点在外
        assertTrue(SchedulePolicy.inWindow(Calendar.SATURDAY, 12 * 60, empty, 600, 800))
        assertFalse(SchedulePolicy.inWindow(Calendar.SATURDAY, 9 * 60, empty, 600, 800))
    }

    @Test
    fun `cross midnight window`() {
        // 22:00 → 06:00，跨午夜
        val start = 22 * 60
        val end = 6 * 60
        // 起点当天晚上命中
        assertTrue(SchedulePolicy.inWindow(Calendar.MONDAY, 23 * 60, weekdays, start, end))
        // 终点当天凌晨命中，因为前一天（周一）在工作日集合里
        assertTrue(SchedulePolicy.inWindow(Calendar.TUESDAY, 3 * 60, weekdays, start, end))
        // 白天不命中
        assertFalse(SchedulePolicy.inWindow(Calendar.TUESDAY, 12 * 60, weekdays, start, end))
        // 周日晚上：起点当天周日不在工作日集合，不命中
        assertFalse(SchedulePolicy.inWindow(Calendar.SUNDAY, 23 * 60, weekdays, start, end))
        // 周一凌晨：前一天是周日，不在集合，不命中
        assertFalse(SchedulePolicy.inWindow(Calendar.MONDAY, 3 * 60, weekdays, start, end))
    }

    @Test
    fun `boundary countdown inside and outside`() {
        val start = 9 * 60
        val end = 18 * 60
        // 窗口内：到终点的剩余
        assertEquals(60, SchedulePolicy.minutesToBoundary(Calendar.MONDAY, 17 * 60, weekdays, start, end))
        // 窗口外，当天还没到起点
        assertEquals(30, SchedulePolicy.minutesToBoundary(Calendar.MONDAY, 8 * 60 + 30, weekdays, start, end))
        // 周末：等到下周一起点（周日 12:00 → 周一 9:00 = 21 小时 = 1260 分钟）
        assertEquals(1260, SchedulePolicy.minutesToBoundary(Calendar.SUNDAY, 12 * 60, weekdays, start, end))
    }

    @Test
    fun `cross midnight with restricted weekdays counts the real next boundary`() {
        // 周一 22:00 → 周二 06:00，只开周一
        val mondayOnly = setOf(Calendar.MONDAY)
        val start = 22 * 60
        val end = 6 * 60
        // 周一 21:00 还在窗口外：30 分钟后进入
        assertEquals(60, SchedulePolicy.minutesToBoundary(Calendar.MONDAY, 21 * 60, mondayOnly, start, end))
        // 周一 23:00 在窗口内：到 24:00 跨过午夜仍处于窗口内，终点是周二 06:00（7 小时）
        assertEquals(7 * 60, SchedulePolicy.minutesToBoundary(Calendar.MONDAY, 23 * 60, mondayOnly, start, end))
        // 周二 03:00：还属于周一夜里，3 小时后结束
        assertEquals(3 * 60, SchedulePolicy.minutesToBoundary(Calendar.TUESDAY, 3 * 60, mondayOnly, start, end))
        // 周二 12:00：下一个窗口是下周一 22:00，不是每分钟都触发
        assertEquals(6 * 24 * 60 + 10 * 60, SchedulePolicy.minutesToBoundary(Calendar.TUESDAY, 12 * 60, mondayOnly, start, end))
    }

    @Test
    fun `format and parse round trip`() {
        assertEquals("09:30", SchedulePolicy.format(9 * 60 + 30))
        assertEquals("00:00", SchedulePolicy.format(0))
        assertEquals("23:59", SchedulePolicy.format(1439))
        assertEquals(9 * 60 + 30, SchedulePolicy.parse("9:30"))
        assertNull(SchedulePolicy.parse("25:00"))
        assertNull(SchedulePolicy.parse("bad"))
    }
}
