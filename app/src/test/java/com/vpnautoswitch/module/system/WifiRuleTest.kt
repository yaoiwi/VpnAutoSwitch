package com.vpnautoswitch.module.system

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiRuleTest {

    private val bssid = "AA:BB:CC:DD:EE:FF"

    @Test
    fun `plain entry matches by ssid only`() {
        assertTrue(WifiRule.matches("HomeWiFi", "HomeWiFi", bssid))
        // BSSID 读不到也按名字命中：老配置的行为不能变
        assertTrue(WifiRule.matches("HomeWiFi", "HomeWiFi", null))
        assertFalse(WifiRule.matches("HomeWiFi", "Office", bssid))
        assertFalse(WifiRule.matches("HomeWiFi", null, bssid))
    }

    @Test
    fun `ssid plus bssid needs both`() {
        val entry = "HomeWiFi|$bssid"
        assertTrue(WifiRule.matches(entry, "HomeWiFi", bssid))
        assertFalse(WifiRule.matches(entry, "Office", bssid))
        assertFalse(WifiRule.matches(entry, "HomeWiFi", "11:22:33:44:55:66"))
        // 名字对、BSSID 读不到时不猜
        assertFalse(WifiRule.matches(entry, "HomeWiFi", null))
    }

    @Test
    fun `bssid is case insensitive and tolerates spaces`() {
        assertTrue(WifiRule.matches("HomeWiFi|$bssid", "HomeWiFi", bssid.lowercase()))
        assertTrue(WifiRule.matches("HomeWiFi | $bssid ", "HomeWiFi", " $bssid "))
    }

    @Test
    fun `empty ssid part means any ssid`() {
        assertTrue(WifiRule.matches("|$bssid", "Whatever", bssid))
        assertFalse(WifiRule.matches("|$bssid", "Whatever", null))
    }

    @Test
    fun `empty bssid part falls back to ssid only`() {
        assertTrue(WifiRule.matches("HomeWiFi|", "HomeWiFi", null))
        assertTrue(WifiRule.matches("HomeWiFi|", "HomeWiFi", bssid))
    }

    @Test
    fun `matchesAny needs a current ssid`() {
        assertTrue(WifiRule.matchesAny(listOf("Office", "HomeWiFi|$bssid"), "HomeWiFi", bssid))
        assertFalse(WifiRule.matchesAny(listOf("HomeWiFi|$bssid"), null, bssid))
        assertFalse(WifiRule.matchesAny(emptyList(), "HomeWiFi", bssid))
    }

    @Test
    fun `helpers describe the entry`() {
        assertTrue(WifiRule.hasBssid("HomeWiFi|$bssid"))
        assertFalse(WifiRule.hasBssid("HomeWiFi"))
        assertFalse(WifiRule.hasBssid("HomeWiFi|"))
        assertTrue(WifiRule.ssidPart("HomeWiFi|$bssid") == "HomeWiFi")
        assertTrue(WifiRule.ssidPart("HomeWiFi") == "HomeWiFi")
    }
}
