package com.vpnautoswitch.module.ui

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppChangelogTest {

    @After
    fun restore() {
        L10n.selectForTest(L10n.LANG_SYSTEM)
    }

    @Test
    fun `entries never contain a literal backslash n`() {
        // 旧版把换行写成了两个字符（反斜杠 + n），界面直接显示出来；
        // 现在条目文本里不允许再出现这种转义残留
        AppChangelog.entries.forEach { entry ->
            assertFalse("${entry.version} zh", entry.zh.contains("\\n"))
            assertFalse("${entry.version} en", entry.en.contains("\\n"))
        }
    }

    @Test
    fun `entries are non-empty and contain their version`() {
        AppChangelog.entries.forEach { entry ->
            assertTrue("${entry.version} zh empty", entry.zh.isNotBlank())
            assertTrue("${entry.version} en empty", entry.en.isNotBlank())
            assertTrue(entry.zh.contains(entry.version))
            assertTrue(entry.en.contains(entry.version))
        }
    }

    @Test
    fun `recent joins entries with real newlines and follows the language`() {
        L10n.selectForTest(L10n.LANG_ZH)
        val zh = AppChangelog.recent(3)
        val zhLines = zh.lines()
        assertTrue(zhLines.size == 3)
        assertTrue(zhLines[0].startsWith("2027新年快乐！"))
        assertTrue(zhLines[0].contains("2.2.7："))
        assertTrue(zhLines[1].startsWith("2.2.6"))
        assertTrue(zhLines[2].startsWith("2.2.5"))

        L10n.selectForTest(L10n.LANG_EN)
        val en = AppChangelog.recent(3)
        val enLines = en.lines()
        assertTrue(enLines.size == 3)
        assertTrue(enLines[0].startsWith("Happy New Year 2027!"))
        assertTrue(enLines[0].contains("2.2.7:"))
        assertTrue(enLines[1].startsWith("2.2.6:"))
        assertTrue(enLines[2].startsWith("2.2.5:"))
        assertFalse(en.contains("\\n"))
        // 中英文条目不同源，切换语言后不应还是中文
        assertFalse(en == zh)
    }

    @Test
    fun `latest entry is 2_2_7`() {
        assertTrue(AppChangelog.entries.first().version == "2.2.7")
    }
}
