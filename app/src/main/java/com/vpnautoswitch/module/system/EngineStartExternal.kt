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
import com.vpnautoswitch.module.VpnRule
import de.robv.android.xposed.XposedBridge

/**
 * 让客户端自己启动 VPN（Clash 系导出的 `ACTION_START_CLASH` 入口）。
 * @return 是否已经发起（发起了就不再重复写 always-on 设置）
 */
internal fun Engine.tryExternalStart(ctx: Context, cfg: Config, now: Long): Boolean {
    if (cfg.vpnPackage.isEmpty()) return false
    if (externalAttempts >= MAX_EXTERNAL_ATTEMPTS) return false
    if (!cooldownReady(now, lastExternalAt, EXTERNAL_COOLDOWN_MS)) return false
    // 先给 always-on 一次机会，别一上来就拉 Activity
    if (reapplyCount < 1) return false

    // 记「实际走通的方式」而不是一律 activity：FlClash 没有 START_CLASH，
    // 这条路径实际只是启动了 VpnService（日志 03:12:23 → 03:12:28 就是这么连上的），
    // 记错之后下一轮会去弹它的界面。
    val mode = ExternalControl.startMode(ctx, cfg.vpnPackage)
    if (mode == null) {
        externalAttempts = MAX_EXTERNAL_ATTEMPTS
        return false
    }
    externalAttempts++
    lastExternalAt = now
    markPendingExternalMode(mode)
    log(ctx, LogCat.START, "always-on did not connect -> external control START (via $mode)")
    return true
}

/**
 * always-on 设置生效了但隧道起不来时，改为点 VPN 客户端自己的快捷磁贴。
 * @return 是否已经点了磁贴（点了就不再重复写设置）
 */
internal fun Engine.tryQuickTile(ctx: Context, cfg: Config, now: Long): Boolean {
    if (tileAttempts >= MAX_TILE_ATTEMPTS) return false
    if (!cooldownReady(now, lastTileClickAt, TILE_COOLDOWN_MS)) return false

    val tile = QuickTiles.find(ctx, cfg.vpnPackage)
    if (tile == null) {
        if (tileAttempts == 0) {
            log(ctx, LogCat.START, "${cfg.vpnPackage} has no QS tile, cannot auto start it")
        }
        tileAttempts = MAX_TILE_ATTEMPTS
        return false
    }

    lastTileClickAt = now
    tileAttempts++
    log(ctx, LogCat.START, "always-on did not connect, click QS tile (attempt $tileAttempts)")
    return QuickTiles.click(ctx, tile)
}

/**
 * 记一次「这一轮没能把 VPN 弄起来」。
 *
 * 除了计数，还要在第一次攒够次数时给出**归因**：系统拒绝、进程没留住、
 * 进程在但没隧道、还是这个客户端从没成功连过。以前只有一句「不响应系统常驻 VPN，
 * 也点不了快捷磁贴」，用户照那句去放开自启和电池优化，实际原因却可能是
 * 「从来没授权过」——方向完全错了。
 *
 * 归因查询（PackageManager + Settings）只在提示那一刻做一次，不进重试循环。
 */
internal fun Engine.noteFailure(ctx: Context, cfg: Config, hint: String? = null) {
    failureStreak++
    if (!failureLogged && failureStreak >= FAILURE_HINT_AT) {
        failureLogged = true
        val now = SystemClock.elapsedRealtime()
        val facts = Packages.factsOf(ctx, cfg.vpnPackage)
        val readiness = ReadinessPolicy.assess(facts)
        val outcome = freshStartOutcome(now)
        val everConnected = ExternalControl.everConnected(ctx, cfg.vpnPackage)
        val cause = FailureCausePolicy.classify(readiness, outcome, everConnected)
        val text = FailureCausePolicy.describe(
            cause,
            CauseContext(
                label = ClientRecipes.labelOf(cfg.vpnPackage),
                readiness = readiness,
                attempts = maxOf(externalAttempts, reapplyCount),
                clientMode = ExternalControl.modeOf(ctx, cfg.vpnPackage).orEmpty(),
                outcome = outcome,
                everConnected = everConnected,
            ),
        )
        RuntimeDiagnostics.publishFailure(
            ctx = ctx,
            stage = "enable",
            vpnPackage = cfg.vpnPackage,
            failureStreak = failureStreak,
            cause = cause.name,
            hint = hint ?: text,
        )
        log(ctx, LogCat.START, hint ?: "已连续 $failureStreak 次没能建立 VPN：$text")
    } else {
        // 每轮都要留一条记录：自检里「最近失败」的时间和次数靠它
        RuntimeDiagnostics.publishFailure(ctx, "enable", cfg.vpnPackage, failureStreak)
    }
}

