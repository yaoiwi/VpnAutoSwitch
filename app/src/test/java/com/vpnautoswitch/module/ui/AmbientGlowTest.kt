package com.vpnautoswitch.module.ui

import com.vpnautoswitch.module.ui.effect.AmbientGlowMotion
import com.vpnautoswitch.module.ui.effect.AmbientGlowPalette
import com.vpnautoswitch.module.ui.effect.GlowTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AmbientGlowTest {

    private val tint = floatArrayOf(0.2f, 0.4f, 0.6f)

    @Test
    fun `theme selection and cycle length`() {
        assertEquals(GlowTheme.PHONE_LIGHT, AmbientGlowPalette.themeOf(false, false))
        assertEquals(GlowTheme.PHONE_DARK, AmbientGlowPalette.themeOf(false, true))
        assertEquals(GlowTheme.PAD_LIGHT, AmbientGlowPalette.themeOf(true, false))
        assertEquals(GlowTheme.PAD_DARK, AmbientGlowPalette.themeOf(true, true))
        assertTrue(AmbientGlowPalette.cycleSeconds(GlowTheme.PHONE_DARK) > AmbientGlowPalette.cycleSeconds(GlowTheme.PHONE_LIGHT))
    }

    @Test
    fun `colors interpolate between adjacent sets and wrap around`() {
        val atZero = AmbientGlowPalette.colors(GlowTheme.PHONE_LIGHT, 0f, tint)
        val atOne = AmbientGlowPalette.colors(GlowTheme.PHONE_LIGHT, 1f, tint)
        val atThree = AmbientGlowPalette.colors(GlowTheme.PHONE_LIGHT, 3f, tint)
        assertEquals(16, atZero.size)
        assertTrue(atZero.indices.any { abs(atZero[it] - atOne[it]) > 0.01f })
        for (i in atZero.indices) {
            assertEquals("channel $i", atZero[i], atThree[i], 0.0001f)
        }
        val half = AmbientGlowPalette.colors(GlowTheme.PHONE_LIGHT, 0.5f, tint)
        for (i in atZero.indices) {
            val mid = (atZero[i] + atOne[i]) / 2f
            assertEquals("channel $i", mid, half[i], 0.0001f)
        }
    }

    @Test
    fun `colors stay in valid rgba range and pad is softer`() {
        for (theme in GlowTheme.entries) {
            for (stage in listOf(0f, 0.37f, 1.5f, 2.9f, 7.2f)) {
                val colors = AmbientGlowPalette.colors(theme, stage, tint)
                colors.forEach { assertTrue(it in 0f..1f) }
            }
        }
        val phone = AmbientGlowPalette.colors(GlowTheme.PHONE_DARK, 1f, tint)
        val pad = AmbientGlowPalette.colors(GlowTheme.PAD_DARK, 1f, tint)
        assertTrue(pad[3] < phone[3])
    }

    @Test
    fun `blobs drift inside glow area with distinct phases`() {
        val t0 = AmbientGlowMotion.blobs(0f, false)
        val t5 = AmbientGlowMotion.blobs(5f, false)
        assertEquals(16, t0.size)
        for (i in 0 until 4) {
            val x = t5[i * 4]
            val y = t5[i * 4 + 1]
            assertTrue("x", x in 0f..1f)
            assertTrue("y", y in 0f..1f)
            assertTrue("radius", t5[i * 4 + 2] > 0f)
            assertTrue("weight", t5[i * 4 + 3] in 0f..1f)
            assertTrue("blob $i moved", abs(x - t0[i * 4]) > 0.001f || abs(y - t0[i * 4 + 1]) > 0.001f)
        }
        assertTrue(t0.indices.any { abs(t0[it] - t5[it]) > 0.01f })
    }
}
