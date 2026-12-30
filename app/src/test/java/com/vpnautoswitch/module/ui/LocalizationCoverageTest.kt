package com.vpnautoswitch.module.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Field

/**
 * 翻译字典的完整性守卫。
 *
 * 界面文案以中文原文为 key，改一个标点就可能静默回退成中文。这里直接扫源码里的
 * `L("…")` / `Lf("…")`，保证每个键都有英文；同时守住「英文译文里不能再有中文」
 * 与两张字典的键不重叠。
 */
class LocalizationCoverageTest {

    private fun enDictionary(): Map<String, String> {
        val field: Field = L10n::class.java.getDeclaredField("EN")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return field.get(null) as Map<String, String>
    }

    private fun diagDictionary(): Map<String, String> = DIAG_EN

    private fun uiSourceDir(): File {
        val candidates = listOf(
            File("src/main/java/com/vpnautoswitch/module/ui"),
            File("app/src/main/java/com/vpnautoswitch/module/ui"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("找不到界面源码目录，当前目录：${File(".").absolutePath}")
    }

    /** 把 Kotlin 字符串字面量里的转义还原成运行时真正的 key */
    private fun unescape(raw: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (val n = raw[i + 1]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    '"' -> sb.append('"')
                    '\'' -> sb.append('\'')
                    '\\' -> sb.append('\\')
                    '$' -> sb.append('$')
                    else -> sb.append('\\').append(n)
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private val callRegex = Regex("""\b(?:L|Lf)\(\s*"((?:[^"\\]|\\.)*)"""")

    @Test
    fun `every literal key used by L or Lf has an english translation`() {
        val en = enDictionary()
        val diag = diagDictionary()
        val missing = sortedSetOf<String>()
        val files = uiSourceDir().walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filterNot { it.name == "L10n.kt" || it.name == "DiagnosticsL10n.kt" }
        var scanned = 0
        for (file in files) {
            val text = file.readText()
            callRegex.findAll(text).forEach { m ->
                val key = unescape(m.groupValues[1])
                if (key.isNotEmpty()) {
                    scanned++
                    if (key !in en && key !in diag) missing += "${file.name}: $key"
                }
            }
        }
        assertTrue("没有扫到任何 L()/Lf() 调用，扫描路径可能不对", scanned > 100)
        assertEquals("这些文案没有英文翻译：\n" + missing.joinToString("\n"), 0, missing.size)
    }

    @Test
    fun `english values contain no leftover chinese and dictionaries do not overlap`() {
        val en = enDictionary()
        val diag = diagDictionary()
        val cjk = Regex("[\\u4e00-\\u9fff]")
        val allowed = setOf("简体中文")
        val bad = (en + diag).filter { (_, value) -> cjk.containsMatchIn(value) && value !in allowed }
        assertTrue("英文译文里还残留中文：$bad", bad.isEmpty())
        val overlap = en.keys intersect diag.keys
        assertTrue("两张字典有重复键：$overlap", overlap.isEmpty())
        assertFalse(en.isEmpty())
        assertFalse(diag.isEmpty())
    }

    @Test
    fun `every settings search section title has an english translation`() {
        L10n.selectForTest(L10n.LANG_EN)
        try {
            for (section in SettingsSearch.sections) {
                assertNotEquals(
                    "设置分组「${section.title}」缺英文翻译",
                    section.title,
                    L10n.text(section.title),
                )
                assertTrue(
                    "设置分组「${section.title}」没有英文关键词",
                    section.keywords.any { keyword -> keyword.all { it.code < 128 } },
                )
            }
        } finally {
            L10n.selectForTest(L10n.LANG_SYSTEM)
        }
    }
}
