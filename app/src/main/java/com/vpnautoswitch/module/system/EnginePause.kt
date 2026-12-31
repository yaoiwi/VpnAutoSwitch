package com.vpnautoswitch.module.system

import android.content.Context
import android.provider.Settings
import com.vpnautoswitch.module.ModuleContract

// 暂停联动：快捷磁贴 / 通知 / 磁贴菜单 / 外部广播
//
// 暂停分两种：手动暂停（一直保持到再次点恢复）和定时暂停（到点自动恢复）。
// 定时暂停把到期时刻写在 Settings.Secure 里，模块进程重启或开机后也能还原；
// 到期由 handler 定时恢复，重启错过的时间点则在 restorePause() 里直接判定过期。

internal fun Engine.readPaused(ctx: Context): Boolean = try {
    Settings.Secure.getInt(ctx.contentResolver, ModuleContract.PAUSED_KEY, 0) == 1
} catch (t: Throwable) {
    false
}

/** 读定时暂停的到期时刻；0 表示没有定时（手动暂停） */
internal fun readPausedUntil(ctx: Context): Long = try {
    Settings.Secure.getLong(ctx.contentResolver, ModuleContract.PAUSED_UNTIL_KEY, 0L)
} catch (t: Throwable) {
    0L
}

/**
 * 开机 / 模块重载时还原暂停状态。
 *
 * 定时暂停在模块没运行期间已经到期的，直接清掉标记恢复自动化；还没到期的
 * 重新排上到期定时器。
 */
internal fun Engine.restorePause(ctx: Context) {
    val paused = readPaused(ctx)
    val until = readPausedUntil(ctx)
    val now = System.currentTimeMillis()
    if (paused && until > 0L && until <= now) {
        writePauseState(ctx, paused = false, until = 0L)
        automationPaused = false
        pausedUntil = 0L
        log(ctx, LogCat.DIAG, "pause expired while module was not running -> resume")
        return
    }
    automationPaused = paused
    pausedUntil = if (paused) until else 0L
    if (paused && until > now) schedulePauseExpiry()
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
internal fun Engine.pauseFor(ctx: Context, minutes: Int) {
    val until = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L
    // 已经暂停时再点「暂停 15 分钟」是重新计时，保持暂停状态不动
    setPauseState(ctx, paused = true, until = until, label = "menu")
}

/**
 * 写入并应用暂停状态。
 *
 * @param until 定时恢复的墙钟时刻；0 表示不自动恢复
 * @param label 日志里谁触发的（tile / menu / external / timer）
 */
internal fun Engine.setPauseState(ctx: Context, paused: Boolean, until: Long, label: String) {
    if (!writePauseState(ctx, paused, until)) {
        log(ctx, LogCat.DIAG, "toggle pause failed: settings write rejected")
        return
    }
    val wasPaused = automationPaused
    automationPaused = paused
    pausedUntil = if (paused) until else 0L
    if (paused) {
        // 丢掉排队中的自动化动作，保持当前 VPN 状态不动
        offToken++
        startToken++
        aliveTargets.clear()
        offAppForeground = null
        stopWatchdog()
        if (until > 0L) {
            schedulePauseExpiry()
            log(ctx, LogCat.DIAG, "automation paused by $label until ${until / 1000}s")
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

private fun Engine.writePauseState(ctx: Context, paused: Boolean, until: Long): Boolean = try {
    Settings.Secure.putInt(ctx.contentResolver, ModuleContract.PAUSED_KEY, if (paused) 1 else 0)
    Settings.Secure.putLong(
        ctx.contentResolver,
        ModuleContract.PAUSED_UNTIL_KEY,
        if (paused) until else 0L,
    )
    true
} catch (t: Throwable) {
    false
}

/** 恢复自动化：按当前前台 / 网络重新对账，和旧版恢复逻辑保持一致 */
private fun Engine.resumeAutomation(ctx: Context) {
    val cfg = ConfigRepo.get(ctx)
    val foreground = lastForeground
    if (foreground != null &&
        foreground != cfg.vpnPackage &&
        isProcessAlive(ctx, foreground)
    ) {
        handleForeground(foreground)
    } else {
        handleNetworkChanged()
    }
    if (!cfg.enabled || cfg.vpnPackage.isEmpty()) {
        // 配置本身已停用，不做额外动作
    } else if (aliveTargets.isEmpty() && autoSession &&
        !(hasIdleTrigger(cfg) && isNetworkAllowed(cfg))
    ) {
        turnOff("automation resumed without target")
    }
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
}

private fun Engine.cancelPauseExpiry() {
    pauseToken++
    handler.removeCallbacks(pauseTick)
}

/** 定时暂停到期：恢复自动化 */
internal fun Engine.onPauseExpired() {
    if (!automationPaused || pausedUntil <= 0L) return
    if (System.currentTimeMillis() < pausedUntil) {
        schedulePauseExpiry()
        return
    }
    val ctx = context() ?: return
    log(ctx, LogCat.DIAG, "scheduled pause expired -> resume")
    setPauseState(ctx, paused = false, until = 0L, label = "timer")
}
