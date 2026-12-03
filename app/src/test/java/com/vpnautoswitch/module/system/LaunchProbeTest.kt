package com.vpnautoswitch.module.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LaunchProbeTest {

    @Test
    fun `record survives json round trip`() {
        val r = LaunchProbeRecord(
            packageName = "com.huskydg.magicv2ray",
            action = "com.huskydg.magicv2ray.action.CONNECT",
            component = "com.huskydg.magicv2ray/.MainActivity",
            at = 12345L,
        )
        val back = LaunchProbeRecord.parse(r.toJson())
        assertEquals(r, back)
    }

    @Test
    fun `malformed or empty action is rejected`() {
        assertNull(LaunchProbeRecord.parse(null))
        assertNull(LaunchProbeRecord.parse("not json"))
        assertNull(LaunchProbeRecord.parse("""{"pkg":"x","action":""}"""))
    }

    @Test
    fun `suffix extracted only from own package`() {
        val r = LaunchProbeRecord(
            "com.follow.clash", "com.follow.clash.action.START", "", 0L,
        )
        assertEquals("action.START", LaunchProbeRecord.startSuffixOf(r))
    }

    @Test
    fun `foreign action yields no suffix`() {
        val r = LaunchProbeRecord(
            "com.follow.clash", "android.intent.action.MAIN", "", 0L,
        )
        assertNull(LaunchProbeRecord.startSuffixOf(r))
    }
}
