package com.vpnautoswitch.module.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class PausePolicyTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance(utc).apply {
            set(year, month, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun `state round trips through one setting string`() {
        val manual = PauseState(paused = true, until = 0L)
        assertEquals("1|0", PausePolicy.encode(manual))
        assertEquals(manual, PausePolicy.decode("1|0"))

        val timed = PauseState(paused = true, until = 1_700_000_000_000L)
        assertEquals(timed, PausePolicy.decode(PausePolicy.encode(timed)))
    }

    @Test
    fun `not paused is encoded as a single zero`() {
        val off = PauseState(paused = false, until = 123L)
        assertEquals("0", PausePolicy.encode(off))
        assertEquals(PauseState(false, 0L), PausePolicy.decode("0"))
    }

    @Test
    fun `garbage is rejected so callers can fall back to legacy keys`() {
        assertNull(PausePolicy.decode(null))
        assertNull(PausePolicy.decode(""))
        assertNull(PausePolicy.decode("paused"))
        assertNull(PausePolicy.decode("2|123"))
        assertNull(PausePolicy.decode("1|abc"))
        assertNull(PausePolicy.decode("1|-5"))
        assertNull(PausePolicy.decode("1|12|34"))
    }

    @Test
    fun `only a timed pause can expire`() {
        val now = 10_000L
        assertTrue(PausePolicy.isExpired(PauseState(true, now), now))
        assertTrue(PausePolicy.isExpired(PauseState(true, now - 1), now))
        assertFalse(PausePolicy.isExpired(PauseState(true, now + 1), now))
        // 手动暂停没有到期时刻，永远不算过期
        assertFalse(PausePolicy.isExpired(PauseState(true, 0L), now))
        assertFalse(PausePolicy.isExpired(PauseState(false, 0L), now))
    }

    @Test
    fun `remaining minutes round up and never go negative`() {
        val now = 1_000_000L
        assertEquals(0, PausePolicy.remainingMinutes(0L, now))
        assertEquals(0, PausePolicy.remainingMinutes(now - 5_000L, now))
        assertEquals(0, PausePolicy.remainingMinutes(now, now))
        assertEquals(1, PausePolicy.remainingMinutes(now + 1L, now))
        assertEquals(1, PausePolicy.remainingMinutes(now + 60_000L, now))
        assertEquals(2, PausePolicy.remainingMinutes(now + 60_001L, now))
    }

    @Test
    fun `next hour is today when still ahead and tomorrow once passed`() {
        // 2026-01-01 06:30 UTC → 当天 7:00 还有 30 分钟
        assertEquals(30, PausePolicy.minutesUntilHour(at(2026, Calendar.JANUARY, 1, 6, 30), 7, utc))
        // 07:30 → 已经过了 7 点，算到次日 7:00：23 小时 30 分
        assertEquals(23 * 60 + 30, PausePolicy.minutesUntilHour(at(2026, Calendar.JANUARY, 1, 7, 30), 7, utc))
        // 6:59:30 → 向上取整 1 分钟，不会是 0
        val almost = at(2026, Calendar.JANUARY, 1, 6, 59) + 30_000L
        assertEquals(1, PausePolicy.minutesUntilHour(almost, 7, utc))
    }

    @Test
    fun `before hour tells the two morning labels apart`() {
        assertTrue(PausePolicy.beforeHour(at(2026, Calendar.JANUARY, 1, 6, 30), 7, utc))
        assertFalse(PausePolicy.beforeHour(at(2026, Calendar.JANUARY, 1, 7, 0), 7, utc))
        assertFalse(PausePolicy.beforeHour(at(2026, Calendar.JANUARY, 1, 23, 0), 7, utc))
    }
}
