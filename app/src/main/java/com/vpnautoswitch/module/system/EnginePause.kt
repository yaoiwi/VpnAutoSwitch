package com.vpnautoswitch.module.system

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.ModuleContract

// 暂停联动：快捷磁贴 / 通知 / 磁贴菜单 / 外部广播
//
// 暂停分两种：手动暂停（一直保持到再次点恢复）和定时暂停（到点自动恢复）。
// 状态存在 Settings.Secure 的一个键里（0 或 1|<到期毫秒>），模块进程重启或开机后
// 也能还原；到期有两条路：AlarmManager 的唤醒闹钟（休眠时也能准点）和事件入口的
// 懒校验（闹钟被 ROM 吞掉、或者模块当时没跑起来时的兜底）。

internal fun Engine.readPaused(ctx: Context): Boolean = PauseStore.read(ctx).paused

/** 读定时暂停的到期时刻；0 表示没有定时（手动暂停） */
internal fun readPausedUntil(ctx: Context): Long = PauseStore.read(ctx).until

/**
 * 开机 / 模块重载时还原暂停状态。
 *
 * 定时暂停在模块没运行期间已经到期的，直接清掉标记恢复自动化；还没到期的
 * 重新排上到期定时器与唤醒闹钟。
 */
internal fun Engine.restorePause(ctx: Context) {
    val state = PauseStore.read(ctx)
    val now = System.currentTimeMillis()
    if (PausePolicy.isExpired(state, now)) {
        PauseStore.write(ctx, PauseState(paused = false))
        automationPaused = false
        pausedUntil = 0L
        log(ctx, LogCat.DIAG, "pause expired while module was not running -> resume")
        return
    }
    automationPaused = state.paused
    pausedUntil = if (state.paused) state.until else 0L
    if (state.paused && state.until > now) schedulePauseExpiry()
}

/**
 * 快捷磁贴 / App 触发的暂停开关。
 *
 * 暂停只停止自动化，不主动断开当前 VPN；恢复时按当前前台与网络规则重新对账。
 */
internal fun Engine.togglePause(ctx: Context) {
    setPauseState(ctx, paused = !automationPaused, until = 0L, label = "tile")
}

/** 暂停指定分钟数；minutes <= 0 表示一直暂停到手动恢复 */
internal fun Engine.pauseFor(ctx: Context, minutes: Int, label: String = "menu") {
    val until = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L
    // 已经暂停时再点「暂停 15 分钟」是重新计时，保持暂停状态不动
    setPauseState(ctx, paused = true, until = until, label = label)
}

/**
 * 写入并应用暂停状态。
 *
 * @param until 定时恢复的墙钟时刻；0 表示不自动恢复
 * @param label 日志里谁触发的（tile / menu / external / timer）
 */
internal fun Engine.setPauseState(ctx: Context, paused: Boolean, until: Long, label: String) {
    val target = if (paused) until.coerceAtLeast(0L) else 0L
    if (!PauseStore.write(ctx, PauseState(paused, target))) {
        log(ctx, LogCat.DIAG, "toggle pause failed: settings write rejected")
        return
    }
    val wasPaused = automationPaused
    automationPaused = paused
    pausedUntil = if (paused) target else 0L
    if (paused) {
        // 丢掉排队中的自动化动作，保持当前 VPN 状态不动。
        // 别清 aliveTargets：暂停期间不处理前台/进程事件，恢复时还要靠它（以及重建）
        // 判断「目标应用还在后台活着、VPN 该留着」，清掉再恢复会把还在用的 VPN 断掉
        offToken++
        startToken++
        // 作废任何排着队的关闭验证链（刚点断开又立刻暂停时，后半段强停不该继续跑）
        offGeneration++
        offToastPending = false
        closeChainRunning = false
        closeChainStartedAt = 0L
        pendingGuard = null
        pendingPrewarm = null
        // 暂停后隧道状态不再由这轮预热决定，旧复查作废
        prewarmToken++
        offGuardToken++
        guardUntil = 0L
        offAppForeground = null
        stopWatchdog()
        if (target > 0L) {
            schedulePauseExpiry()
            log(ctx, LogCat.DIAG, "automation paused by $label until ${target / 1000}s")
        } else {
            cancelPauseExpiry()
            log(ctx, LogCat.DIAG, "automation paused by $label")
        }
    } else {
        cancelPauseExpiry()
        if (wasPaused) {
            log(ctx, LogCat.DIAG, "automation resumed by $label")
            resumeAutomation(ctx)
        }
    }
    publishRuntime(ctx)
}

/**
 * 事件入口的懒校验：定时暂停已经到期就当场清掉状态并返回 true，
 * 由调用方按本次事件（新的前台 / 网络变化 / 时段边界）继续对账。
 *
 * 这里不走 resumeAutomation：那会拿旧前台重新对账，可能把状态往反方向拨一次，
 * 而当前正在处理的这个事件本身就是最新的现场。
 */
internal fun Engine.expirePauseIfDue(ctx: Context): Boolean {
    if (!automationPaused || pausedUntil <= 0L) return false
    if (System.currentTimeMillis() < pausedUntil) return false
    if (!PauseStore.write(ctx, PauseState(paused = false))) return false
    automationPaused = false
    pausedUntil = 0L
    cancelPauseExpiry()
    log(ctx, LogCat.DIAG, "scheduled pause expired -> resume on event")
    // 暂停期间看门狗是停着的；到期后不管这次事件最后走到哪个分支，都要有人继续对账，
    // 同时立刻刷新一次对外状态，别让通知/诊断还挂着「已暂停」
    startWatchdog()
    publishRuntime(ctx)
    return true
}

/** 恢复自动化：重建存活目标后按当前前台 / 网络重新对账，并确保看门狗继续跑 */
private fun Engine.resumeAutomation(ctx: Context) {
    val cfg = ConfigRepo.get(ctx)
    // 暂停期间不处理事件，aliveTargets 可能已经过时：按当前进程表重建一次
    rebuildAliveTargets(ctx, cfg)
    refreshSchedule(ctx, cfg)
    refreshWifiSuppression(ctx, cfg)
    val foreground = lastForeground
    if (foreground != null &&
        foreground != cfg.vpnPackage &&
        isProcessAlive(ctx, foreground)
    ) {
        handleForeground(foreground)
    } else {
        handleNetworkChanged()
    }
    if (!cfg.enabled || !cfg.hasAnyClient()) {
        // 配置本身已停用，不做额外动作
    } else if (aliveTargets.isEmpty() && autoSession &&
        !(hasIdleTrigger(cfg) && isNetworkAllowed(cfg))
    ) {
        turnOff("automation resumed without target")
    } else {
        // 暂停时看门狗已经停掉，恢复后要重新拉起，否则后面不会有人继续对账
        startWatchdog()
    }
}

/** 按当前进程表重建存活目标；读不到进程列表（或列表为空）时保留原集合 */
private fun Engine.rebuildAliveTargets(ctx: Context, cfg: Config) {
    val procs = runningProcesses(ctx)?.takeIf { it.isNotEmpty() } ?: return
    val all = cfg.allTargets()
    val alive = all.filterTo(LinkedHashSet()) { pkg ->
        procs.any { it.processName == pkg || it.processName.startsWith("$pkg:") }
    }
    // 当前前台若是目标也算在内：进程表偶尔落后于前台回调
    lastForeground?.takeIf { it in all }?.let { alive += it }
    aliveTargets.clear()
    aliveTargets.addAll(alive)
}

private fun Engine.schedulePauseExpiry() {
    pauseToken++
    handler.removeCallbacks(pauseTick)
    val delay = pausedUntil - System.currentTimeMillis()
    if (delay <= 0L) {
        handler.post(pauseTick)
    } else {
        handler.postDelayed(pauseTick, delay)
    }
    if (pausedUntil > 0L) schedulePauseAlarm(pausedUntil)
}

private fun Engine.cancelPauseExpiry() {
    pauseToken++
    handler.removeCallbacks(pauseTick)
    cancelPauseAlarm()
}

/**
 * 排一个真正能唤醒设备的闹钟。
 *
 * Handler 的 postDelayed 只在设备醒着时生效：夜里锁屏休眠后到期定时器要等下次
 * 唤醒才跑，「暂停到明早 7 点」就变成「亮屏后才恢复」。AlarmManager 的 RTC_WAKEUP
 * + setAndAllowWhileIdle 才能在 Doze 里叫醒。
 */
private fun Engine.schedulePauseAlarm(triggerAt: Long) {
    val ctx = context() ?: return
    try {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pauseAlarmIntent(ctx))
    } catch (t: Throwable) {
        log(ctx, LogCat.DIAG, "pause alarm schedule failed: ${t.javaClass.simpleName}")
    }
}

/** 接收器晚注册成功时补排一次暂停到期闹钟 */
internal fun Engine.reschedulePauseAlarm() {
    if (automationPaused && pausedUntil > 0L) schedulePauseAlarm(pausedUntil)
}

private fun Engine.cancelPauseAlarm() {
    val ctx = context() ?: return
    try {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(pauseAlarmIntent(ctx))
    } catch (t: Throwable) {
        // 取消失败无影响：到期回调自己会按 pausedUntil 判断是否真的到期
    }
}

private fun Engine.pauseAlarmIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
    ctx,
    0,
    Intent(ModuleContract.ACTION_PAUSE_EXPIRED).setPackage(ctx.packageName),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
)

/** 定时暂停到期：恢复自动化 */
internal fun Engine.onPauseExpired() {
    if (!automationPaused || pausedUntil <= 0L) return
    if (System.currentTimeMillis() < pausedUntil) {
        // 闹钟比到期时刻早了一点点（ROM 的提前唤醒），按剩余时间重排
        schedulePauseExpiry()
        return
    }
    val ctx = context() ?: return
    log(ctx, LogCat.DIAG, "scheduled pause expired -> resume")
    setPauseState(ctx, paused = false, until = 0L, label = "timer")
}
