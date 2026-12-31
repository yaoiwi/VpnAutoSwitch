package com.vpnautoswitch.module.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryPolicyTest {

    @Test
    fun `enters low battery at or below threshold when unplugged`() {
        assertTrue(BatteryPolicy.isLow(true, 20, false, 20, wasLow = false))
        assertTrue(BatteryPolicy.isLow(true, 15, false, 20, wasLow = false))
        assertFalse(BatteryPolicy.isLow(true, 21, false, 20, wasLow = false))
    }

    @Test
    fun `hysteresis keeps low until level recovers past threshold plus margin`() {
        val t = 20
        // 已经被压制：21~25 仍算低电量，不会刚回一格就放开
        assertTrue(BatteryPolicy.isLow(true, 21, false, t, wasLow = true))
        assertTrue(BatteryPolicy.isLow(true, 25, false, t, wasLow = true))
        // 到 26（阈值 + 5）才解除
        assertFalse(BatteryPolicy.isLow(true, 26, false, t, wasLow = true))
        // 没有被压制时，21 不该进入
        assertFalse(BatteryPolicy.isLow(true, 21, false, t, wasLow = false))
    }

    @Test
    fun `charging always clears low battery`() {
        // 哪怕只剩 5%，插着电就照常用 VPN
        assertFalse(BatteryPolicy.isLow(true, 5, true, 20, wasLow = true))
        assertFalse(BatteryPolicy.isLow(true, 5, true, 20, wasLow = false))
    }

    @Test
    fun `disabled or unreadable level never triggers`() {
        assertFalse(BatteryPolicy.isLow(false, 5, false, 20, wasLow = false))
        assertFalse(BatteryPolicy.isLow(true, -1, false, 20, wasLow = false))
        assertFalse(BatteryPolicy.isLow(true, 101, false, 20, wasLow = false))
    }

    @Test
    fun `percent converts level and scale with guards`() {
        assertEquals(50, BatteryPolicy.percent(50, 100))
        assertEquals(33, BatteryPolicy.percent(1, 3))
        assertEquals(100, BatteryPolicy.percent(120, 100))
        assertEquals(-1, BatteryPolicy.percent(-1, 100))
        assertEquals(-1, BatteryPolicy.percent(50, 0))
    }

    @Test
    fun `charging detection accepts plugged or charging status`() {
        // status 常量值用占位整数，判定只看「等不等于传入的充电/满电常量」
        assertTrue(BatteryPolicy.isCharging(1, 0, 2, 5))
        assertTrue(BatteryPolicy.isCharging(0, 2, 2, 5))
        assertTrue(BatteryPolicy.isCharging(0, 5, 2, 5))
        assertFalse(BatteryPolicy.isCharging(0, 3, 2, 5))
    }

    @Test
    fun `charge only blocks only when enabled, known and unplugged`() {
        assertTrue(BatteryPolicy.isChargeOnlyBlocked(true, true, false))
        assertFalse(BatteryPolicy.isChargeOnlyBlocked(true, true, true))
        assertFalse(BatteryPolicy.isChargeOnlyBlocked(false, true, false))
        // 读不到电量时不压制，避免刚开机误挡
        assertFalse(BatteryPolicy.isChargeOnlyBlocked(true, false, false))
    }
}
