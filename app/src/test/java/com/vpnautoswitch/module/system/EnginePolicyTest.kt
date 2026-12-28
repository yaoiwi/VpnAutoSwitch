package com.vpnautoswitch.module.system

import com.vpnautoswitch.module.Config
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnginePolicyTest {

    @Test
    fun `off target has priority over target`() {
        assertEquals(
            EnginePolicy.ForegroundKind.OFF_TARGET,
            EnginePolicy.foregroundKind("app", setOf("app"), setOf("app")),
        )
        assertEquals(
            EnginePolicy.ForegroundKind.TARGET,
            EnginePolicy.foregroundKind("app", setOf("app"), emptySet()),
        )
        assertEquals(
            EnginePolicy.ForegroundKind.IGNORE,
            EnginePolicy.foregroundKind("other", setOf("app"), emptySet()),
        )
    }

    @Test
    fun `fresh open keeps vpn client return semantics`() {
        assertTrue(EnginePolicy.isFreshOpen(null, "app", "vpn"))
        assertFalse(EnginePolicy.isFreshOpen("app", "app", "vpn"))
        assertTrue(EnginePolicy.isFreshOpen("other", "app", "vpn"))
        assertFalse(EnginePolicy.isFreshOpen("vpn", "app", "vpn"))
    }

    @Test
    fun `user off resumes only for fresh open`() {
        assertFalse(EnginePolicy.shouldResumeAfterUserOff(false))
        assertTrue(EnginePolicy.shouldResumeAfterUserOff(true))
    }

    @Test
    fun `the enabled toast is skipped right after turning off`() {
        // 刚断开就又被连上：客户端自己重连或系统拉回来的，不该提示「已开启」
        assertTrue(EnginePolicy.isFreshOff(0))
        assertTrue(EnginePolicy.isFreshOff(1_200))
        assertFalse(EnginePolicy.isFreshOff(3_000))
        assertFalse(EnginePolicy.isFreshOff(30_000))
        // 从没关过（lastOffAt 为 0）时相减是开机时长，正常提示
        assertFalse(EnginePolicy.isFreshOff(100_000_000L))
        // 时钟回拨：时间差为负，不当作「刚关掉」
        assertFalse(EnginePolicy.isFreshOff(-50))
    }

    @Test
    fun `a tunnel that dies right after connecting is retried, not treated as user off`() {
        // 连上 1 秒就掉：客户端这次没连成，重试
        assertTrue(EnginePolicy.isStartupFlap(connectedForMs = 900, retries = 0, maxRetries = 2))
        assertTrue(EnginePolicy.isStartupFlap(connectedForMs = 1_900, retries = 1, maxRetries = 2))
        // 连上 2 秒以上才掉：按原来的「保持关闭」处理，不能跟用户的关闭操作对着干
        assertFalse(EnginePolicy.isStartupFlap(connectedForMs = 2_000, retries = 0, maxRetries = 2))
        assertFalse(EnginePolicy.isStartupFlap(connectedForMs = 60_000, retries = 0, maxRetries = 2))
        // 重试次数用完了就放弃，避免和连不稳的客户端无限拉扯
        assertFalse(EnginePolicy.isStartupFlap(connectedForMs = 500, retries = 2, maxRetries = 2))

        // 目标应用还停在前台：窗口放到 6 秒，2 秒的掉落算「这次没连成」而不是用户手动断开
        // （采样每 900ms 一次，2 秒的量出来常常就是 2.0~2.9 秒，卡在原来的边界上）
        assertTrue(
            EnginePolicy.isStartupFlap(
                connectedForMs = 2_000,
                retries = 0,
                maxRetries = 2,
                windowMs = EnginePolicy.TARGET_FLAP_MS,
            )
        )
        assertFalse(
            EnginePolicy.isStartupFlap(
                connectedForMs = 6_000,
                retries = 0,
                maxRetries = 2,
                windowMs = EnginePolicy.TARGET_FLAP_MS,
            )
        )
        // 「稳」的门槛必须比窗口长，否则窗口内的掉落永远算不完重试次数
        assertTrue(EnginePolicy.STABLE_CONNECTION_MS > EnginePolicy.TARGET_FLAP_MS)
    }

    @Test
    fun `a drop while the target is in front is reconnected, not treated as user off`() {
        // 用了几分钟才掉，目标应用就在前台：用户不可能正在看视频时跑去客户端点断开，
        // 这就是客户端自己断流
        assertTrue(
            EnginePolicy.shouldRecoverAfterDrop(
                targetForeground = true,
                connectedForMs = 180_000,
                retries = 0,
                maxRetries = 2,
            )
        )
        assertTrue(
            EnginePolicy.shouldRecoverAfterDrop(
                targetForeground = true,
                connectedForMs = 6_000,
                retries = 1,
                maxRetries = 2,
            )
        )
        // 用户在客户端里点断开的那一刻，前台是客户端而不是目标应用 —— 不能把他的关闭又拉回来
        assertFalse(
            EnginePolicy.shouldRecoverAfterDrop(
                targetForeground = false,
                connectedForMs = 180_000,
                retries = 0,
                maxRetries = 2,
            )
        )
        // 抖动窗口内的掉落归 isStartupFlap 管，这里不接管
        assertFalse(
            EnginePolicy.shouldRecoverAfterDrop(
                targetForeground = true,
                connectedForMs = 1_000,
                retries = 0,
                maxRetries = 2,
            )
        )
        // 已经救过两次：再拉就是耗电循环
        assertFalse(
            EnginePolicy.shouldRecoverAfterDrop(
                targetForeground = true,
                connectedForMs = 180_000,
                retries = 2,
                maxRetries = 2,
            )
        )
        // 不知道这轮连了多久（connectedAt 丢过）：保守起见不当作客户端掉线
        assertFalse(
            EnginePolicy.shouldRecoverAfterDrop(
                targetForeground = true,
                connectedForMs = Long.MAX_VALUE,
                retries = 0,
                maxRetries = 2,
            )
        )
    }

    @Test
    fun `a tunnel dropped right after the client stopped itself stays off`() {
        // 用户从控制中心点客户端自己的 VPN 磁贴断开：前台仍是目标应用、连了很久，
        // 光看这两条会判成断流重连；但客户端主动停了服务，必须保持关闭。
        assertFalse(
            EnginePolicy.shouldRecoverAfterDrop(
                targetForeground = true,
                connectedForMs = 180_000,
                retries = 0,
                maxRetries = 2,
                clientJustStopped = true,
            )
        )
        // 同样条件下没有停服务信号（纯断流、或 ROM 清进程）仍要救回来
        assertTrue(
            EnginePolicy.shouldRecoverAfterDrop(
                targetForeground = true,
                connectedForMs = 180_000,
                retries = 0,
                maxRetries = 2,
                clientJustStopped = false,
            )
        )
    }

    @Test
    fun `a client killed by the rom is treated the same as a client that dropped`() {
        // 判据里不再看客户端进程：进程被 ROM 清掉时隧道跟着没，这正是最需要接回的场景。
        // 前台仍是目标应用，说明用户没有去点断开（点断开要先切到客户端或设置）。
        // 20:10、22:38 那几次「目标应用开着、VPN 却一直不回来」就是这个漏掉的。
        assertTrue(
            EnginePolicy.shouldRecoverAfterDrop(
                targetForeground = true,
                connectedForMs = 39 * 60_000L,
                retries = 0,
                maxRetries = 2,
            )
        )
        // 前台换成了桌面/别的应用：用户已经离开，按设计保持关闭
        assertFalse(
            EnginePolicy.shouldRecoverAfterDrop(
                targetForeground = false,
                connectedForMs = 39 * 60_000L,
                retries = 0,
                maxRetries = 2,
            )
        )
    }

    @Test
    fun `stale death logs are throttled per package`() {
        // 第一次一定记
        assertTrue(EnginePolicy.shouldLogStaleDeath(now = 10_000, lastAt = 0))
        // 一秒内的第二、第三条（同一包多进程各回调一次）丢掉
        assertFalse(EnginePolicy.shouldLogStaleDeath(now = 10_300, lastAt = 10_000))
        assertFalse(EnginePolicy.shouldLogStaleDeath(now = 10_999, lastAt = 10_000))
        // 过了窗口就能再记一条
        assertTrue(EnginePolicy.shouldLogStaleDeath(now = 11_000, lastAt = 10_000))
    }

    @Test
    fun `a tunnel the client restored long after a user off can still be force stopped`() {
        // 22:38 判了关闭、23:23 隧道又在了：这不是用户连的，关闭链必须允许强停，
        // 否则只能打一句 no further step allowed 然后让 VPN 挂到下次打开应用
        assertFalse(
            EnginePolicy.tunnelIsUserOwned(
                userOff = true,
                foregroundIsClient = false,
                sinceOffMs = 45 * 60_000L,
            )
        )
        // 他刚刚在客户端里点了连接：前台就是客户端，这条隧道算他的
        assertTrue(
            EnginePolicy.tunnelIsUserOwned(
                userOff = true,
                foregroundIsClient = true,
                sinceOffMs = 45 * 60_000L,
            )
        )
        // 关掉后几秒又连上（多半是从磁贴开的），也算他的
        assertTrue(
            EnginePolicy.tunnelIsUserOwned(
                userOff = true,
                foregroundIsClient = false,
                sinceOffMs = 5_000L,
            )
        )
        // 没有 userOff 这个前提就无所谓归属
        assertFalse(
            EnginePolicy.tunnelIsUserOwned(
                userOff = false,
                foregroundIsClient = true,
                sinceOffMs = 0L,
            )
        )
    }

    @Test
    fun `flap retry skips the long cooldown`() {        val now = 100_000L
        // 刚动过手：正常要等满 6 秒冷却，补偿重试只需 250ms
        val rewound = EnginePolicy.rewindForRetry(now, now, 6_000L, 250L)
        assertFalse(EnginePolicy.cooldownReady(now, rewound, 6_000L))
        assertTrue(EnginePolicy.cooldownReady(now + 250, rewound, 6_000L))
        // 本来就过了冷却的，不动它
        assertEquals(now - 10_000, EnginePolicy.rewindForRetry(now, now - 10_000, 6_000L, 250L))
    }

    @Test
    fun `logs are cleared only when module version changes`() {
        assertTrue(EnginePolicy.shouldClearLogsOnBoot(0, 66))
        assertTrue(EnginePolicy.shouldClearLogsOnBoot(65, 66))
        assertFalse(EnginePolicy.shouldClearLogsOnBoot(66, 66))
    }

    @Test
    fun `network gates preserve unknown and other transports`() {
        assertTrue(EnginePolicy.isNetworkAllowed(1, allowWifi = true, allowMobile = false))
        assertFalse(EnginePolicy.isNetworkAllowed(1, allowWifi = false, allowMobile = true))
        assertTrue(EnginePolicy.isNetworkAllowed(2, allowWifi = false, allowMobile = true))
        assertFalse(EnginePolicy.isNetworkAllowed(2, allowWifi = true, allowMobile = false))
        assertTrue(EnginePolicy.isNetworkAllowed(0, allowWifi = false, allowMobile = false))
        assertTrue(EnginePolicy.isNetworkAllowed(3, allowWifi = false, allowMobile = false))
    }

    @Test
    fun `only last removed target schedules off`() {
        assertFalse(EnginePolicy.shouldScheduleOffAfterDeath(true, 1))
        assertTrue(EnginePolicy.shouldScheduleOffAfterDeath(true, 0))
        assertFalse(EnginePolicy.shouldScheduleOffAfterDeath(false, 0))
    }

    @Test
    fun `leaving the app in use closes the whole session`() {
        // 划掉 / 结束的正好是刚在用的那个，后台还挂着别的目标 -> 一起收掉，别让它们拽住 VPN
        assertTrue(EnginePolicy.shouldEndSessionOnLeave(removedWasForeground = true, remainingTargets = 2))
        // 被回收的只是后台目标，前台那个还在用 -> 不动
        assertFalse(EnginePolicy.shouldEndSessionOnLeave(removedWasForeground = false, remainingTargets = 1))
        // 没有别的目标，交给「最后一个」逻辑处理
        assertFalse(EnginePolicy.shouldEndSessionOnLeave(removedWasForeground = true, remainingTargets = 0))
    }

    @Test
    fun `dismissing any target closes the session when all are in background`() {
        // 已开启：目标全在后台，划掉的是后台那个 -> 也要断开
        assertTrue(
            EnginePolicy.shouldEndSessionOnLeave(
                removedWasForeground = false,
                remainingTargets = 1,
                dismissMode = Config.DISMISS_ANY,
                anotherTargetInForeground = false,
            )
        )
        // 已开启，但另一个目标正停在前面用着 -> 保留会话
        assertFalse(
            EnginePolicy.shouldEndSessionOnLeave(
                removedWasForeground = false,
                remainingTargets = 1,
                dismissMode = Config.DISMISS_ANY,
                anotherTargetInForeground = true,
            )
        )
        // 已关闭：回到只认「正在用的那个」的旧行为
        assertFalse(
            EnginePolicy.shouldEndSessionOnLeave(
                removedWasForeground = false,
                remainingTargets = 1,
                dismissMode = Config.DISMISS_CURRENT,
                anotherTargetInForeground = false,
            )
        )
        // 没有别的目标，交给「最后一个」逻辑处理
        assertFalse(
            EnginePolicy.shouldEndSessionOnLeave(
                removedWasForeground = false,
                remainingTargets = 0,
                dismissMode = Config.DISMISS_ANY,
            )
        )
    }

    @Test
    fun `all-gone mode waits for the last target`() {
        // 还有目标活着：哪怕划掉的是正在用的那个，也不在这里收会话
        assertFalse(
            EnginePolicy.shouldEndSessionOnLeave(
                removedWasForeground = true,
                remainingTargets = 2,
                dismissMode = Config.DISMISS_ALL,
            )
        )
        // 一个都不剩：也不在这里 clear，交给「最后一个」那条路径去关
        assertFalse(
            EnginePolicy.shouldEndSessionOnLeave(
                removedWasForeground = true,
                remainingTargets = 0,
                dismissMode = Config.DISMISS_ALL,
            )
        )
        assertTrue(EnginePolicy.shouldScheduleOffAfterDeath(removedTarget = true, remainingTargets = 0))
    }

    @Test
    fun `a target still in front keeps the session in every mode`() {
        // 三种口径都不能把用户正在用的另一个目标一起断掉
        listOf(
            Config.DISMISS_CURRENT,
            Config.DISMISS_ANY,
            Config.DISMISS_ALL,
        ).forEach { mode ->
            assertFalse(
                mode,
                EnginePolicy.shouldEndSessionOnLeave(
                    removedWasForeground = true,
                    remainingTargets = 2,
                    dismissMode = mode,
                    anotherTargetInForeground = true,
                )
            )
        }
    }

    @Test
    fun `another target in front is only the one still alive`() {
        assertEquals(
            true,
            EnginePolicy.anotherTargetInForeground("com.b", "com.a", setOf("com.a", "com.b")),
        )
        // 前台的正是要离开的那个
        assertEquals(
            false,
            EnginePolicy.anotherTargetInForeground("com.a", "com.a", setOf("com.a")),
        )
        // 前台是桌面等非目标应用
        assertEquals(
            false,
            EnginePolicy.anotherTargetInForeground("com.miui.home", "com.a", setOf("com.a")),
        )
        // 还不知道前台是谁
        assertEquals(false, EnginePolicy.anotherTargetInForeground(null, "com.a", setOf("com.a")))
    }

    @Test
    fun `task removal requires enabled target alive and not suppressed`() {
        assertTrue(EnginePolicy.shouldHandleTaskRemoval(true, true, false, false, false, true, true))
        assertFalse(EnginePolicy.shouldHandleTaskRemoval(false, true, false, false, false, true, true))
        assertFalse(EnginePolicy.shouldHandleTaskRemoval(true, false, false, false, false, true, true))
        assertFalse(EnginePolicy.shouldHandleTaskRemoval(true, true, true, false, false, true, true))
        assertFalse(EnginePolicy.shouldHandleTaskRemoval(true, true, false, true, false, true, true))
        assertFalse(EnginePolicy.shouldHandleTaskRemoval(true, true, false, false, true, true, true))
        assertFalse(EnginePolicy.shouldHandleTaskRemoval(true, true, false, false, false, false, true))
        assertFalse(EnginePolicy.shouldHandleTaskRemoval(true, true, false, false, false, true, false))
    }

    @Test
    fun `unknown process state never means dead`() {
        assertTrue(EnginePolicy.shouldEnsureForProcessState(true))
        assertTrue(EnginePolicy.shouldEnsureForProcessState(null))
        assertFalse(EnginePolicy.shouldEnsureForProcessState(false))
    }

    @Test
    fun `reapply switches to slow interval at configured count`() {
        assertEquals(6_000L, EnginePolicy.reapplyInterval(0))
        assertEquals(6_000L, EnginePolicy.reapplyInterval(3))
        assertEquals(60_000L, EnginePolicy.reapplyInterval(4))
    }

    @Test
    fun `first reapply uses its own interval, later ones the fast one`() {
        // 首次重写要等客户端把隧道建起来；之后再重写只需防止无意义重复
        assertEquals(4_000L, EnginePolicy.reapplyInterval(0, fastMs = 6_000L, firstMs = 4_000L))
        assertEquals(6_000L, EnginePolicy.reapplyInterval(1, fastMs = 6_000L, firstMs = 4_000L))
        assertEquals(6_000L, EnginePolicy.reapplyInterval(3, fastMs = 6_000L, firstMs = 4_000L))
        assertEquals(60_000L, EnginePolicy.reapplyInterval(4, fastMs = 6_000L, firstMs = 4_000L))
    }

    @Test
    fun `reconcile polls fast while connecting and then falls back`() {
        assertEquals(900L, EnginePolicy.reconcileDelay(connected = false, connectingTicks = 0))
        assertEquals(900L, EnginePolicy.reconcileDelay(connected = false, connectingTicks = 7))
        assertEquals(5_000L, EnginePolicy.reconcileDelay(connected = false, connectingTicks = 8))
        assertEquals(5_000L, EnginePolicy.reconcileDelay(connected = true, connectingTicks = 0))
    }

    @Test
    fun `cooldown boundaries allow exact expiry`() {
        listOf(6_000L, 12_000L, 20_000L, 30_000L, 60_000L).forEach { cooldown ->
            assertFalse(EnginePolicy.cooldownReady(cooldown - 1, 0, cooldown))
            assertTrue(EnginePolicy.cooldownReady(cooldown, 0, cooldown))
        }
    }

    @Test
    fun `delayed start accepts live target or wifi on`() {
        assertTrue(delayedStart())
        assertTrue(delayedStart(hasAliveTarget = false, wifiOnActive = true))
        assertFalse(delayedStart(hasAliveTarget = false, wifiOnActive = false))
    }

    @Test
    fun `delayed start rejects every stale or suppressed state`() {
        assertFalse(delayedStart(currentToken = 2))
        assertFalse(delayedStart(enabled = false))
        assertFalse(delayedStart(currentVpnPackage = ""))
        assertFalse(delayedStart(currentVpnPackage = "new.vpn"))
        assertFalse(delayedStart(offAppForeground = true))
        assertFalse(delayedStart(userOff = true))
        assertFalse(delayedStart(wifiSuppressed = true))
        assertFalse(delayedStart(networkAllowed = false))
    }

    @Test
    fun `delayed start is dropped once the tunnel is already up`() {
        // 排队的 250ms 里隧道通了：再发一次启动会让客户端把刚建好的隧道推倒重建
        assertFalse(delayedStart(hasTunnel = true))
        // 隧道没通、其它条件都正常，照旧放行
        assertTrue(delayedStart(hasTunnel = false))
    }

    @Test
    fun `delayed start survives the launch window when the target is in front`() {
        // 刚点开应用那几百毫秒，目标进程还没起来，aliveTargets 是空的。
        // 这时把排队启动判掉，第一次静默启动就白丢了（17:47:32 那一轮）。
        assertFalse(delayedStart(hasAliveTarget = false, wifiOnActive = false, scheduledInFront = false))
        assertTrue(delayedStart(hasAliveTarget = false, wifiOnActive = false, scheduledInFront = true))
        // 该拦的照旧拦：用户手动断开时，目标在前台也不能自己连回来
        assertFalse(delayedStart(hasAliveTarget = false, scheduledInFront = true, userOff = true))
        assertFalse(delayedStart(hasAliveTarget = false, scheduledInFront = true, wifiSuppressed = true))
    }

    @Test
    fun `delayed off is cancelled by token target or wifi on`() {
        assertTrue(EnginePolicy.shouldRunDelayedOff(1, 1, false, false))
        assertFalse(EnginePolicy.shouldRunDelayedOff(1, 2, false, false))
        assertFalse(EnginePolicy.shouldRunDelayedOff(1, 1, true, false))
        assertFalse(EnginePolicy.shouldRunDelayedOff(1, 1, false, true))
    }

    @Test
    fun `close chain requires current generation package and ownership`() {
        assertTrue(EnginePolicy.isCloseChainValid(3, 3, "vpn", "vpn", true))
        assertFalse(EnginePolicy.isCloseChainValid(2, 3, "vpn", "vpn", true))
        assertFalse(EnginePolicy.isCloseChainValid(3, 3, "vpn", "new.vpn", true))
        assertFalse(EnginePolicy.isCloseChainValid(3, 3, "vpn", "vpn", false))
    }

    private fun delayedStart(
        token: Int = 1,
        currentToken: Int = 1,
        scheduledVpnPackage: String = "vpn",
        enabled: Boolean = true,
        currentVpnPackage: String = "vpn",
        offAppForeground: Boolean = false,
        userOff: Boolean = false,
        wifiSuppressed: Boolean = false,
        networkAllowed: Boolean = true,
        hasAliveTarget: Boolean = true,
        wifiOnActive: Boolean = false,
        hasTunnel: Boolean = false,
        scheduledInFront: Boolean = false,
    ): Boolean = EnginePolicy.shouldRunDelayedStart(
        token = token,
        currentToken = currentToken,
        scheduledVpnPackage = scheduledVpnPackage,
        enabled = enabled,
        currentVpnPackage = currentVpnPackage,
        offAppForeground = offAppForeground,
        userOff = userOff,
        wifiSuppressed = wifiSuppressed,
        networkAllowed = networkAllowed,
        hasAliveTarget = hasAliveTarget,
        wifiOnActive = wifiOnActive,
        hasTunnel = hasTunnel,
        scheduledInFront = scheduledInFront,
    )

    @Test
    fun `guard only runs when settings were not taken over`() {
        assertTrue(EnginePolicy.shouldGuard(true, false, 1, 3, true))
        assertFalse(EnginePolicy.shouldGuard(false, false, 1, 3, true))
        assertFalse(EnginePolicy.shouldGuard(true, true, 1, 3, true))
        assertFalse(EnginePolicy.shouldGuard(true, false, 4, 3, true))
        assertFalse(EnginePolicy.shouldGuard(true, false, 1, 3, false))
    }

    @Test
    fun `guard interval grows and caps`() {
        assertEquals(960L, EnginePolicy.nextGuardInterval(600L))
        assertEquals(1_536L, EnginePolicy.nextGuardInterval(960L))
        assertEquals(2_400L, EnginePolicy.nextGuardInterval(1_536L))
        assertEquals(2_400L, EnginePolicy.nextGuardInterval(2_400L))
    }

    @Test
    fun `stop order follows capability flags`() {
        assertEquals(
            listOf(
                EnginePolicy.StopStep.BROADCAST,
                EnginePolicy.StopStep.ACTIVITY,
                EnginePolicy.StopStep.TILE,
                EnginePolicy.StopStep.FORCE_STOP,
            ),
            EnginePolicy.stopOrder(true, true, true, true),
        )
        assertEquals(
            listOf(
                EnginePolicy.StopStep.BROADCAST,
                EnginePolicy.StopStep.TILE,
                EnginePolicy.StopStep.FORCE_STOP,
            ),
            EnginePolicy.stopOrder(true, false, true, true),
        )
        assertEquals(
            listOf(EnginePolicy.StopStep.BROADCAST, EnginePolicy.StopStep.FORCE_STOP),
            EnginePolicy.stopOrder(true, false, false, true),
        )
        assertEquals(
            listOf(EnginePolicy.StopStep.BROADCAST, EnginePolicy.StopStep.TILE),
            EnginePolicy.stopOrder(true, false, true, false),
        )
    }

    @Test
    fun `keeping the client alive delays the force stop`() {
        // 关掉「保留进程」时照旧允许强停；打开时先只走温和手段
        assertTrue(EnginePolicy.allowForceStopOnClose(forceStopEnabled = true, keepClientAlive = false))
        assertFalse(EnginePolicy.allowForceStopOnClose(forceStopEnabled = true, keepClientAlive = true))
        // 用户本来就不允许强停，两种情况下都不强停
        assertFalse(EnginePolicy.allowForceStopOnClose(forceStopEnabled = false, keepClientAlive = false))
        assertFalse(EnginePolicy.allowForceStopOnClose(forceStopEnabled = false, keepClientAlive = true))
    }

    @Test
    fun `stop order without package only allows force stop`() {
        assertEquals(
            listOf(EnginePolicy.StopStep.FORCE_STOP),
            EnginePolicy.stopOrder(false, true, true, true),
        )
        assertEquals(emptyList<EnginePolicy.StopStep>(), EnginePolicy.stopOrder(false, true, true, false))
    }

    @Test
    fun `service clients get a shorter broadcast wait`() {
        assertEquals(700L, EnginePolicy.broadcastWaitMs(true))
        assertEquals(1_200L, EnginePolicy.broadcastWaitMs(false))
    }

    @Test
    fun `the tile is not toggled twice in a row`() {
        // 从没点过 -> 允许
        assertTrue(EnginePolicy.tileToggleAllowed(now = 5_000L, lastToggleAt = 0L, guardMs = 8_000L))
        // 刚点过 1 秒：再点会把刚断开的 VPN 又打开
        assertFalse(EnginePolicy.tileToggleAllowed(now = 6_000L, lastToggleAt = 5_000L, guardMs = 8_000L))
        // 刚好满 8 秒 -> 允许
        assertTrue(EnginePolicy.tileToggleAllowed(now = 13_000L, lastToggleAt = 5_000L, guardMs = 8_000L))
    }

    @Test
    fun `guard only starts after the close chain has finished`() {
        // 外部控制模式、关之前确实连着：接管完主链后要盯一会儿
        assertTrue(EnginePolicy.shouldHandOffToGuard(true, false, true, false))
        // 清掉了常驻设置：系统自己 unbind，不需要守
        assertFalse(EnginePolicy.shouldHandOffToGuard(true, true, true, false))
        // 本来就没连，没什么好守
        assertFalse(EnginePolicy.shouldHandOffToGuard(true, false, false, false))
        // 用户手动关过：盯着再关一次是越权
        assertFalse(EnginePolicy.shouldHandOffToGuard(true, false, true, true))
        // 用户自己关了「关闭后继续抑制」
        assertFalse(EnginePolicy.shouldHandOffToGuard(false, false, true, false))
    }

    @Test
    fun `guard waits while the main chain is still running`() {
        // 主链刚开始跑 1 秒：守卫不许动手
        assertFalse(EnginePolicy.guardMayAct(busy = true, busyForMs = 1_000L, maxBusyMs = 15_000L))
        // 超过兜底时长还没释放：认为那条链已经哑了，守卫接管
        assertTrue(EnginePolicy.guardMayAct(busy = true, busyForMs = 15_000L, maxBusyMs = 15_000L))
        // 没有链在跑
        assertTrue(EnginePolicy.guardMayAct(busy = false, busyForMs = 0L, maxBusyMs = 15_000L))
    }

    @Test
    fun `screen off disconnect needs a tunnel and an elapsed timer`() {
        // 还没到点
        assertFalse(EnginePolicy.shouldDisconnectOnScreenOff(true, false, true, 4 * 60_000L, 5))
        // 到点、还锁着、隧道在：断
        assertTrue(EnginePolicy.shouldDisconnectOnScreenOff(true, false, true, 5 * 60_000L, 5))
        // 中途亮屏了：不断，等下一次锁屏重新计时
        assertFalse(EnginePolicy.shouldDisconnectOnScreenOff(true, true, true, 10 * 60_000L, 5))
        // 本来就没连
        assertFalse(EnginePolicy.shouldDisconnectOnScreenOff(true, false, false, 10 * 60_000L, 5))
        // 功能没开
        assertFalse(EnginePolicy.shouldDisconnectOnScreenOff(false, false, true, 10 * 60_000L, 5))
        // 配置被写成 0 或负数时按 1 分钟算，不会立刻触发也不会永不动手
        assertFalse(EnginePolicy.shouldDisconnectOnScreenOff(true, false, true, 30_000L, 0))
        assertTrue(EnginePolicy.shouldDisconnectOnScreenOff(true, false, true, 60_000L, 0))
    }

    @Test
    fun `direct force stop skips the gentle steps`() {
        assertEquals(
            listOf(EnginePolicy.StopStep.FORCE_STOP),
            EnginePolicy.stopOrder(true, true, true, true, directForceStop = true),
        )
        // 强制停止本身被关掉时，「直接强停」没有可用手段，退回温和顺序
        assertEquals(
            listOf(EnginePolicy.StopStep.BROADCAST, EnginePolicy.StopStep.TILE),
            EnginePolicy.stopOrder(true, false, true, false, directForceStop = true),
        )
        // 直接强停意味着不要留进程：即使开着「保留客户端进程」也放行
        assertTrue(
            EnginePolicy.allowForceStopOnClose(
                forceStopEnabled = true,
                keepClientAlive = true,
                directForceStop = true,
            )
        )
    }

    @Test
    fun `prewarm waits for the close chain and the off-guard window`() {
        fun gate(
            chainRunning: Boolean = false,
            now: Long = 20_000L,
            guardUntil: Long = 0L,
            notBefore: Long = 0L,
            hasTransport: Boolean = false,
            processAlive: Boolean = false,
            sinceForceStopMs: Long = Long.MAX_VALUE,
        ) = EnginePolicy.prewarmGate(
            chainRunning = chainRunning,
            now = now,
            guardUntil = guardUntil,
            notBefore = notBefore,
            hasTransport = hasTransport,
            processAlive = processAlive,
            sinceForceStopMs = sinceForceStopMs,
            forceStopGuardMs = 10_000L,
        )

        // 主链没跑完、守卫还在窗口内：都只是等，不能 bind（bind 会把要抑制的客户端叫醒）
        assertEquals(EnginePolicy.PrewarmGate.WAIT_CHAIN, gate(chainRunning = true))
        assertEquals(EnginePolicy.PrewarmGate.WAIT_GUARD, gate(guardUntil = 25_000L))
        assertEquals(EnginePolicy.PrewarmGate.WAIT_TIME, gate(notBefore = 21_500L))

        // 等待优先于跳过：窗口没过完时，即使隧道已经断了也还是等
        assertEquals(
            EnginePolicy.PrewarmGate.WAIT_GUARD,
            gate(guardUntil = 25_000L, hasTransport = true),
        )

        // 三种「这一轮不该预热」
        assertEquals(EnginePolicy.PrewarmGate.SKIP_TRANSPORT, gate(hasTransport = true))
        assertEquals(EnginePolicy.PrewarmGate.SKIP_ALIVE, gate(processAlive = true))
        assertEquals(
            EnginePolicy.PrewarmGate.SKIP_FORCE_STOP,
            gate(sinceForceStopMs = 3_000L),
        )

        // 都满足才动手
        assertEquals(EnginePolicy.PrewarmGate.GO, gate())
    }

    @Test
    fun `do not re-issue start while the client is still initializing`() {
        // 本轮还没启动过：进程活着也不是「在初始化」，该发就发
        assertFalse(
            EnginePolicy.waitForClientInit(
                alreadyStarted = false,
                sinceStartMs = 2_000L,
                processAlive = true,
                graceMs = 4_000L,
            )
        )
        // 刚启动 2 秒，进程还在：多半正在建隧道，别去打断
        assertTrue(
            EnginePolicy.waitForClientInit(
                alreadyStarted = true,
                sinceStartMs = 2_000L,
                processAlive = true,
                graceMs = 4_000L,
            )
        )
        // 进程已经没了：启动没生效，必须重发
        assertFalse(
            EnginePolicy.waitForClientInit(
                alreadyStarted = true,
                sinceStartMs = 2_000L,
                processAlive = false,
                graceMs = 4_000L,
            )
        )
        // 宽限期已过：客户端真的卡住了，照常重试
        assertFalse(
            EnginePolicy.waitForClientInit(
                alreadyStarted = true,
                sinceStartMs = 4_000L,
                processAlive = true,
                graceMs = 4_000L,
            )
        )
        // 时钟回拨之类的负数不能一直等下去
        assertFalse(
            EnginePolicy.waitForClientInit(
                alreadyStarted = true,
                sinceStartMs = -1_000L,
                processAlive = true,
                graceMs = 4_000L,
            )
        )
    }
    @Test
    fun `process death right after foreground is treated as stale`() {
        // Chrome 从被杀状态重新拉起时，AMS 会先清理上一轮残留记录，回调紧跟在 launch 之后
        assertTrue(
            EnginePolicy.isStaleProcessDeath(
                pkg = "com.android.chrome",
                lastForeground = "com.android.chrome",
                lastForegroundAtMs = 10_000L,
                now = 10_000L,
                windowMs = 3_000L,
            )
        )
        assertTrue(
            EnginePolicy.isStaleProcessDeath(
                pkg = "com.android.chrome",
                lastForeground = "com.android.chrome",
                lastForegroundAtMs = 10_000L,
                now = 12_900L,
                windowMs = 3_000L,
            )
        )
    }

    @Test
    fun `process death long after foreground still counts`() {
        // 用了半分钟再退出：这是真的离开，必须照常关闭
        assertFalse(
            EnginePolicy.isStaleProcessDeath(
                pkg = "com.android.chrome",
                lastForeground = "com.android.chrome",
                lastForegroundAtMs = 10_000L,
                now = 40_000L,
                windowMs = 3_000L,
            )
        )
        // 死的是别的包，不受这个窗口影响
        assertFalse(
            EnginePolicy.isStaleProcessDeath(
                pkg = "com.android.chrome",
                lastForeground = "com.twitter.android",
                lastForegroundAtMs = 10_000L,
                now = 10_500L,
                windowMs = 3_000L,
            )
        )
        // 还没见过前台事件
        assertFalse(
            EnginePolicy.isStaleProcessDeath(
                pkg = "com.android.chrome",
                lastForeground = "com.android.chrome",
                lastForegroundAtMs = 0L,
                now = 10_000L,
                windowMs = 3_000L,
            )
        )
    }

    @Test
    fun `task removal for the app still in front is stale`() {
        // 浏览器开新窗口时旧任务被清理：包名对，但应用还在前台
        assertTrue(EnginePolicy.isStaleTaskRemoval("mark.via", "mark.via"))
    }

    @Test
    fun `task removal after the launcher took over is real`() {
        // 真划掉：桌面的 resume 事件已经到了，它不再是前台
        assertFalse(EnginePolicy.isStaleTaskRemoval("mark.via", "com.android.launcher"))
        assertFalse(EnginePolicy.isStaleTaskRemoval("mark.via", null))
    }

    @Test
    fun `task removal right after we opened the client UI is not the user leaving`() {
        // 拉起 FlClash 界面把目标应用挤下去：包名对、也确实不在前台，但用户没走
        assertTrue(EnginePolicy.isUiInducedTaskRemoval(now = 10_000, uiShownAt = 9_500, windowMs = 6_000))
        // 窗口边界：刚好 6 秒还算，超过就不算了
        assertTrue(EnginePolicy.isUiInducedTaskRemoval(now = 15_500, uiShownAt = 9_500, windowMs = 6_000))
        assertFalse(EnginePolicy.isUiInducedTaskRemoval(now = 15_501, uiShownAt = 9_500, windowMs = 6_000))
        // 这一轮从没打开过界面（uiShownAt=0）：行为和以前完全一致
        assertFalse(EnginePolicy.isUiInducedTaskRemoval(now = 10_000, uiShownAt = 0L, windowMs = 6_000))
    }

    @Test
    fun `launch grace covers a cold start while the process is still alive`() {
        // #30：X 冷启动时 prewarm 已开 VPN，但 aliveTargets 还没写入，看门狗首拍不能误关
        fun grace(
            now: Long = 5_000L,
            pkg: String = "com.twitter.android",
            gracePkg: String? = "com.twitter.android",
            graceUntil: Long = 12_000L,
            processAlive: Boolean = true,
        ) = EnginePolicy.inLaunchGrace(
            now = now,
            gracePkg = gracePkg,
            graceUntil = graceUntil,
            pkg = pkg,
            processAlive = processAlive,
            windowMs = Engine.LAUNCH_GRACE_MS,
        )

        assertTrue(grace())
        // #30 日志里最慢的一轮 prewarm → foreground 是 14 秒，20 秒宽限要盖得住
        assertTrue(grace(now = 14_000L, graceUntil = 20_000L))
        // 前台确立后短期稳定期生效（foreground 后几秒重建任务栈）
        assertTrue(grace(now = 9_000L, graceUntil = 10_000L))
        // 包不对、窗口已过、进程没了、从未设置：一律不拦
        assertFalse(grace(pkg = "com.other.app"))
        assertFalse(grace(now = 12_000L))
        assertFalse(grace(processAlive = false))
        assertFalse(grace(gracePkg = null))
        assertFalse(grace(graceUntil = 0L))
        // 时钟回拨导致剩余时间大于窗口：保守不拦
        assertFalse(grace(now = -5_000L, graceUntil = 12_000L))
    }

    @Test
    fun `launch grace window ignores process list so a just resumed target is not treated as gone`() {
        // 10:44:47 Twitter 刚回到前台（46ms 前），进程表还没刷出来；窗口内不该按「进程没了」关掉
        assertTrue(
            EnginePolicy.inLaunchGraceWindow(
                now = 10_000L,
                gracePkg = "com.twitter.android",
                graceUntil = 15_000L,
                pkg = "com.twitter.android",
                windowMs = Engine.LAUNCH_GRACE_MS,
            )
        )
        // 包不对 / 已过期 / 从未设置：不拦
        assertFalse(
            EnginePolicy.inLaunchGraceWindow(10_000L, "com.twitter.android", 15_000L, "com.other", 20_000L)
        )
        assertFalse(
            EnginePolicy.inLaunchGraceWindow(16_000L, "com.twitter.android", 15_000L, "com.twitter.android", 20_000L)
        )
        assertFalse(
            EnginePolicy.inLaunchGraceWindow(10_000L, null, 15_000L, "com.twitter.android", 20_000L)
        )
        // 时钟回拨导致的超大剩余时间同样不认
        assertFalse(
            EnginePolicy.inLaunchGraceWindow(-2_000L, "com.twitter.android", 15_000L, "com.twitter.android", 20_000L)
        )
    }

    @Test
    fun `watchdog throttles environment reads during fast connecting ticks`() {
        assertTrue(EnginePolicy.shouldRefreshEnv(100_000L, 0L, Engine.ENV_REFRESH_MIN_MS))
        assertFalse(EnginePolicy.shouldRefreshEnv(100_900L, 100_000L, Engine.ENV_REFRESH_MIN_MS))
        assertFalse(EnginePolicy.shouldRefreshEnv(102_400L, 100_000L, Engine.ENV_REFRESH_MIN_MS))
        assertTrue(EnginePolicy.shouldRefreshEnv(102_500L, 100_000L, Engine.ENV_REFRESH_MIN_MS))
        // 时钟回拨时强制刷新一次，别被旧时间戳卡住
        assertTrue(EnginePolicy.shouldRefreshEnv(90_000L, 100_000L, Engine.ENV_REFRESH_MIN_MS))
    }

    @Test
    fun `broadcast is retried once before it is skipped`() {
        // 第一次失败仍要再试：偶发失败（客户端刚启动、recevier 还没注册好）不能当成永久无效
        assertFalse(EnginePolicy.shouldSkipBroadcast(0))
        assertFalse(EnginePolicy.shouldSkipBroadcast(1))
        assertTrue(EnginePolicy.shouldSkipBroadcast(2))
        assertTrue(EnginePolicy.shouldSkipBroadcast(9))
    }

    @Test
    fun `broadcast skip threshold is configurable`() {
        assertFalse(EnginePolicy.shouldSkipBroadcast(1, threshold = 3))
        assertTrue(EnginePolicy.shouldSkipBroadcast(3, threshold = 3))
    }

    @Test
    fun `per app override wins over the global switches`() {
        // 全局禁了 Wi-Fi，但应用单独设成「仅 Wi-Fi」：允许，这是覆盖的意义
        assertTrue(
            EnginePolicy.isNetworkAllowedFor(1, Config.NET_WIFI, allowWifi = false, allowMobile = false)
        )
        // 全局允许 Wi-Fi，应用设成「仅移动数据」：Wi-Fi 下不允许
        assertFalse(
            EnginePolicy.isNetworkAllowedFor(1, Config.NET_MOBILE, allowWifi = true, allowMobile = true)
        )
        assertTrue(
            EnginePolicy.isNetworkAllowedFor(2, Config.NET_MOBILE, allowWifi = true, allowMobile = true)
        )
        // 「都允许」要能突破全局的禁用
        assertTrue(
            EnginePolicy.isNetworkAllowedFor(2, Config.NET_ANY, allowWifi = false, allowMobile = false)
        )
    }

    @Test
    fun `empty or unknown override falls back to global`() {
        assertFalse(
            EnginePolicy.isNetworkAllowedFor(1, Config.NET_FOLLOW, allowWifi = false, allowMobile = true)
        )
        assertFalse(
            EnginePolicy.isNetworkAllowedFor(1, "bogus", allowWifi = false, allowMobile = true)
        )
        // 以太网等未知传输类型沿用原来的「一律允许」
        assertTrue(
            EnginePolicy.isNetworkAllowedFor(3, Config.NET_FOLLOW, allowWifi = false, allowMobile = false)
        )
    }

    @Test
    fun `one allowed target is enough to keep the tunnel`() {
        val overrides = mapOf("only-wifi" to Config.NET_WIFI)
        // Wi-Fi 下：两个都能用
        assertTrue(
            EnginePolicy.anyTargetAllowed(
                1, listOf("only-wifi", "free"), overrides, allowWifi = true, allowMobile = true
            )
        )
        // 移动数据下：只剩 free 能用，仍然允许
        assertTrue(
            EnginePolicy.anyTargetAllowed(
                2, listOf("only-wifi", "free"), overrides, allowWifi = true, allowMobile = true
            )
        )
        // 只剩被限制的那个了，就该断
        assertFalse(
            EnginePolicy.anyTargetAllowed(
                2, listOf("only-wifi"), overrides, allowWifi = true, allowMobile = true
            )
        )
    }

    @Test
    fun `task removal verdict names the condition that blocked it`() {
        fun verdict(
            enabled: Boolean = true,
            featureEnabled: Boolean = true,
            paused: Boolean = false,
            offAppForeground: Boolean = false,
            wifiSuppressed: Boolean = false,
            target: Boolean = true,
            aliveTarget: Boolean = true,
        ) = EnginePolicy.taskRemovalVerdict(
            enabled = enabled,
            featureEnabled = featureEnabled,
            paused = paused,
            offAppForeground = offAppForeground,
            wifiSuppressed = wifiSuppressed,
            target = target,
            aliveTarget = aliveTarget,
        )

        assertEquals(EnginePolicy.TaskRemovalVerdict.HANDLE, verdict())
        assertEquals(EnginePolicy.TaskRemovalVerdict.DISABLED, verdict(enabled = false))
        assertEquals(EnginePolicy.TaskRemovalVerdict.FEATURE_OFF, verdict(featureEnabled = false))
        assertEquals(EnginePolicy.TaskRemovalVerdict.PAUSED, verdict(paused = true))
        assertEquals(
            EnginePolicy.TaskRemovalVerdict.OFF_APP_FOREGROUND,
            verdict(offAppForeground = true),
        )
        assertEquals(
            EnginePolicy.TaskRemovalVerdict.WIFI_SUPPRESSED,
            verdict(wifiSuppressed = true),
        )
        assertEquals(EnginePolicy.TaskRemovalVerdict.NOT_TARGET, verdict(target = false))
        assertEquals(EnginePolicy.TaskRemovalVerdict.NOT_ALIVE, verdict(aliveTarget = false))
    }

    @Test
    fun `the first blocking condition wins so the log only names the real cause`() {
        // 功能没开 + 也不在目标列表：先说「功能没开」，那是用户最该先处理的
        val verdict = EnginePolicy.taskRemovalVerdict(
            enabled = true,
            featureEnabled = false,
            paused = true,
            offAppForeground = false,
            wifiSuppressed = false,
            target = false,
            aliveTarget = false,
        )
        assertEquals(EnginePolicy.TaskRemovalVerdict.FEATURE_OFF, verdict)
    }

    @Test
    fun `every skip reason is a sentence and handle has none`() {
        assertEquals("", EnginePolicy.taskRemovalSkipReason(EnginePolicy.TaskRemovalVerdict.HANDLE))
        EnginePolicy.TaskRemovalVerdict.values()
            .filter { it != EnginePolicy.TaskRemovalVerdict.HANDLE }
            .forEach {
                assertTrue(
                    "$it 应该有说明文案",
                    EnginePolicy.taskRemovalSkipReason(it).isNotBlank(),
                )
            }
    }

    @Test
    fun `client test needs the tunnel to hold before it counts`() {
        // 还没看到隧道：不可能是成功
        assertFalse(EnginePolicy.clientTestStillHolding(0L, 99_999L))
        // 只看到一帧：也不能算。这一帧之后客户端可能两秒就自己退了
        assertFalse(
            EnginePolicy.clientTestStillHolding(
                1_000L,
                1_000L + EnginePolicy.CLIENT_TEST_HOLD_MS - 1,
            ),
        )
        // 连续保持够了才算
        assertTrue(
            EnginePolicy.clientTestStillHolding(
                1_000L,
                1_000L + EnginePolicy.CLIENT_TEST_HOLD_MS,
            ),
        )
    }

    private fun leaving(
        onlyOnWifi: Boolean = true,
        wasOnWifi: Boolean = true,
        nowOnWifi: Boolean = false,
        vpnOn: Boolean = true,
        moduleDriven: Boolean = true,
        offAppOpen: Boolean = false,
        userOff: Boolean = false,
    ) = EnginePolicy.shouldDropAfterLeavingWifiOn(
        onlyOnWifi = onlyOnWifi,
        wasOnWifi = wasOnWifi,
        nowOnWifi = nowOnWifi,
        vpnOn = vpnOn,
        moduleDriven = moduleDriven,
        offAppOpen = offAppOpen,
        userOff = userOff,
    )

    @Test
    fun `leaving the wifi-on network turns the vpn off`() {
        assertTrue(leaving())
    }

    @Test
    fun `staying on the network keeps it on`() {
        // 还在这条网络上：不能关。从 A 换到 B 也是如此——两条都在名单里，
        // 这一拍看到的仍然是「在名单内的网络上」
        assertFalse(leaving(nowOnWifi = true))
        // 第一次跑起来就离开了（模块刚重启，wasOnWifi 是初始值）：不误判成「离开」
        assertFalse(leaving(wasOnWifi = false))
    }

    @Test
    fun `leaving does nothing when the setting is off or the tunnel is not ours`() {
        // 开关没打开：维持原来的「在这条网络上总是开」
        assertFalse(leaving(onlyOnWifi = false))
        // VPN 本来就没开
        assertFalse(leaving(vpnOn = false))
        // 用户自己连的，不是模块拉起的
        assertFalse(leaving(moduleDriven = false))
        // 「打开即关闭」的应用还压着，交给它自己的链路收尾
        assertFalse(leaving(offAppOpen = true))
        // 用户手动关过，本来就该保持断着
        assertFalse(leaving(userOff = true))
    }

    private fun resuming(
        resumeOnLeave: Boolean = true,
        wasOnWifi: Boolean = true,
        nowOnWifi: Boolean = false,
        vpnOn: Boolean = false,
        offAppOpen: Boolean = false,
        userOff: Boolean = false,
    ) = EnginePolicy.shouldStartAfterLeavingWifiOff(
        resumeOnLeave = resumeOnLeave,
        wasOnWifi = wasOnWifi,
        nowOnWifi = nowOnWifi,
        vpnOn = vpnOn,
        offAppOpen = offAppOpen,
        userOff = userOff,
    )

    @Test
    fun `leaving the wifi-off network turns the vpn back on`() {
        assertTrue(resuming())
    }

    @Test
    fun `resume only fires on the transition, not on every tick`() {
        // 还在这条网络上：它是关着的那条，不能开
        assertFalse(resuming(nowOnWifi = true))
        // 上一拍就不在：不是「刚离开」，别在别处打开应用时把它顶起来
        assertFalse(resuming(wasOnWifi = false))
        // 隧道本来就开着，没事可做
        assertFalse(resuming(vpnOn = true))
    }

    @Test
    fun `resume does nothing when the switch is off or the user closed it himself`() {
        // 开关没打开：维持原来的「只在这条网络上关」
        assertFalse(resuming(resumeOnLeave = false))
        // 用户刚在通知栏点掉，不该被我们顶回来
        assertFalse(resuming(userOff = true))
        // 「打开即关闭」的应用还压着
        assertFalse(resuming(offAppOpen = true))
    }

    @Test
    fun `stale active waits out a client that drops and reconnects`() {
        // 刚发现不一致：只记时刻，不清标记
        assertFalse(EnginePolicy.staleActiveExpired(1_000L, 1_000L))
        // 差一秒到点：客户端还有机会自己连回来
        assertFalse(EnginePolicy.staleActiveExpired(20_999L, 1_000L))
        // 撑满 20 秒都看不到隧道：判定陈旧
        assertTrue(EnginePolicy.staleActiveExpired(21_000L, 1_000L))
    }

    @Test
    fun `stale active needs a start mark to count from`() {
        // 0 表示这一拍才刚发现，不能拿一个很大的 now 直接判过期
        assertFalse(EnginePolicy.staleActiveExpired(1_000_000L, 0L))
    }

    @Test
    fun `a tunnel adopted from before this round is not credited to the start mode`() {
        // 隧道在命令发出前就存在（客户端自恢复），模块只是 adopt 补标记：本轮命令没起作用，
        // 不能记成 service/activity 成功——否则客户端被固定到一条虚假的通路上。
        assertFalse(
            EnginePolicy.canAttributeExternalMode(
                pendingMode = "service", firstUp = false, adopted = true,
            )
        )
        assertFalse(
            EnginePolicy.canAttributeExternalMode(
                pendingMode = "activity", firstUp = false, adopted = true,
            )
        )
    }

    @Test
    fun `a service tunnel built this round is credited even when adopted`() {
        // F1 回归：走 service 的客户端（v2rayNG 等）隧道必然由自己的 VpnService 建，
        // 模块不写 active 标记于是必然 adopt。1.11.1 用 adopt 一票否决把所有 service
        // 方式判死，导致每次冷启动都重新探测。只要隧道是本轮从无到有（firstUp），
        // 即使 adopt 也该记住这种方式。
        assertTrue(
            EnginePolicy.canAttributeExternalMode(
                pendingMode = "service", firstUp = true, adopted = true,
            )
        )
        assertTrue(
            EnginePolicy.canAttributeExternalMode(
                pendingMode = "activity", firstUp = true, adopted = true,
            )
        )
    }

    @Test
    fun `non-adopted and no-pending attribution cases`() {
        // always-on 路径没走 adopt：照旧归因
        assertTrue(
            EnginePolicy.canAttributeExternalMode(
                pendingMode = "service", firstUp = true, adopted = false,
            )
        )
        assertTrue(
            EnginePolicy.canAttributeExternalMode(
                pendingMode = "activity", firstUp = false, adopted = false,
            )
        )
        // 没有挂起的方式，本来就无从归因
        assertFalse(
            EnginePolicy.canAttributeExternalMode(pendingMode = null, firstUp = true, adopted = true)
        )
    }

    @Test
    fun `stay-off suppresses auto-start only while the client is alive`() {
        // 进程还活着才是 START_STICKY 自启的源头，压住它，否则关了磁贴服务又回来
        assertTrue(
            EnginePolicy.shouldSuppressClientAfterStayOff(
                clientAlive = true,
                vpnPackage = "com.v2ray.ang.fdroid",
            ),
        )
        // 进程已经退出，没有自启源，压了也是白压
        assertFalse(
            EnginePolicy.shouldSuppressClientAfterStayOff(
                clientAlive = false,
                vpnPackage = "com.v2ray.ang.fdroid",
            ),
        )
        // 没选客户端时 suppress 会被自己挡掉，这里也不必费事
        assertFalse(EnginePolicy.shouldSuppressClientAfterStayOff(clientAlive = true, vpnPackage = ""))
    }

    @Test
    fun `background close arms only when every target left the screen`() {
        val grace = 10_000L
        // 开关关着：不管在不在场都不计时
        assertEquals(0L to false, EnginePolicy.advanceBackgroundClose(false, false, 1_000L, 0L, grace))
        // 目标还在场 / 进程表读不到：清零，不冒险关
        assertEquals(0L to false, EnginePolicy.advanceBackgroundClose(true, true, 1_000L, 5_000L, grace))
        assertEquals(0L to false, EnginePolicy.advanceBackgroundClose(true, null, 1_000L, 5_000L, grace))
        // 第一次发现都退到后台：开始计时
        assertEquals(1_000L to false, EnginePolicy.advanceBackgroundClose(true, false, 1_000L, 0L, grace))
        // 宽限内继续等
        assertEquals(1_000L to false, EnginePolicy.advanceBackgroundClose(true, false, 10_999L, 1_000L, grace))
        // 宽限到点：断开并清零
        assertEquals(0L to true, EnginePolicy.advanceBackgroundClose(true, false, 11_000L, 1_000L, grace))
    }

    @Test
    fun `background close treats visible and foreground services as present`() {
        // 前台、前台服务、锁屏、分屏/小窗/画中画都算在场
        listOf(100, 125, 150, 200).forEach {
            assertTrue("importance=$it should count as present", EnginePolicy.processCountsAsPresent(it))
        }
        // SERVICE(300) / CACHED(400) 才是真的退到后台
        assertFalse(EnginePolicy.processCountsAsPresent(300))
        assertFalse(EnginePolicy.processCountsAsPresent(400))
    }

    @Test
    fun `background close requires the global switch and a whitelisted target`() {
        val targets = setOf("app.on", "app.off")
        val enabled = setOf("app.on")

        // 全局总闸关着：单应用勾了也不生效
        assertFalse(EnginePolicy.backgroundCloseApplies(false, enabled, targets, "app.on"))
        assertFalse(EnginePolicy.backgroundCloseApplies(false, enabled, targets, null))
        // 全局开，最近前台的已勾选：生效
        assertTrue(EnginePolicy.backgroundCloseApplies(true, enabled, targets, "app.on"))
        // 全局开，最近前台未勾选：不生效，即使同组还有已勾选的目标
        assertFalse(EnginePolicy.backgroundCloseApplies(true, enabled, targets, "app.off"))
        // 全局开，名单为空（从未设置过）：默认全部不生效
        assertFalse(EnginePolicy.backgroundCloseApplies(true, emptySet(), targets, "app.on"))
        // 没有最近前台记录：组里有任一已勾选的目标就生效
        assertTrue(EnginePolicy.backgroundCloseApplies(true, enabled, targets, null))
        assertFalse(EnginePolicy.backgroundCloseApplies(true, emptySet(), targets, null))
        // 最近前台不属于这一组：退回组内判断，而不是被别的组带偏
        assertTrue(EnginePolicy.backgroundCloseApplies(true, enabled, targets, "other.pkg"))
        assertFalse(EnginePolicy.backgroundCloseApplies(true, setOf("other.pkg"), targets, "other.pkg"))
        // 组里没有目标：永不生效
        assertFalse(EnginePolicy.backgroundCloseApplies(true, enabled, emptySet(), "app.on"))
    }

    @Test
    fun `background close re-arms when the clock goes backwards`() {
        // 时钟回拨不当作到点，重新以当前时刻为起点
        assertEquals(500L to false, EnginePolicy.advanceBackgroundClose(true, false, 500L, 1_000L, 10_000L))
    }
}
