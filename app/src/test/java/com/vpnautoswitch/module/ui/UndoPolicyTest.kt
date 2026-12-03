package com.vpnautoswitch.module.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UndoPolicyTest {

    @Test
    fun `empty removal keeps the existing record`() {
        val existing = mapOf("com.a" to true)
        assertEquals(existing, UndoPolicy.merge(existing, emptySet(), fromTargets = false))
        assertEquals(emptyMap<String, Boolean>(), UndoPolicy.merge(null, emptySet(), fromTargets = true))
    }

    @Test
    fun `first removal records origin list`() {
        val merged = UndoPolicy.merge(null, setOf("com.a"), fromTargets = true)
        assertEquals(mapOf("com.a" to true), merged)
        assertEquals("微信", UndoPolicy.label(merged, "微信"))
    }

    @Test
    fun `consecutive same-direction removals merge into one record`() {
        val first = UndoPolicy.merge(null, setOf("com.a", "com.b"), fromTargets = true)
        val second = UndoPolicy.merge(first, setOf("com.c"), fromTargets = true)
        assertEquals(
            mapOf("com.a" to true, "com.b" to true, "com.c" to true),
            second,
        )
        assertEquals("3 个应用", UndoPolicy.label(second, "某应用"))
    }

    @Test
    fun `mixed-direction removals keep each package in its own list`() {
        val fromTargets = UndoPolicy.merge(null, setOf("com.a"), fromTargets = true)
        val both = UndoPolicy.merge(fromTargets, setOf("com.b"), fromTargets = false)
        assertEquals(mapOf("com.a" to true, "com.b" to false), both)
        // 后移除的不能把先移除的挤掉
        assertTrue(both.containsKey("com.a"))
        assertEquals(2, both.size)
    }

    @Test
    fun `re-removing a package updates its origin to the latest list`() {
        // 同一包在窗口里先从目标列表移除、又从关闭列表移除，以最后一次为准
        val first = UndoPolicy.merge(null, setOf("com.a"), fromTargets = true)
        val again = UndoPolicy.merge(first, setOf("com.a"), fromTargets = false)
        assertEquals(mapOf("com.a" to false), again)
    }

    @Test
    fun `label switches to count only when more than one package`() {
        val one = UndoPolicy.merge(null, setOf("com.a"), fromTargets = true)
        assertEquals("Alpha", UndoPolicy.label(one, "Alpha"))
        val two = UndoPolicy.merge(one, setOf("com.b"), fromTargets = true)
        assertEquals("2 个应用", UndoPolicy.label(two, "Bravo"))
    }
}
