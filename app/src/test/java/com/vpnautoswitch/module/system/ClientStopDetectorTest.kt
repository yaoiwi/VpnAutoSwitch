package com.vpnautoswitch.module.system

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClientStopDetectorTest {

    @Test
    fun `a fresh self-stop is consumed once`() {
        ClientStopDetector.noteStop("com.v2ray.ang.fdroid", now = 10_000L)

        assertTrue(ClientStopDetector.consumeRecent("com.v2ray.ang.fdroid", now = 10_500L))
        // 取走即清：同一次 stop 不会被下一拍重复消费
        assertFalse(ClientStopDetector.consumeRecent("com.v2ray.ang.fdroid", now = 10_600L))
    }

    @Test
    fun `a stale stop is ignored`() {
        ClientStopDetector.noteStop("com.v2ray.ang.fdroid", now = 1_000L)

        // 超过窗口（默认 6 秒）：不算这次用户主动断开
        assertFalse(
            ClientStopDetector.consumeRecent(
                "com.v2ray.ang.fdroid",
                now = ClientStopDetector.STOP_SIGNAL_WINDOW_MS + 1_000L,
            ),
        )
    }

    @Test
    fun `a stop of another package does not match`() {
        ClientStopDetector.noteStop("com.example.other", now = 10_000L)

        assertFalse(ClientStopDetector.consumeRecent("com.v2ray.ang.fdroid", now = 10_100L))
    }

    @Test
    fun `a newer stop replaces the older one`() {
        ClientStopDetector.noteStop("com.v2ray.ang", now = 1_000L)
        ClientStopDetector.noteStop("com.wireguard.android", now = 2_000L)

        assertFalse(ClientStopDetector.consumeRecent("com.v2ray.ang", now = 2_100L))
        assertTrue(ClientStopDetector.consumeRecent("com.wireguard.android", now = 2_100L))
    }

    @Test
    fun `empty package never matches`() {
        ClientStopDetector.noteStop("", now = 1_000L)
        assertFalse(ClientStopDetector.consumeRecent("", now = 1_100L))
    }
}
