package com.vpnautoswitch.module.ui

import com.vpnautoswitch.module.VpnRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleGroupImportTest {

    @After
    fun resetLanguage() {
        L10n.selectForTest(L10n.LANG_SYSTEM)
    }

    @Test
    fun `chinese export text parses back into a new rule`() {
        L10n.selectForTest(L10n.LANG_ZH)
        val original = VpnRule(
            id = "g1",
            label = "科学上网",
            vpnPackage = "com.github.metacubex.clash.meta",
            targets = setOf("com.android.chrome", "com.google.android.youtube"),
            wifiOn = setOf("HomeWiFi"),
        )
        val text = ruleGroupExportText(original) { it }
        val parsed = parseRuleGroupExport(text)!!
        assertNotEquals(original.id, parsed.id)
        assertEquals("科学上网", parsed.label)
        assertEquals(original.vpnPackage, parsed.vpnPackage)
        assertEquals(original.targets, parsed.targets)
        assertEquals(original.wifiOn, parsed.wifiOn)
        assertTrue(parsed.enabled)
        assertFalse(parsed.scheduleEnabled)
    }

    @Test
    fun `english export text parses too`() {
        L10n.selectForTest(L10n.LANG_EN)
        val original = VpnRule(
            id = "g2",
            label = "NAS",
            enabled = false,
            vpnPackage = "com.tailscale.ipn",
            targets = setOf("com.synology.dsfile"),
            wifiOn = setOf("HomeWiFi", "HomeWiFi|AA:BB:CC:DD:EE:FF"),
        )
        val text = ruleGroupExportText(original) { "Tailscale" }
        // 英文导出用英文逗号分隔多个 Wi-Fi，不再混用中文顿号
        assertTrue(text.contains("Wi-Fi condition: HomeWiFi, HomeWiFi|AA:BB:CC:DD:EE:FF"))
        val parsed = parseRuleGroupExport(text)!!
        assertEquals("NAS", parsed.label)
        assertFalse(parsed.enabled)
        assertEquals("com.tailscale.ipn", parsed.vpnPackage)
        assertEquals(original.targets, parsed.targets)
        assertEquals(original.wifiOn, parsed.wifiOn)
    }

    @Test
    fun `unrestricted wifi marker is not stored as a network name`() {
        L10n.selectForTest(L10n.LANG_ZH)
        val original = VpnRule(id = "g3", label = "默认", vpnPackage = "com.v2ray.ang")
        val parsed = parseRuleGroupExport(ruleGroupExportText(original) { it })!!
        assertTrue(parsed.wifiOn.isEmpty())
        assertTrue(parsed.targets.isEmpty())
    }

    @Test
    fun `schedule survives a chinese export round trip`() {
        L10n.selectForTest(L10n.LANG_ZH)
        val original = VpnRule(
            id = "g4",
            label = "办公",
            vpnPackage = "com.example.work",
            scheduleEnabled = true,
            scheduleStart = 9 * 60,
            scheduleEnd = 18 * 60,
            scheduleDays = setOf(java.util.Calendar.MONDAY, java.util.Calendar.WEDNESDAY),
        )
        val parsed = parseRuleGroupExport(ruleGroupExportText(original) { it })!!
        assertTrue(parsed.scheduleEnabled)
        assertEquals(9 * 60, parsed.scheduleStart)
        assertEquals(18 * 60, parsed.scheduleEnd)
        assertEquals(setOf(java.util.Calendar.MONDAY, java.util.Calendar.WEDNESDAY), parsed.scheduleDays)
    }

    @Test
    fun `schedule survives an english export round trip and overnight windows`() {
        L10n.selectForTest(L10n.LANG_EN)
        val original = VpnRule(
            id = "g5",
            label = "Night",
            vpnPackage = "com.example.night",
            scheduleEnabled = true,
            scheduleStart = 22 * 60,
            scheduleEnd = 6 * 60,
            scheduleDays = emptySet(),
        )
        val text = ruleGroupExportText(original) { it }
        val parsed = parseRuleGroupExport(text)!!
        assertTrue(parsed.scheduleEnabled)
        assertEquals(22 * 60, parsed.scheduleStart)
        assertEquals(6 * 60, parsed.scheduleEnd)
        assertTrue(parsed.scheduleDays.isEmpty())
    }

    @Test
    fun `export without a schedule leaves schedule off`() {
        L10n.selectForTest(L10n.LANG_ZH)
        val original = VpnRule(id = "g6", label = "Plain", vpnPackage = "com.example.vpn")
        val parsed = parseRuleGroupExport(ruleGroupExportText(original) { it })!!
        assertFalse(parsed.scheduleEnabled)
    }

    @Test
    fun `unset client placeholder is rejected`() {
        val text = """
            VpnAutoSwitch 规则组导出
            组名：空客户端
            客户端：未选择
            状态：启用
            Wi-Fi 条件：不限
        """.trimIndent()
        assertNull(parseRuleGroupExport(text))
        assertNull(
            parseRuleGroupExport(
                """
                VpnAutoSwitch rule group export
                Group: No client
                Client: None
                State: enabled
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `text without a client package is rejected`() {
        val text = """
            VpnAutoSwitch 规则组导出
            组名：没有客户端
            状态：启用
            Wi-Fi 条件：不限
            目标应用（1 个）：
            - Chrome (com.android.chrome)

        """.trimIndent()
        assertNull(parseRuleGroupExport(text))
    }

    @Test
    fun `unrelated text and empty input are rejected`() {
        assertNull(parseRuleGroupExport(""))
        assertNull(parseRuleGroupExport("hello world"))
        assertNull(parseRuleGroupExport("组名：只有名字"))
    }

    @Test
    fun `target line without parentheses still falls back to package name`() {
        val text = """
            VpnAutoSwitch rule group export
            Group: Fallback
            Client: com.example.vpn
            State: enabled
            Wi-Fi condition: Any
            Target apps (1):
            - com.example.app
        """.trimIndent()
        val parsed = parseRuleGroupExport(text)!!
        assertEquals(setOf("com.example.app"), parsed.targets)
        assertTrue(parsed.wifiOn.isEmpty())
    }
}
