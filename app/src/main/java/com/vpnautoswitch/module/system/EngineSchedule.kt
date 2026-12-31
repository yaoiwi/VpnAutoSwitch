package com.vpnautoswitch.module.system

import android.content.Context
import com.vpnautoswitch.module.Config

// 时段触发：仅在边界到点时精确重评估，平时由看门狗顺带刷新窗口状态。
// 时段是「环境触发条件」，和指定 Wi-Fi 一样：窗口内没有目标应用也能开 VPN。

/** 当前是否处在时段开启窗口内（含配置开关） */
internal fun Engine.isScheduleActive(cfg: Config): Boolean =
    cfg.scheduleEnabled && scheduleInWindow

/** 有没有任意一个「无目标也要开」的触发条件（Wi-Fi 开启规则 / 时段窗口） */
internal fun Engine.hasIdleTrigger(cfg: Config): Boolean =
    isWifiOnActive(cfg) || isScheduleActive(cfg) || forcedRuleOrNull(cfg) != null

/**
 * 重算当前窗口状态。由看门狗每拍调用，也在边界到点调用。
 *
 * @return 窗口状态是否发生变化（进入或离开）
 */
internal fun Engine.refreshSchedule(ctx: Context, cfg: Config): Boolean {
    val previous = scheduleInWindow
    val now = if (cfg.scheduleEnabled) {
        val (day, minute) = SchedulePolicy.snapshot(System.currentTimeMillis())
        SchedulePolicy.inWindow(day, minute, cfg.scheduleDays, cfg.scheduleStart, cfg.scheduleEnd)
    } else {
        false
    }
    scheduleInWindow = now
    adjustScheduleTimer(ctx, cfg)
    return now != previous
}

/**
 * 安排下一次边界定时。每拍都重排：基于「当前时刻」重算剩余分钟，
 * 到点那一刻 [onScheduleBoundary] 会被触发。配置关掉时撤掉定时器。
 */
internal fun Engine.adjustScheduleTimer(ctx: Context, cfg: Config) {
    val token = ++scheduleToken
    handler.removeCallbacks(scheduleTick)
    if (!cfg.scheduleEnabled) return
    val (day, minute) = SchedulePolicy.snapshot(System.currentTimeMillis())
    val waitMinutes = SchedulePolicy.minutesToBoundary(
        day, minute, cfg.scheduleDays, cfg.scheduleStart, cfg.scheduleEnd,
    )
    handler.postDelayed(scheduleTick, waitMinutes * 60_000L)
    // token 只是占位：重排时旧回调已被 remove，这里自增让任何漏网的旧回调自行作废
    @Suppress("UNUSED_VARIABLE")
    val currentToken = token
}

/** 边界到点：重算窗口，按进入/离开分别动作，然后排下一次 */
internal fun Engine.onScheduleBoundary() {
    val ctx = context() ?: return
    val cfg = ConfigRepo.getOrNull(ctx)
    if (cfg == null) {
        noteConfigMissing(ctx, "schedule")
        return
    }
    if (!cfg.scheduleEnabled) return

    val wasIn = scheduleInWindow
    val (day, minute) = SchedulePolicy.snapshot(System.currentTimeMillis())
    val nowIn = SchedulePolicy.inWindow(
        day, minute, cfg.scheduleDays, cfg.scheduleStart, cfg.scheduleEnd,
    )
    scheduleInWindow = nowIn
    log(ctx, LogCat.NET, "schedule boundary -> ${if (nowIn) "entered" else "left"} window")

    if (automationPaused || !cfg.enabled) {
        adjustScheduleTimer(ctx, cfg)
        return
    }

    if (nowIn && !wasIn) {
        // 进入窗口：和「指定 Wi-Fi 开 VPN」一样，别顶用户手动关、别在关闭应用/关闭网络时开
        val blocked = userOff || wifiSuppressed || offAppForeground != null
        if (!blocked && hasIdleTrigger(cfg)) {
            offToken++
            val group = ruleHit(cfg)
            val effective = if (group == null) cfg else cfg.forClient(group.rule.vpnPackage, group.rule.id)
            if (isNetworkAllowed(effective)) {
                log(ctx, LogCat.NET, "schedule start window -> turn on")
                ensureVpn(ctx, effective, rule = group?.rule)
                startWatchdog()
            }
        }
    } else if (!nowIn && wasIn && cfg.scheduleOffOutside) {
        // 离开窗口且要求「只在这个时段用」：走正常关闭链
        log(ctx, LogCat.NET, "schedule left window -> turn off")
        offToken++
        turnOff("left schedule window")
    }

    adjustScheduleTimer(ctx, cfg)
    publishRuntime(ctx)
}
