package com.vpnautoswitch.module.system

import android.content.Context
import com.vpnautoswitch.module.Config

// 时段触发：仅在边界到点时精确重评估，平时由看门狗顺带刷新窗口状态。
// 时段是「环境触发条件」，和指定 Wi-Fi 一样：窗口内没有目标应用也能开 VPN。

/** 当前是否处在时段开启窗口内（含配置开关） */
internal fun Engine.isScheduleActive(cfg: Config): Boolean =
    cfg.scheduleEnabled && scheduleInWindow

/** 有没有任意一个「无目标也要开」的触发条件（Wi-Fi 开启规则 / 时段窗口 / 时段组） */
internal fun Engine.hasIdleTrigger(cfg: Config): Boolean =
    isWifiOnActive(cfg) || isScheduleActive(cfg) || forcedRuleOrNull(cfg) != null ||
        ruleHit(cfg)?.reason == REASON_SCHEDULE

/** 当前处于时段窗口内的规则组 id，按列表顺序拼成签名；空串表示没有 */
internal fun Engine.groupScheduleKeyAt(cfg: Config, day: Int, minute: Int): String =
    cfg.rules.filter {
        it.enabled && it.vpnPackage.isNotEmpty() && it.scheduleEnabled &&
            SchedulePolicy.inWindow(day, minute, it.scheduleDays, it.scheduleStart, it.scheduleEnd)
    }.joinToString(",") { it.id }

/**
 * 重算当前窗口状态。由看门狗每拍调用，也在边界到点调用。
 *
 * @return 窗口状态是否发生变化（进入或离开）
 */
internal fun Engine.refreshSchedule(ctx: Context, cfg: Config): Boolean {
    val previous = scheduleInWindow
    val previousGroups = groupScheduleKey
    val (day, minute) = SchedulePolicy.snapshot(System.currentTimeMillis())
    scheduleInWindow = if (cfg.scheduleEnabled) {
        SchedulePolicy.inWindow(day, minute, cfg.scheduleDays, cfg.scheduleStart, cfg.scheduleEnd)
    } else {
        false
    }
    groupScheduleKey = groupScheduleKeyAt(cfg, day, minute)
    adjustScheduleTimer(ctx, cfg)
    return scheduleInWindow != previous || groupScheduleKey != previousGroups
}

/**
 * 安排下一次边界定时。每拍都重排：基于「当前时刻」重算剩余分钟，
 * 到点那一刻 [onScheduleBoundary] 会被触发。配置关掉时撤掉定时器。
 */
internal fun Engine.adjustScheduleTimer(ctx: Context, cfg: Config) {
    val token = ++scheduleToken
    val now = System.currentTimeMillis()
    val (day, minute) = SchedulePolicy.snapshot(now)
    val waits = ArrayList<Int>(cfg.rules.size + 1)
    if (cfg.scheduleEnabled) {
        waits += SchedulePolicy.minutesToBoundary(
            day, minute, cfg.scheduleDays, cfg.scheduleStart, cfg.scheduleEnd,
        )
    }
    cfg.rules.forEach { rule ->
        if (rule.enabled && rule.vpnPackage.isNotEmpty() && rule.scheduleEnabled) {
            waits += SchedulePolicy.minutesToBoundary(
                day, minute, rule.scheduleDays, rule.scheduleStart, rule.scheduleEnd,
            )
        }
    }
    if (waits.isEmpty()) return
    val waitMinutes = waits.min()
    // 边界落在整分钟：按「当前分钟已经过了多少秒」扣掉，不然 10:59:30 算出的边界会到 11:00:30 才触发（最多晚 59 秒）
    val delayMs = (waitMinutes * 60_000L - (now % 60_000L)).coerceAtLeast(1_000L)
    // token 校验代替 removeCallbacks：旧回调即使漏网，到点发现 token 变了也会自行作废
    handler.postDelayed({ if (token == scheduleToken) onScheduleBoundary() }, delayMs)
}

/** 边界到点：重算窗口，按进入/离开分别动作，然后排下一次 */
internal fun Engine.onScheduleBoundary() {
    val ctx = context() ?: return
    val cfg = ConfigRepo.getOrNull(ctx)
    if (cfg == null) {
        noteConfigMissing(ctx, "schedule")
        return
    }
    val hasGroupSchedule = cfg.rules.any {
        it.enabled && it.vpnPackage.isNotEmpty() && it.scheduleEnabled
    }
    if (!cfg.scheduleEnabled && !hasGroupSchedule) return

    val wasIn = scheduleInWindow
    val wasGroups = groupScheduleKey
    val (day, minute) = SchedulePolicy.snapshot(System.currentTimeMillis())
    val nowIn = if (cfg.scheduleEnabled) {
        SchedulePolicy.inWindow(day, minute, cfg.scheduleDays, cfg.scheduleStart, cfg.scheduleEnd)
    } else {
        false
    }
    scheduleInWindow = nowIn
    groupScheduleKey = groupScheduleKeyAt(cfg, day, minute)
    if (cfg.scheduleEnabled) {
        log(ctx, LogCat.NET, "schedule boundary -> ${if (nowIn) "entered" else "left"} window")
    }

    if (automationPaused && !expirePauseIfDue(ctx)) {
        adjustScheduleTimer(ctx, cfg)
        return
    }
    if (!cfg.enabled) {
        adjustScheduleTimer(ctx, cfg)
        return
    }

    // 规则组的时段边界：进入时若没有隧道就按命中组拉起，离开时交给看门狗对账
    // （目标应用还在就用原组，不在了就切回默认组或断开）
    if (groupScheduleKey != wasGroups) {
        log(ctx, LogCat.NET, "group schedule -> ${groupScheduleKey.ifEmpty { "-" }}")
        val blocked = userOff || wifiSuppressed || offAppForeground != null
        if (groupScheduleKey.isNotEmpty() && !blocked && !hasVpnTransport(ctx)) {
            val group = ruleHit(cfg)
            val effective = if (group == null) cfg else cfg.forClient(group.rule.vpnPackage, group.rule.id)
            if (isNetworkAllowed(effective)) {
                log(ctx, LogCat.NET, "group schedule start -> turn on")
                ensureVpn(ctx, effective, rule = group?.rule)
                startWatchdog()
            }
        } else {
            startWatchdog()
        }
    }

    if (nowIn && !wasIn && cfg.scheduleEnabled) {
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
