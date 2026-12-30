package com.vpnautoswitch.module.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalizationTest {

    @After
    fun restore() {
        L10n.selectForTest(L10n.LANG_SYSTEM)
    }

    @Test
    fun `chinese mode keeps original text and falls back for unknown keys`() {
        L10n.selectForTest(L10n.LANG_ZH)
        assertFalse(L10n.usesEnglish())
        assertEquals("关于", L("关于"))
        assertEquals("没有译文的词条", L("没有译文的词条"))
    }

    @Test
    fun `english mode translates known keys and falls back to chinese`() {
        L10n.selectForTest(L10n.LANG_EN)
        assertTrue(L10n.usesEnglish())
        assertEquals("About", L("关于"))
        assertEquals("Settings", L("设置"))
        assertEquals("没有译文的词条", L("没有译文的词条"))
        // 已经翻成英文的内容再传一次不应被再次替换
        assertEquals("About", L("About"))
    }

    @Test
    fun `templates keep placeholders in both languages`() {
        L10n.selectForTest(L10n.LANG_ZH)
        assertEquals("3 个应用", Lf("%s 个应用", 3))
        assertEquals("电量 ≤ 20% 且未充电时断开，回升或充电后恢复", Lf("电量 ≤ %s%% 且未充电时断开，回升或充电后恢复", 20))

        L10n.selectForTest(L10n.LANG_EN)
        assertEquals("3 apps", Lf("%s 个应用", 3))
        assertEquals(
            "Disconnect when battery ≤ 20% and not charging; restore when it rises or starts charging",
            Lf("电量 ≤ %s%% 且未充电时断开，回升或充电后恢复", 20),
        )
    }

    @Test
    fun `language aware helpers cover module toasts and notifications`() {
        assertEquals("VPN connected", L10n.textFor(L10n.LANG_EN, "VPN 已开启"))
        assertEquals("VPN disconnected", L10n.textFor(L10n.LANG_EN, "VPN 已关闭"))
        assertEquals("VPN 已开启", L10n.textFor(L10n.LANG_ZH, "VPN 已开启"))
        assertEquals("Switching to Home", L10n.formatFor(L10n.LANG_EN, "正在切换到%s", "Home"))
        assertEquals("Pause automation", L10n.textFor(L10n.LANG_EN, "暂停联动"))
        assertEquals("Resume automation", L10n.textFor(L10n.LANG_EN, "恢复联动"))
        assertEquals("Status", L10n.textFor(L10n.LANG_EN, "运行状态"))
        assertEquals("VpnAutoSwitch", L10n.textFor(L10n.LANG_EN, "VPN 自动开关"))
        assertEquals("Module not running", L10n.textFor(L10n.LANG_EN, "模块未运行"))
        assertEquals("Paused", L10n.textFor(L10n.LANG_EN, "已暂停"))
        assertEquals("Running", L10n.textFor(L10n.LANG_EN, "运行中"))
        assertEquals("Standby", L10n.textFor(L10n.LANG_EN, "待命中"))
        // system 按当前进程（模块侧是系统）的 Locale 判断
        val old = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.US)
            assertTrue(L10n.englishFor(L10n.LANG_SYSTEM))
            assertEquals("VPN connected", L10n.textFor(L10n.LANG_SYSTEM, "VPN 已开启"))
            java.util.Locale.setDefault(java.util.Locale.SIMPLIFIED_CHINESE)
            assertFalse(L10n.englishFor(L10n.LANG_SYSTEM))
            assertEquals("VPN 已开启", L10n.textFor(L10n.LANG_SYSTEM, "VPN 已开启"))
        } finally {
            java.util.Locale.setDefault(old)
        }
    }

    @Test
    fun `settings search matches english keywords and keeps chinese section ids`() {
        L10n.selectForTest(L10n.LANG_EN)
        val hits = SettingsSearch.matchedTitles("battery")
        assertTrue("battery -> $hits", hits != null && "网络条件" in hits)
        val bg = SettingsSearch.matchedTitles("experimental")
        assertTrue("experimental -> $bg", bg != null && "退出后自动断开" in bg)
        val adv = SettingsSearch.matchedTitles("lockdown")
        assertTrue("lockdown -> $adv", adv != null && "高级" in adv)
        assertEquals(null, SettingsSearch.matchedTitles("  "))
    }
}
