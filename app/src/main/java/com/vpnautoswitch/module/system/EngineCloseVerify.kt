package com.vpnautoswitch.module.system

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import com.vpnautoswitch.module.BuildConfig
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.ModuleContract
import de.robv.android.xposed.XposedBridge

/** 每 400ms 看一次隧道是否断开，最多等 [deadlineMs]，避免固定 sleep 白等 */
internal fun Engine.awaitDown(
    ctx: Context,
    expectedPackage: String,
    generation: Int,
    deadlineMs: Long,
    onDone: (Boolean) -> Unit,
) {
    val startedAt = SystemClock.elapsedRealtime()
    val poll = object : Runnable {
        override fun run() {
            if (!closeChainValid(ctx, expectedPackage, generation)) return
            if (!hasVpnTransport(ctx, fresh = true)) {
                onDone(true)
                return
            }
            if (SystemClock.elapsedRealtime() - startedAt >= deadlineMs) {
                onDone(false)
                return
            }
            handler.postDelayed(this, 400L)
        }
    }
    handler.postDelayed(poll, 400L)
}

internal fun Engine.verifyOffStep(
    ctx: Context,
    expectedPackage: String,
    generation: Int,
    allowActivity: Boolean,
    plan: List<EnginePolicy.StopStep>,
) {
    if (!closeChainValid(ctx, expectedPackage, generation)) return
    val cfg = ConfigRepo.get(ctx)
    if (!hasVpnTransport(ctx, fresh = true)) {
        noteVpnDown(ctx)
        log(ctx, LogCat.STOP, "verify: vpn is down")
        endCloseChain(ctx, generation)
        return
    }

    // 2) 客户端导出的 STOP_CLASH 入口
    if (allowActivity && EnginePolicy.StopStep.ACTIVITY in plan &&
        cfg.allowVpnUi && expectedPackage.isNotEmpty() &&
        ExternalControl.stop(ctx, expectedPackage)
    ) {
        awaitDown(ctx, expectedPackage, generation, 2_500L) { down ->
            if (down) {
                noteVpnDown(ctx)
                log(ctx, LogCat.STOP, "verify: vpn is down (client stop activity)")
                endCloseChain(ctx, generation)
            } else {
                verifyOffStep(ctx, expectedPackage, generation, false, plan)
            }
        }
        return
    }

    // 3) 快捷磁贴。磁贴是切换语义：主链点完还没生效，关后守卫再点一次就把它又打开了，
    //    所以这里的第二次点击必须挡掉，宁可直接进强停。
    val now = SystemClock.elapsedRealtime()
    val tileAllowed = EnginePolicy.tileToggleAllowed(
        now = now,
        lastToggleAt = lastTileToggleAt,
        guardMs = TILE_TOGGLE_GUARD_MS,
    )
    if (EnginePolicy.StopStep.TILE in plan && !tileAllowed) {
        log(
            ctx,
            "verify: tile toggled ${now - lastTileToggleAt}ms ago, " +
                "skip the second toggle (would turn the vpn back on)",
        )
    }
    val tile = if (EnginePolicy.StopStep.TILE in plan && tileAllowed) {
        QuickTiles.find(ctx, expectedPackage)
    } else {
        null
    }
    if (tile != null) {
        if (QuickTiles.click(ctx, tile)) {
            lastTileToggleAt = now
            // 磁贴生效通常是即时的，1.2 秒还没断就说明这次点击没被采纳，
            // 再等下去只是白拖关闭时间（原来 2 秒，加上前面的广播就是 3 秒）
            awaitDown(ctx, expectedPackage, generation, 1_200L) { down ->
                if (down) {
                    noteVpnDown(ctx)
                    log(ctx, LogCat.STOP, "verify: vpn is down (qs tile)")
                    endCloseChain(ctx, generation)
                } else {
                    finishVerifyOff(ctx, expectedPackage, generation, 0, plan)
                }
            }
            return
        }
        // 磁贴存在但点不动（ROM 限制 / 磁贴未启用）：继续走后面的手段，但留个记录，
        // 否则日志里只会看到「温和手段没关掉」，查不出是哪一步失效
        log(ctx, LogCat.STOP, "verify: 快捷磁贴点击未生效，继续下一种手段")
    }
    finishVerifyOff(ctx, expectedPackage, generation, 0, plan)
}

/**
 * 强制停止客户端。
 *
 * 有些设备上进程被杀了，VPN 网络还要几秒才真正消失；以前只查一次就下结论，
 * 日志里会出现「still up after force stop」但其实马上就断了。现在分批复查，
 * 仍然连着就再停一次，最多三次，最后如实报告。
 */
internal fun Engine.finishVerifyOff(
    ctx: Context,
    expectedPackage: String,
    generation: Int,
    attempt: Int,
    plan: List<EnginePolicy.StopStep>,
) {
    if (!closeChainValid(ctx, expectedPackage, generation)) return
    val cfg = ConfigRepo.get(ctx)
    if (!hasVpnTransport(ctx, fresh = true)) {
        noteVpnDown(ctx)
        log(
            ctx,
            if (attempt == 0) "verify: vpn is down" else "verify: disconnected after force stop"
        )
        endCloseChain(ctx, generation)
        return
    }

    // 强停之前，先让客户端自己把 VpnService 停掉。onDestroy 里它会走自己的
    // 断流与清理，比杀进程温和；更要紧的是——进程被杀而 VPN 会话还登记在
    // system_server 时，会话会立刻被重新 bind，进程原地复活
    // （日志 15:34:05「still up after force stop, app alive=true」就是这个来回）。
    if (attempt == 0 && !stopServiceTried && expectedPackage.isNotEmpty()) {
        stopServiceTried = true
        if (ExternalControl.stopVpnService(ctx, expectedPackage)) {
            log(ctx, LogCat.STOP, "verify: 先停客户端 VpnService，等它自己断开")
            handler.postDelayed({
                if (!closeChainValid(ctx, expectedPackage, generation)) return@postDelayed
                if (!hasVpnTransport(ctx, fresh = true)) {
                    noteVpnDown(ctx)
                    log(ctx, LogCat.STOP, "verify: vpn is down (VpnService stopped)")
                    endCloseChain(ctx, generation)
                } else {
                    finishVerifyOff(ctx, expectedPackage, generation, attempt, plan)
                }
            }, STOP_SERVICE_WAIT_MS)
            return
        }
    }

    if (EnginePolicy.StopStep.FORCE_STOP !in plan ||
        !cfg.forceStopVpn || expectedPackage.isEmpty()
    ) {
        // 「保留客户端进程」时上面只跑了温和手段；确实关不掉才允许强停一次，
        // 宁可让进程被杀，也不能出现「点了断开、VPN 还连着」。
        // 用户手动连的那条例外：那是他自己的连接，杀掉客户端属于越权。
        if (cfg.keepClientAlive && cfg.forceStopVpn && expectedPackage.isNotEmpty() &&
            chainForceStopAllowed
        ) {
            log(ctx, LogCat.STOP, "verify: 温和手段没关掉，改为强制停止（稍后会重新预热进程）")
            finishVerifyOff(
                ctx, expectedPackage, generation, attempt,
                listOf(EnginePolicy.StopStep.FORCE_STOP),
            )
            return
        }
        log(ctx, LogCat.STOP, "verify: vpn still up, no further step allowed")
        endCloseChain(ctx, generation)
        return
    }
    if (attempt >= MAX_FORCE_STOP_ATTEMPTS) {
        log(ctx, LogCat.STOP, "verify: still up after $attempt force stops, giving up")
        RuntimeDiagnostics.publishFailure(ctx, "stop", expectedPackage, attempt)
        endCloseChain(ctx, generation)
        return
    }

    // 少数 ROM / 客户端会把 always-on 又写回来，动手前再清一次
    VpnSwitcher.clearIfPointsTo(ctx, expectedPackage)

    log(
        ctx,
        "verify: vpn still up -> force stop $expectedPackage " +
            "(${attempt + 1}/$MAX_FORCE_STOP_ATTEMPTS)"
    )
    val ok = forceStop(ctx, expectedPackage)
    if (!ok) {
        endCloseChain(ctx, generation)
        return
    }
    lastForceStopAt = SystemClock.elapsedRealtime()
    lastForceStopPkg = expectedPackage
    // 这里**不要**立刻 unstop：stopped 标记会阻止系统再次 bind 它的 VpnService，
    // 正是我们想要的「关掉就真的关掉」。下次需要启动时 ensureVpn 会再清除。
    Packages.forget(expectedPackage)
    // 下面这 6 秒是关键：force-stop 不拦 bind，Vpn 的 ServiceConnection 或客户端自己的
    // 前台服务会立刻把它拉回来（日志 15:50:35 → 15:50:38 的 came back，以及那个
    // 「正在启动服务」提示都出在这里）。窗口内让 ActiveServices 的入口直接拒绝启动。
    ClientStartGuard.suppress(
        expectedPackage,
        SystemClock.elapsedRealtime(),
        CLIENT_START_GUARD_MS,
    )
    log(
        ctx,
        "force stopped, stopped-state kept (will clear before next start), " +
            "client starts blocked for ${CLIENT_START_GUARD_MS}ms",
    )

    handler.postDelayed({
        if (!closeChainValid(ctx, expectedPackage, generation)) return@postDelayed
        if (!hasVpnTransport(ctx, fresh = true)) {
            // 这里以前只打了日志、没走 noteVpnDown，「VPN 已关闭」就永远弹不出来：
            // 强停这条路是绝大多数关闭的终点（17:49:58、17:53:37 都是），
            // 结果只有走磁贴 / 广播成功的少数情况才有提示。
            noteVpnDown(ctx)
            log(ctx, LogCat.STOP, "verify: disconnected after force stop")
            endCloseChain(ctx, generation)
        } else {
            // 强停后隧道还在：多半是 VPN 会话没拆完，system_server 又把客户端的
            // VpnService bind 了起来（进程原地复活）。不是「没杀掉」，只能再停一次。
            val alive = isProcessAlive(ctx, expectedPackage)
            log(
                ctx,
                "verify: 强停后隧道还在，" +
                    if (alive) "客户端已被系统重新拉起 -> 再停一次"
                    else "进程已结束 -> 再停一次",
            )
            finishVerifyOff(ctx, expectedPackage, generation, attempt + 1, plan)
        }
    }, FORCE_STOP_RECHECK_MS + attempt * 400L)
}

internal fun Engine.forceStop(ctx: Context, pkg: String): Boolean = try {
    val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    am.javaClass.getMethod("forceStopPackage", String::class.java).invoke(am, pkg)
    true
} catch (t: Throwable) {
    log(ctx, LogCat.STOP, "force stop failed: $t")
    RuntimeDiagnostics.publishFailure(ctx, "forceStop", pkg, 0)
    false
}

/**
 * 当前有没有 VPN 隧道。
 *
 * 默认带 400ms 记忆：一拍看门狗里 `logForeground` / `ensureVpn` / 结尾复查会各问一次，
 * 每次都遍历 allNetworks 再逐个跨进程取 capabilities，纯属重复劳动。
 * 关闭链里判断「到底断开没有」的地方传 `fresh = true`，宁可多查一次也不能看旧值。
 */
internal fun Engine.hasVpnTransport(ctx: Context, fresh: Boolean = false): Boolean {
    val now = SystemClock.elapsedRealtime()
    if (!fresh && now - transportAt in 0..TRANSPORT_MEMO_MS) return transportValue
    val value = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.allNetworks.any { network ->
            cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    } catch (t: Throwable) {
        true
    }
    transportAt = now
    transportValue = value
    return value
}

/**
 * 「VPN 现在是开着的吗」。
 *
 * 接管标记和隧道任一成立就算开。只看 [VpnSwitcher.isActive] 会把客户端自己连上的隧道
 * 当成关着——切到关闭规则的 Wi-Fi 后模块什么都不做，VPN 一直挂着（#20）；
 * 反过来只看隧道，又会在「刚断开、标记还没清」的那一拍判成开着。
 *
 * 注意别拿它当「模块有没有接管」用：`VpnSwitcher.enable / disable` 里判断要不要记录、
 * 恢复用户原始的 always-on 设置，读的必须是 [VpnSwitcher.isActive]。
 */
internal fun Engine.isVpnOn(ctx: Context, fresh: Boolean = false): Boolean =
    VpnSwitcher.isActive(ctx.contentResolver) || hasVpnTransport(ctx, fresh)

/**
 * 通知和磁贴用的「VPN 开着吗」。
 *
 * [isVpnOn] 是「标记或隧道」，宁可认为开着：控制逻辑用它不会误关东西。但拿它当显示
 * 判据就不对了——用户手动在客户端里断开之后，标记还留着，通知会一直写「已连接」。
 *
 * 刚发起连接的那十几秒例外：隧道还没起来是正常的，否则每次开 VPN 通知都要先闪一下
 * 「未连接」再变回「已连接」。
 */
internal fun Engine.isVpnOnForDisplay(ctx: Context): Boolean {
    if (hasVpnTransport(ctx)) return true
    val startedAt = connectStartedAt
    return startedAt != 0L &&
        SystemClock.elapsedRealtime() - startedAt < EnginePolicy.DISPLAY_CONNECTING_MS
}

/**
 * 清掉「标记说开着、隧道却早没了」的陈旧状态。
 *
 * 只在 [hasVpnTransport] 明确为 false 时计数：它查不到网络信息时会返回 true，
 * 这时什么都不做，宁可让标记留着。连接窗口内（[connectStartedAt] 非 0）同样不算，
 * 免得把正在建的隧道判死。撑过 [EnginePolicy.STALE_ACTIVE_MS] 才清。
 */
internal fun Engine.sweepStaleActive(ctx: Context) {
    if (!VpnSwitcher.isActive(ctx.contentResolver) || connectStartedAt != 0L) {
        staleActiveSince = 0L
        return
    }
    if (hasVpnTransport(ctx)) {
        staleActiveSince = 0L
        return
    }
    val now = SystemClock.elapsedRealtime()
    if (staleActiveSince == 0L) {
        staleActiveSince = now
        return
    }
    if (!EnginePolicy.staleActiveExpired(now, staleActiveSince)) return
    staleActiveSince = 0L
    VpnSwitcher.markIdle(ctx)
    log(
        ctx,
        LogCat.DIAG,
        "active flag cleared: marked on but no tunnel for " +
            "${EnginePolicy.STALE_ACTIVE_MS / 1000}s (client dropped it itself)",
    )
}

internal fun Engine.toast(ctx: Context, message: String, enabled: Boolean) {
    if (!enabled) return
    // 调用方可能已经用 moduleFormat 翻过（带变量的句子）；查不到译文时原样返回，不会二次替换
    val text = moduleText(ctx, message)
    try {
        Handler(Looper.getMainLooper()).post {
            try {
                Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show()
            } catch (t: Throwable) {
                XposedBridge.log("[$TAG] toast failed: $t")
            }
        }
    } catch (t: Throwable) {
        XposedBridge.log("[$TAG] toast post failed: $t")
    }
}

