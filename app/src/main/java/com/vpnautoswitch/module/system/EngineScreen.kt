package com.vpnautoswitch.module.system

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import com.vpnautoswitch.module.ModuleContract

// 锁屏断开：熄屏延时断、亮屏取消、解锁恢复

/**
 * 锁屏后延时断开。
 *
 * 手机放兜里通宵挂着 VPN，流量和电量都在漏。到点先确认屏幕真的还关着，
 * 再用和「划掉任务」同一套关闭链断掉，并置 [screenOffActive] 挡住自动重连。
 *
 * 计时同时走 Handler 和 AlarmManager：屏幕熄灭后设备会进入休眠，Handler 用的
 * uptime 计时会停走，单靠它要等下次亮屏才执行（而亮屏又刚好取消计时）；
 * 唤醒闹钟保证到点把设备叫起来核验一次。
 */
internal fun Engine.onScreenOff(ctx: Context) {
    val cfg = ConfigRepo.get(ctx)
    if (!cfg.enabled || !cfg.disconnectOnScreenOff || !cfg.hasAnyClient()) return
    if (automationPaused || screenOffActive) return
    if (!hasVpnTransport(ctx, fresh = true)) return

    val minutes = cfg.screenOffMinutes.coerceIn(1, SCREEN_OFF_MAX_MINUTES)
    screenOffAt = SystemClock.elapsedRealtime()
    val token = ++screenOffToken
    log(ctx, LogCat.DIAG, "screen off -> disconnect in ${minutes}min")
    handler.postDelayed({
        if (token != screenOffToken) return@postDelayed
        onScreenOffTimeout(ctx)
    }, minutes * 60_000L)
    scheduleScreenOffAlarm(ctx, System.currentTimeMillis() + minutes * 60_000L)
}

/**
 * 锁屏断开到点（Handler 或唤醒闹钟触发）。
 *
 * 重新读配置与现场：这期间可能改了等待时长、关了功能、亮了屏、或隧道已经断开。
 * 闹钟被 ROM 提前唤醒（耗时还不够）时按剩余时间补排，不提前断。
 */
internal fun Engine.onScreenOffTimeout(ctx: Context) {
    if (screenOffAt == 0L || screenOffActive) return
    val current = ConfigRepo.get(ctx)
    val elapsed = SystemClock.elapsedRealtime() - screenOffAt
    val needed = current.screenOffMinutes.coerceIn(1, SCREEN_OFF_MAX_MINUTES) * 60_000L
    if (!current.enabled || !current.disconnectOnScreenOff || automationPaused) {
        clearScreenOffTimer()
        return
    }
    if (isScreenOn(ctx)) {
        // 亮屏广播可能还没到或丢了，这里按取消处理
        clearScreenOffTimer()
        return
    }
    val hasTunnel = hasVpnTransport(ctx, fresh = true)
    if (!shouldDisconnectOnScreenOff(
            enabled = true,
            screenOn = false,
            hasTunnel = hasTunnel,
            elapsedMs = elapsed,
            configuredMinutes = current.screenOffMinutes,
        )
    ) {
        if (!hasTunnel) {
            clearScreenOffTimer()
        } else {
            val remain = (needed - elapsed).coerceAtLeast(1_000L)
            scheduleScreenOffAlarm(ctx, System.currentTimeMillis() + remain)
        }
        return
    }
    log(ctx, LogCat.DIAG, "screen off ${current.screenOffMinutes}min -> off")
    clearScreenOffTimer()
    screenOffActive = true
    turnOff("screen off")
}

/** 作废当前锁屏计时（亮屏 / 配置已不允许 / 隧道已断开时） */
private fun Engine.clearScreenOffTimer() {
    screenOffToken++
    screenOffAt = 0L
    cancelScreenOffAlarm()
}

private fun Engine.screenOffAlarmIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
    ctx,
    2,
    Intent(ModuleContract.ACTION_SCREEN_OFF_TIMEOUT).setPackage(ctx.packageName),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
)

private fun Engine.scheduleScreenOffAlarm(ctx: Context, triggerAtWall: Long) {
    try {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = screenOffAlarmIntent(ctx)
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtWall, intent)
        } catch (t: Throwable) {
            // 部分 ROM 对精确闹钟有限制，退回普通唤醒闹钟（可能被 Doze 延后但不会丢）
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtWall, intent)
        }
    } catch (t: Throwable) {
        // 排闹钟失败仍有 Handler 在亮屏状态下兜底
    }
}

private fun Engine.cancelScreenOffAlarm() {
    val ctx = context() ?: return
    try {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(screenOffAlarmIntent(ctx))
    } catch (t: Throwable) {
        // 取消失败无影响：到点回调会重新核对 screenOffAt / 屏幕状态
    }
}

/** 闹钟接收器晚注册成功时补排一次（先广播后注册的窗口） */
internal fun Engine.rearmScreenOffAlarm() {
    val ctx = context() ?: return
    val started = screenOffAt
    if (started == 0L || screenOffActive) return
    val cfg = ConfigRepo.getOrNull(ctx) ?: return
    val needed = cfg.screenOffMinutes.coerceIn(1, SCREEN_OFF_MAX_MINUTES) * 60_000L
    val elapsed = SystemClock.elapsedRealtime() - started
    val remain = (needed - elapsed).coerceAtLeast(1_000L)
    scheduleScreenOffAlarm(ctx, System.currentTimeMillis() + remain)
}

/**
 * 亮屏：作废还没到点的计时。
 *
 * 已经因为锁屏断开了就保持断开——亮屏多半只是看一眼时间，等解锁（[onScreenUnlocked]）再恢复，
 * 否则每次抬手看表都要重连一次 VPN。
 */
internal fun Engine.cancelScreenOffTimer(ctx: Context) {
    if (screenOffToken == 0 && screenOffAt == 0L) return
    clearScreenOffTimer()
    if (!screenOffActive) log(ctx, LogCat.DIAG, "screen on -> cancel the pending disconnect")
}

/** 解锁：解除锁屏断开状态，目标应用还活着就按原来的规则重新连上 */
internal fun Engine.onScreenUnlocked(ctx: Context) {
    if (!screenOffActive) return
    screenOffActive = false
    val cfg = ConfigRepo.get(ctx)
    if (!cfg.enabled || !cfg.hasAnyClient()) {
        publishRuntime(ctx)
        return
    }
    refreshSchedule(ctx, cfg)
    log(ctx, LogCat.DIAG, "unlocked -> auto connect available again")
    // 走完整对账入口：Wi-Fi 关闭规则、时段窗口、网络类型、电量、手动关闭等闸门都在里面，
    // 不能直接 ensureVpn（那会在关闭 Wi-Fi / 仅充电 / 窗口外把 VPN 顶开，且用错规则组客户端）
    handleNetworkChanged()
    startWatchdog()
    publishRuntime(ctx)
}

internal fun Engine.isScreenOn(ctx: Context): Boolean = try {
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    pm.isInteractive
} catch (t: Throwable) {
    // 读不到就当作亮着：宁可少断一次，也不要在用户正用手机时断开
    true
}

/** 用户是否已经解锁；读不到返回 null（当作「不知道」，不要据此做决定） */
internal fun Engine.isUserUnlocked(ctx: Context?): Boolean? = try {
    (ctx?.getSystemService(Context.USER_SERVICE) as? UserManager)?.isUserUnlocked
} catch (t: Throwable) {
    null
}

/**
 * 解锁完成（FBE 解密之后）。
 *
 * 开机时模块可能比用户解锁早得多，那时拉不起 App 进程，配置一直读不到，
 * 自动化就停在 idle——用户看到的是「重启后第一次打开目标应用没反应」。
 * 这里补一次启动，并把开机期间排队的前台/死亡事件重放掉。
 */
internal fun Engine.onUserUnlocked(ctx: Context) {
    lockedWaitLogged = false
    if (ConfigRepo.getOrNull(ctx) != null) {
        // 配置在锁屏期间已经从镜像拿到了，这里没什么可等的。但解锁前后网络状态
        // 往往变过（Wi-Fi 这时才真正可用），补一次评估，省得规则等到下次切换才认。
        handler.post {
            ConfigRepo.getOrNull(ctx)?.let { refreshSchedule(ctx, it) }
            handleNetworkChanged()
            startWatchdog()
            publishRuntime(ctx)
        }
        return
    }
    log(ctx, LogCat.DIAG, "user unlocked -> retry starting the module app")
    warmupConfig(ctx, 0)
    replayPendingEvents()
    publishRuntime(ctx)
}
