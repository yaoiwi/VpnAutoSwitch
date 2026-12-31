package com.vpnautoswitch.module

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigV21Test {

    private fun parse(json: JSONObject): Config? = Config.parse(json.toString())

    @Test
    fun `new 2_1_0 fields have safe defaults`() {
        val cfg = Config()
        assertFalse(cfg.chargeOnly)
        assertEquals(10, cfg.closeOnBgDelaySec)
    }

    @Test
    fun `close delay round trips and clamps to 3 through 120`() {
        val cfg = Config(closeOnBgDelaySec = 30)
        assertEquals(30, parse(JSONObject(cfg.toJson()))?.closeOnBgDelaySec)

        val tooSmall = JSONObject().put("closeOnBgDelay", 1)
        assertEquals(3, parse(tooSmall)?.closeOnBgDelaySec)

        val tooBig = JSONObject().put("closeOnBgDelay", 999)
        assertEquals(120, parse(tooBig)?.closeOnBgDelaySec)

        val missing = JSONObject()
        assertEquals(10, parse(missing)?.closeOnBgDelaySec)
    }

    @Test
    fun `charge only round trips`() {
        val cfg = Config(chargeOnly = true)
        assertTrue(parse(JSONObject(cfg.toJson()))?.chargeOnly == true)
        assertFalse(parse(JSONObject())?.chargeOnly ?: true)
    }

    @Test
    fun `close delay boundary values are preserved`() {
        assertEquals(3, parse(JSONObject().put("closeOnBgDelay", 3))?.closeOnBgDelaySec)
        assertEquals(120, parse(JSONObject().put("closeOnBgDelay", 120))?.closeOnBgDelaySec)
    }
}
