package com.vpnautoswitch.module.system

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.ModuleContract

// 时段触发：仅在边界到点时精确重评估，平时由看门狗顺带刷新窗口状态。
// 时段是「环境触发条件」，和指定 Wi-Fi 一样：窗口内没有目标应用也能开 VPN。

/** 当前是否被全局时段「只在这个时段用」挡住（外面窗口且开启离开即断开） */
internal fun Engine.scheduleBlocksAutoStart(cfg: Config): Boolean =
    scheduleBlocksAutoStart(cfg.scheduleEnabled, cfg.scheduleOffOutside, scheduleInWindow)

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
 * 安排下一次边界定时。每拍先按「当前时刻」重算剩余分钟，到点那一刻
 * [onScheduleBoundary] 会被触发；边界时刻没变时不重复排程。
 * 除了 Handler 还设一个 AlarmManager 唤醒闹钟：设备休眠时 Handler 不走，
 * 时段边界会错过，直到亮屏才补上。配置没有时段时撤掉定时器与闹钟。
 */
internal fun Engine.adjustScheduleTimer(ctx: Context, cfg: Config) {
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
    if (waits.isEmpty()) {
        handler.removeCallbacks(scheduleTick)
        cancelScheduleAlarm()
        scheduleNextAt = 0L
        return
    }
    val waitMinutes = waits.min()
    // 边界落在整分钟：按「当前分钟已经过了多少秒」扣掉，不然 10:59:30 算出的边界会到 11:00:30 才触发（最多晚 59 秒）
    val delayMs = (waitMinutes * 60_000L - (now % 60_000L)).coerceAtLeast(1_000L)
    val triggerAt = now + delayMs
    if (triggerAt == scheduleNextAt) return
    scheduleNextAt = triggerAt
    // 先撤掉旧的 Handler 回调：每次刷新都 post 新闭包会在反复刷新时越积越多
    handler.removeCallbacks(scheduleTick)
    handler.postDelayed(scheduleTick, delayMs)
    scheduleScheduleAlarm(ctx, triggerAt)
}

/** 排一个休眠时也能唤醒设备的时段边界闹钟 */
private fun Engine.scheduleScheduleAlarm(ctx: Context, triggerAt: Long) {
    try {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, scheduleAlarmIntent(ctx))
    } catch (t: Throwable) {
        log(ctx, LogCat.DIAG, "schedule alarm failed: ${t.javaClass.simpleName}")
    }
}

private fun Engine.cancelScheduleAlarm() {
    val ctx = context() ?: return
    try {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(scheduleAlarmIntent(ctx))
    } catch (t: Throwable) {
        // 取消失败无影响：到点回调会重新计算窗口
    }
}

private fun Engine.scheduleAlarmIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
    ctx,
    1,
    Intent(ModuleContract.ACTION_SCHEDULE_BOUNDARY).setPackage(ctx.packageName),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
)

/** 接收器晚注册成功时补排一次闹钟与定时器 */
internal fun Engine.rearmScheduleBoundary(ctx: Context) {
    val cfg = ConfigRepo.getOrNull(ctx) ?: return
    scheduleNextAt = 0L
    adjustScheduleTimer(ctx, cfg)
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
    if (!cfg.enabled || !cfg.hasAnyClient()) {
        adjustScheduleTimer(ctx, cfg)
        return
    }
    // 锁屏断开到点后保持断开，等用户解锁再恢复；时段边界不能绕过它把 VPN 拉回来
    if (screenOffActive) {
        adjustScheduleTimer(ctx, cfg)
        return
    }
    // 休眠期间可能换了网络，命中「关闭 Wi-Fi」时按当下网络重算一次
    refreshWifiSuppression(ctx, cfg)

    // 这一拍命中哪一组、有没有被压住，两个分支共用一份判断：
    // 手动关闭只压住被关的那一组（[userOffBlocks]），全局「离开时段就断开」
    // 在窗口外对所有组都生效
    val hit = ruleHit(cfg)
    val outsideGlobal = cfg.scheduleEnabled && cfg.scheduleOffOutside && !nowIn
    val blocked = userOffBlocks(hit) || wifiSuppressed || offAppForeground != null || outsideGlobal

    // 规则组的时段边界：进入时若没有隧道就按命中组拉起，离开时交给看门狗对账
    // （目标应用还在就用原组，不在了就切回默认组或断开）
    if (groupScheduleKey != wasGroups) {
        log(ctx, LogCat.NET, "group schedule -> ${groupScheduleKey.ifEmpty { "-" }}")
        if (groupScheduleKey.isNotEmpty() && !blocked && !hasVpnTransport(ctx)) {
            val group = hit
            val effective = if (group == null) cfg else cfg.forClient(group.rule.vpnPackage, group.rule.id)
            val targets = if (group == null) aliveTargets else group.matched.toSet()
            if (targets.isEmpty() || anyTargetAllowedOnNetwork(effective, targets)) {
                log(ctx, LogCat.NET, "group schedule start -> turn on")
                offToken++
                ensureVpn(ctx, effective, rule = group?.rule)
                startWatchdog()
            }
        } else {
            startWatchdog()
        }
    }

    if (nowIn && !wasIn && cfg.scheduleEnabled) {
        // 进入窗口：和「指定 Wi-Fi 开 VPN」一样，别顶用户手动关、别在关闭应用/关闭网络时开
        if (!blocked && hasIdleTrigger(cfg)) {
            offToken++
            val group = hit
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

    scheduleNextAt = 0L
    adjustScheduleTimer(ctx, cfg)
    publishRuntime(ctx)
}
