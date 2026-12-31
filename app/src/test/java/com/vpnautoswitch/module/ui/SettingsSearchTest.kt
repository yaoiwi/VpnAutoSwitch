package com.vpnautoswitch.module.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {

    @Test
    fun `blank query means no filtering`() {
        assertNull(SettingsSearch.matchedTitles(""))
        assertNull(SettingsSearch.matchedTitles("   "))
    }

    @Test
    fun `matches section title`() {
        assertEquals(setOf("外观"), SettingsSearch.matchedTitles("外观"))
    }

    @Test
    fun `matches keywords inside a section`() {
        assertTrue(SettingsSearch.matchedTitles("wifi")!!.contains("网络条件"))
        assertTrue(SettingsSearch.matchedTitles("深色")!!.contains("外观"))
        assertTrue(SettingsSearch.matchedTitles("锁定")!!.contains("高级"))
        assertTrue(SettingsSearch.matchedTitles("导出")!!.contains("备份与恢复"))
        assertTrue(SettingsSearch.matchedTitles("日志")!!.contains("诊断"))
    }

    @Test
    fun `dismiss timing is searchable by the words users use`() {
        // 三档断开口径藏在「高级」里，用户不会知道分组名，得按自己的说法搜到
        assertTrue(SettingsSearch.matchedTitles("全部退出")!!.contains("高级"))
        assertTrue(SettingsSearch.matchedTitles("划掉")!!.contains("高级"))
        assertTrue(SettingsSearch.matchedTitles("任意")!!.contains("高级"))
    }

    @Test
    fun `diagnostics section answers both old names`() {
        // 自检和运行日志合并成「诊断」后，用户按旧叫法搜也得能找回来
        assertTrue(SettingsSearch.matchedTitles("自检")!!.contains("诊断"))
        assertTrue(SettingsSearch.matchedTitles("状态诊断")!!.contains("诊断"))
        assertTrue(SettingsSearch.matchedTitles("运行日志")!!.contains("诊断"))
        assertTrue(SettingsSearch.matchedTitles("异常")!!.contains("诊断"))
    }

    @Test
    fun `hide launcher icon setting is searchable`() {
        assertTrue(SettingsSearch.matchedTitles("图标")!!.contains("外观"))
        assertTrue(SettingsSearch.matchedTitles("桌面")!!.contains("外观"))
        assertTrue(SettingsSearch.matchedTitles("launcher")!!.contains("外观"))
    }

    @Test
    fun `wifi leave switches are searchable by the words on the dialog`() {
        // 「离开时断开 / 离开后自动开」在网络条件组里，用户只会按弹窗上的词搜
        assertTrue(SettingsSearch.matchedTitles("离开")!!.contains("网络条件"))
        assertTrue(SettingsSearch.matchedTitles("指定")!!.contains("网络条件"))
    }

    @Test
    fun `screen off timing is searchable by the words users say`() {
        // 「锁屏后断开」「划掉后何时断开」：用户说的是锁屏 / 息屏 / 等待，不是「锁定」
        assertTrue(SettingsSearch.matchedTitles("锁屏")!!.contains("高级"))
        assertTrue(SettingsSearch.matchedTitles("息屏")!!.contains("高级"))
        assertTrue(SettingsSearch.matchedTitles("等待")!!.contains("高级"))
        assertTrue(SettingsSearch.matchedTitles("延迟")!!.contains("高级"))
    }

    @Test
    fun `matching ignores case and spaces`() {
        assertEquals(
            SettingsSearch.matchedTitles("WIFI"),
            SettingsSearch.matchedTitles(" wifi "),
        )
    }

    @Test
    fun `unknown query returns empty set`() {
        val result = SettingsSearch.matchedTitles("zzzz")
        assertEquals(emptySet<String>(), result)
    }

    @Test
    fun `background disconnect search lands on its own section`() {
        // 退出后自动断开从「高级」独立成类后，搜索不能还指向旧地方
        listOf("退出", "切后台", "小窗", "分屏", "画中画", "实验").forEach { q ->
            val hits = SettingsSearch.matchedTitles(q)!!
            assertTrue("$q -> $hits", "退出后自动断开" in hits)
        }
        // 「全部退出」属于划掉任务的断开口径，仍留在「高级」，其余几个词不该再带出高级
        listOf("切后台", "小窗", "分屏", "画中画", "实验").forEach { q ->
            val hits = SettingsSearch.matchedTitles(q)!!
            assertTrue("$q -> $hits", "高级" !in hits)
        }
    }

    @Test
    fun `new 2_1_0 settings answer english and chinese queries`() {
        // 仅充电时连接
        listOf("charging", "charge", "only while charging", "仅充电").forEach { q ->
            val hits = SettingsSearch.matchedTitles(q)!!
            assertTrue("$q -> $hits", "网络条件" in hits)
        }
        // 断开等待时间（退出后自动断开分组）
        listOf("delay", "wait", "等待", "延迟", "秒数").forEach { q ->
            val hits = SettingsSearch.matchedTitles(q)!!
            assertTrue("$q -> $hits", "退出后自动断开" in hits)
        }
        // 外部控制新动作
        listOf("query", "pause", "resume", "switch group", "查询", "状态广播").forEach { q ->
            val hits = SettingsSearch.matchedTitles(q)!!
            assertTrue("$q -> $hits", "自动化接口" in hits)
        }
        // 诊断包 / 后台存活
        listOf("bundle", "background", "battery", "诊断包", "后台存活").forEach { q ->
            val hits = SettingsSearch.matchedTitles(q)!!
            assertTrue("$q -> $hits", "诊断" in hits)
        }
    }

    @Test
    fun `every section has at least one keyword`() {
        SettingsSearch.sections.forEach { section ->
            assertTrue(section.title, section.keywords.isNotEmpty())
        }
    }
}
