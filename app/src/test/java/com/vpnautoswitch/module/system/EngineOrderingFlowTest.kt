package com.vpnautoswitch.module.system

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 按「事件序列 → 期望决策」验证组合行为。
 *
 * EnginePolicyTest / RuleGroupTest 逐个测纯函数，抓不到 1.10.2~1.10.6 那批 bug——
 * 它们全是「每一步单独看都对，连起来的顺序错了」。这里把几个判定按真实先后串起来，
 * 锁住那些「同一状态、次序不同、结果必须不同」的语义。
 */
class EngineOrderingFlowTest {

    // ---------- 1. 离开「指定 Wi-Fi 开 VPN」：只在翻转那一拍断开 ----------
    @Test
    fun `wifi-on drop fires on the leaving edge then stays quiet while outside`() {
        // 连着指定 Wi-Fi，VPN 由模块开着
        fun drop(nowOnWifi: Boolean) = shouldDropAfterLeavingWifiOn(
            onlyOnWifi = true, wasOnWifi = true, nowOnWifi = nowOnWifi,
            vpnOn = true, moduleDriven = true, offAppOpen = false, userOff = false,
        )
        // 还在线：不动
        assertFalse(drop(nowOnWifi = true))
        // 离开的那一拍：断
        assertTrue(drop(nowOnWifi = false))

        // 断完之后人在外面，wasOnWifi 已经翻成 false。此时打开目标应用，
        // 即使又判一次也不能再断——否则就是「开了又断」，用户永远连不上
        val outside = shouldDropAfterLeavingWifiOn(
            onlyOnWifi = true, wasOnWifi = false, nowOnWifi = false,
            vpnOn = true, moduleDriven = true, offAppOpen = false, userOff = false,
        )
        assertFalse(outside)
    }

    @Test
    fun `wifi-on drop yields to a manual off and an off-target app`() {
        fun base(off: Boolean, offApp: Boolean) = shouldDropAfterLeavingWifiOn(
            onlyOnWifi = true, wasOnWifi = true, nowOnWifi = false,
            vpnOn = true, moduleDriven = true,
            offAppOpen = offApp, userOff = off,
        )
        // 用户刚在通知栏点掉：他本来就想关着，别重复处理
        assertFalse(base(off = true, offApp = false))
        // 打开即关闭的应用压着：它要求断开，不必再按 Wi-Fi 走一遍
        assertFalse(base(off = false, offApp = true))
        // 不是模块拉起的隧道（用户自己连的）：我们没资格关
        assertFalse(
            shouldDropAfterLeavingWifiOn(
                onlyOnWifi = true, wasOnWifi = true, nowOnWifi = false,
                vpnOn = true, moduleDriven = false, offAppOpen = false, userOff = false,
            )
        )
    }

    // ---------- 2. 离开「指定 Wi-Fi 关 VPN」：翻转那一拍恢复 ----------
    @Test
    fun `wifi-off resume fires on the leaving edge then stays quiet while outside`() {
        val resume = { was: Boolean, now: Boolean ->
            shouldStartAfterLeavingWifiOff(
                resumeOnLeave = true, wasOnWifi = was, nowOnWifi = now,
                vpnOn = false, offAppOpen = false, userOff = false,
            )
        }
        // 还在关闭名单里：保持关
        assertFalse(resume(true, true))
        // 离开那一拍：开回来
        assertTrue(resume(true, false))
        // 已经在外面了：不再反复开
        assertFalse(resume(false, false))
        // VPN 已经开着：没事可做
        assertFalse(
            shouldStartAfterLeavingWifiOff(
                resumeOnLeave = true, wasOnWifi = true, nowOnWifi = false,
                vpnOn = true, offAppOpen = false, userOff = false,
            )
        )
    }

    @Test
    fun `wifi-off resume never overrides a manual off`() {
        // 用户刚点掉：离开网络也不该被顶回来
        assertFalse(
            shouldStartAfterLeavingWifiOff(
                resumeOnLeave = true, wasOnWifi = true, nowOnWifi = false,
                vpnOn = false, offAppOpen = false, userOff = true,
            )
        )
    }

    // ---------- 3. 陈旧接管标记：连上→掉→宽限→清理，期间重连则撤销 ----------
    @Test
    fun `stale active is cleared only after a continuous absence longer than a cold start`() {
        // 用户在客户端里断开：标记还是 1，隧道没了
        val staleSince = 10_000L
        // 刚丢的那一拍、10 秒后都还在宽限里——慢客户端可能自己连回来
        assertFalse(staleActiveExpired(now = staleSince, staleSince = staleSince))
        assertFalse(
            staleActiveExpired(
                now = staleSince + STALE_ACTIVE_MS - 1,
                staleSince = staleSince,
            )
        )
        // 20 秒整：判陈旧，清标记
        assertTrue(
            staleActiveExpired(
                now = staleSince + STALE_ACTIVE_MS,
                staleSince = staleSince,
            )
        )
    }

    @Test
    fun `stale active is abandoned when the tunnel comes back inside the window`() {
        val staleSince = 10_000L
        // 12 秒时隧道回来了：这一拍不再满足「连续没有」，计时点被重置成 0
        val backAt = staleSince + 2_000L
        val held = backAt - staleSince
        // 2 秒 < 20 秒，按「不清除」处理（实际代码把 staleSince 置 0）
        assertFalse(staleActiveExpired(now = backAt, staleSince = staleSince))
        // staleSince=0 是新的一拍，绝不能因为 now 很大就直接判过期
        assertFalse(staleActiveExpired(now = 900_000L, staleSince = 0L))
        // 若隧道又掉，从 12 秒重新计时，20 秒内仍不动
        assertFalse(
            staleActiveExpired(
                now = backAt + held,
                staleSince = backAt,
            )
        )
    }

    // ---------- 4. 客户端测试：隧道要先稳住才算，避免固定「两秒就退」的死路 ----------
    @Test
    fun `client test only pins a tunnel that held long enough`() {
        val upSince = 5_000L
        // 看见隧道的第一帧就记下起点，但先不固定
        assertFalse(clientTestStillHolding(upSince = upSince, now = upSince))
        assertFalse(
            clientTestStillHolding(
                upSince = upSince, now = upSince + CLIENT_TEST_HOLD_MS - 1,
            )
        )
        // 6 秒整仍活着：这才是能用的启动方式
        assertTrue(
            clientTestStillHolding(
                upSince = upSince, now = upSince + CLIENT_TEST_HOLD_MS,
            )
        )
        // 从没见过隧道：不能固定
        assertFalse(clientTestStillHolding(upSince = 0L, now = 100_000L))
    }

    // ---------- 5. 组切换连败：同目标连续三次压 2 分钟，换目标不继承 ----------
    @Test
    fun `three fast retries on one group park it but a different group is unaffected`() {
        var trouble = SwitchTrouble()
        val t0 = 1_000L
        // 第一次、第二次：都不拦
        assertFalse(trouble.blocked("g1", t0))
        trouble = trouble.noteAttempt("g1", t0)
        assertFalse(trouble.blocked("g1", t0 + 1_000))
        trouble = trouble.noteAttempt("g1", t0 + 1_000)
        assertFalse(trouble.blocked("g1", t0 + 2_000))
        // 第三次：满三次，压两分钟
        trouble = trouble.noteAttempt("g1", t0 + 2_000)
        assertTrue(trouble.blocked("g1", t0 + 2_000))
        assertTrue(trouble.blocked("g1", t0 + 2_000 + SWITCH_BACKOFF_MS - 1))
        assertFalse(trouble.blocked("g1", t0 + 2_000 + SWITCH_BACKOFF_MS))

        // 被压的是 g1：用户切到 g2 是正常操作，不能跟着一起被封
        assertFalse(trouble.blocked("g2", t0 + 2_000))
        // 切过去再切回来，也不该继承 g1 的连败次数
        val afterSwitch = trouble.noteAttempt("g2", t0 + 3_000)
        assertFalse(afterSwitch.blocked("g1", t0 + 3_000))
    }

    @Test
    fun `attempts spaced past the retry window reset the failure count`() {
        var trouble = SwitchTrouble()
        trouble = trouble.noteAttempt("g1", 1_000L)
        trouble = trouble.noteAttempt("g1", 2_000L)
        // 两次间隔超过 30 秒：不算连续，从 1 开始
        trouble = trouble.noteAttempt("g1", 2_000L + SWITCH_RETRY_WINDOW_MS + 1)
        assertFalse(trouble.blocked("g1", 2_000L + SWITCH_RETRY_WINDOW_MS + 1))
        // 再试一次也还没到三次
        trouble = trouble.noteAttempt("g1", 2_000L + SWITCH_RETRY_WINDOW_MS + 2)
        assertFalse(trouble.blocked("g1", 2_000L + SWITCH_RETRY_WINDOW_MS + 2))
    }

    // ---------- 6. 「打开即关闭」应用退出：要重新对账，暂停/锁屏/停用除外 ----------
    @Test
    fun `off app exit resumes automation unless suppressed by pause or screen off`() {
        // 正常退出：清掉压制后重新拉起看门狗，否则 Wi-Fi / 时段触发会永远停在断开
        assertTrue(
            shouldResumeAfterOffSuppressor(
                enabled = true, hasAnyClient = true, paused = false, screenOff = false,
            )
        )
        // 暂停 / 锁屏断开 / 模块停用 / 没配客户端：交给各自恢复入口，不在退出时抢跑
        assertFalse(
            shouldResumeAfterOffSuppressor(
                enabled = false, hasAnyClient = true, paused = false, screenOff = false,
            )
        )
        assertFalse(
            shouldResumeAfterOffSuppressor(
                enabled = true, hasAnyClient = false, paused = false, screenOff = false,
            )
        )
        assertFalse(
            shouldResumeAfterOffSuppressor(
                enabled = true, hasAnyClient = true, paused = true, screenOff = false,
            )
        )
        assertFalse(
            shouldResumeAfterOffSuppressor(
                enabled = true, hasAnyClient = true, paused = false, screenOff = true,
            )
        )
    }

    // ---------- 7. 关闭链失效后只清本代 busy，不能误清新链 ----------
    @Test
    fun `stale close chain only owns its own generation`() {
        // 预热复查设了 busy 后，代次被新 intent 推进：旧链必须能放掉自己占的 busy
        assertTrue(ownsCloseChainBusy(generation = 7, closeChainGen = 7))
        // 更旧或更新的代次都不能碰当前 busy 标志
        assertFalse(ownsCloseChainBusy(generation = 6, closeChainGen = 7))
        assertFalse(ownsCloseChainBusy(generation = 8, closeChainGen = 7))
    }
}
