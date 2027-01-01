package com.vpnautoswitch.module.system

import android.content.Context
import android.os.SystemClock
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.VpnRule
import de.robv.android.xposed.XposedBridge

// 规则描述与运行时快照：只描述状态，不参与控制决策

internal fun Engine.log(ctx: Context?, message: String) {
    XposedBridge.log("[$TAG] $message")
    ModuleLog.append(ctx, message)
}

/** 带类别的日志：行首多一个 `[启动]` 这样的方括号，App 里可以按它筛 */
internal fun Engine.log(ctx: Context?, cat: LogCat, message: String) {
    log(ctx, "[${cat.tag}] $message")
}

/**
 * 日志和界面里怎么称呼一个 Wi-Fi。
 *
 * 默认遮成 `Ho***Fi`，设置里可以关掉脱敏。读配置走后文的 3 秒缓存，不影响日志性能；
 * 匹配逻辑用的仍是原值，这里只决定「写出来长什么样」。
 */
internal fun Engine.ssidForLog(ctx: Context?, ssid: String?): String {
    val full = try {
        ctx != null && ConfigRepo.getOrNull(ctx)?.fullSsid == true
    } catch (t: Throwable) {
        false
    }
    return SsidMask.of(ssid, full)
}

/**
 * 隧道连上的**墙钟**时刻；没连或不知道何时连上时返回 0。
 *
 * [connectedAt] 记的是 elapsedRealtime（不受用户改时间影响，用来算存活时长），
 * 而通知的正计时需要 System.currentTimeMillis()，两者在入口这里换算一次。
 */
private fun Engine.connectedSince(): Long {
    val at = connectedAt
    if (at == 0L) return 0L
    return System.currentTimeMillis() - (SystemClock.elapsedRealtime() - at)
}

/**
 * 一次规则判定的完整结果。
 *
 * [trace] 记的是「哪几项已经排除」——用户看到「该开却没开」时，第一个问题永远是
 * 「是不是被别的规则挡住了」。只给命中项回答不了这个问题。
 */
internal data class RuleVerdict(
    val rule: String,
    val detail: String,
    /** 形如 `已排除：暂停 · Wi-Fi关 · 打开即关闭`；第一项就命中时为空 */
    val trace: String,
)

/** 只描述当前命中的规则，不参与任何控制决策。 */
internal fun Engine.currentRule(cfg: Config): Pair<String, String> {
    val v = judge(cfg, null)
    return v.rule to v.detail
}

/** 判定链的文本：空表示第一项就命中，没有任何条件被排除 */
internal fun ruleTraceText(excluded: List<String>): String =
    if (excluded.isEmpty()) "" else "已排除：" + excluded.joinToString(" · ")

/** 这一拍的现场：组匹配只看 SSID、网络类型、还活着的目标应用和当前前台 */
internal fun Engine.ruleProbe(): RuleProbe {
    val (day, minute) = SchedulePolicy.snapshot(System.currentTimeMillis())
    return RuleProbe(
        ssid = currentSsid,
        isWifi = lastTransport == 1,
        aliveTargets = aliveTargets,
        foreground = lastForeground,
        bssid = currentBssid,
        dayOfWeek = day,
        minuteOfDay = minute,
    )
}

/**
 * 手动指定的规则组对应的 [VpnRule]。
 *
 * - null 表示自动匹配（没有手动指定，或指定的组已被删除 / 停用）
 * - 返回 id 为空串的默认组表示强制默认组
 *
 * 指定的组失效时会顺手把 [forcedRuleId] 清掉，避免界面显示「切到了某组」却一直没生效。
 */
internal fun Engine.forcedRuleOrNull(cfg: Config): VpnRule? {
    val forced = forcedRuleId ?: return null
    if (forced.isEmpty()) return cfg.defaultRule()
    val rule = cfg.rules.firstOrNull { it.id == forced && it.enabled && it.vpnPackage.isNotEmpty() }
    if (rule == null) {
        forcedRuleId = null
        return null
    }
    return rule
}

/**
 * 这一拍驱动引擎的组命中。有手动指定的组时以它为准，否则走自动匹配。
 *
 * 强制默认组返回 null（顶层配置就是它的等效配置），由调用方走默认组逻辑；
 * 判定的「该开」由 [hasIdleTrigger] 与 [judge] 的 forced 分支保证。
 */
internal fun Engine.ruleHit(cfg: Config): GroupHit? {
    if (forcedRuleId == null) return cfg.hitGroup(ruleProbe())
    val rule = forcedRuleOrNull(cfg)
    if (rule == null) return cfg.hitGroup(ruleProbe())
    if (rule.id.isEmpty()) return null
    val fg = lastForeground
    val matched = if (fg != null && fg in rule.targets) {
        listOf(fg)
    } else {
        rule.targets.filter { it in aliveTargets }
    }
    return GroupHit(rule, REASON_FORCED, matched)
}

/**
 * 手动关闭还压不压得住这一拍。
 *
 * [Engine.userOffRule] 为空（单组时代、或用户关的是默认组）时压住全部；
 * 记了组就只压那一组，打开别的组的应用照常连。
 */
internal fun Engine.userOffBlocks(hit: GroupHit?): Boolean {
    if (!userOff) return false
    val blocked = userOffRule ?: return true
    // 默认组的 id 是空串，命不中组时也是 null：两边都按「默认组」比较，
    // 否则默认组里的手动关闭永远压不住默认组的命中
    return (hit?.rule?.id ?: "") == blocked
}

/**
 * 判定链里已经通过的闸门对应的中文简称，用来拼「已排除：…」那一行。
 * 判定顺序本身在 [RuleDecisionEngine] 里，这里只管把步骤翻成诊断文字。
 */
private val TRACE_LABELS: Map<SimGate, String> = mapOf(
    SimGate.ENABLED to "模块开关",
    SimGate.PAUSED to "暂停",
    SimGate.WIFI_OFF to "Wi-Fi关",
    SimGate.LOW_BATTERY to "低电量",
    SimGate.CHARGE_ONLY to "仅充电",
    SimGate.SCHEDULE_OUTSIDE to "时段窗口",
    SimGate.OFF_TARGET to "打开即关闭",
    SimGate.WIFI_ON to "Wi-Fi开",
    SimGate.GLOBAL_SCHEDULE to "时段开",
    SimGate.NETWORK_DISABLED to "网络类型",
    SimGate.MANUAL_OFF to "手动关闭",
)

private fun traceOf(steps: List<SimStep>): String =
    ruleTraceText(steps.dropLast(1).mapNotNull { TRACE_LABELS[it.gate] })

internal fun Engine.judge(cfg: Config, ctx: Context?): RuleVerdict {
    // forcedRuleOrNull 会在手动指定的组失效时顺手清掉 forcedRuleId，所以先取一次
    val forced = if (forcedRuleId == null) null else forcedRuleOrNull(cfg)
    val facts = DecisionFacts(
        transport = lastTransport,
        ssidDisplay = ssidForLog(ctx, currentSsid),
        paused = automationPaused,
        wifiSuppressed = wifiSuppressed,
        batteryLow = isBatteryLowActive(cfg),
        batteryLevel = batteryLevel,
        chargeOnlyBlocked = chargeOnlyBlocked,
        scheduleEnabled = cfg.scheduleEnabled,
        scheduleOffOutside = cfg.scheduleOffOutside,
        inWindow = scheduleInWindow,
        offAppForeground = offAppForeground,
        probe = ruleProbe(),
        forcedRule = forced?.takeIf { it.id.isNotEmpty() },
        forcedDefault = forced != null && forced.id.isEmpty(),
        userOff = userOff,
        userOffRule = userOffRule,
    )
    val outcome = RuleDecisionEngine.decide(cfg, facts)
    return RuleVerdict(outcome.rule, outcome.detail, traceOf(outcome.steps))
}

internal fun Engine.publishRuntime(ctx: Context?) {
    val context = ctx ?: return
    try {
        val cfg = ConfigRepo.get(context)
        val verdict = judge(cfg, context)
        val rule = verdict.rule
        val detail = verdict.detail
        // 这一拍实际该用哪个客户端。多组时顶层 cfg.vpnPackage 只是默认组的：
        // 通知栏的图标、点开的应用、诊断里查的包都得跟着命中组走，否则两个组
        // 用不同客户端时，显示的永远是默认组那个
        val hit = ruleHit(cfg)
        val driving = hit
            ?.let { cfg.forClient(it.rule.vpnPackage, it.rule.id) }
            ?: cfg.forClient(activePkg, activeRuleId)
        // 通知自己按「规则 + 连接状态」去重，成本只有一次 Settings 读取；
        // 放在快照的节流之前，开关刚改完也能立刻生效，不用等下一次状态变化。
        // 用显示版：标记还在、隧道却早就没了的时候要说「未连接」，不能一直挂着「已连接」
        StatusNotification.sync(
            context, driving, rule, detail, connectedSince(), isVpnOnForDisplay(context),
            paused = automationPaused,
        )
        // 对外的状态广播独立于通知开关：Tasker / MacroDroid 靠它触发自动化
        val group = hit?.rule ?: cfg.defaultRule()
        StatusNotification.broadcastState(
            context,
            isVpnOnForDisplay(context),
            rule,
            connectedSince(),
            paused = automationPaused,
            extended = cfg.externalTokenHash.isNotEmpty(),
            pkg = driving.vpnPackage,
            reason = detail,
            groupId = group.id,
            groupName = if (group.id.isEmpty()) "默认组" else group.displayName(),
            forcedGroup = forcedRuleId ?: "auto",
            charging = batteryCharging,
            battery = if (batteryKnown) batteryLevel else -1,
            signKey = cfg.externalTokenHash,
        )

        // 「命中了规则但没连上」时才有必要解释卡在哪。其余时候不去查包和设置，
        // 免得每次心跳都多做几次跨进程调用
        val connected = hasVpnTransport(context)
        val expectedOn = rule == "target" || rule == "wifiOn" || rule == "scheduleOn" ||
            rule == "groupSchedule"
        // 诊断要针对「这一拍该用哪个客户端」：多组时不能拿顶层那个去查事实，
        // 否则报告里说的客户端和实际要拉的根本不是同一个
        val focus = if (expectedOn) driving else cfg
        val readiness = if (expectedOn && !connected) {
            ReadinessPolicy.assess(Packages.factsOf(context, focus.vpnPackage))
        } else {
            ClientReadiness.READY
        }
        val blocked = if (expectedOn && !connected) {
            startBlock(context, focus, readiness, connected)
        } else {
            null
        }

        // 快照里带时间戳，写一次内容就「变」一次；换成自己比对关键字段，
        // 没人看诊断时就不必每次前台回调都写一遍设置
        val blockKey = blocked?.let { "${it.text}/${it.needsUser}" }.orEmpty()
        val key = "$rule|$detail|$verdict.trace|$lastTransport|${lastForeground.orEmpty()}|$blockKey"
        val now = SystemClock.elapsedRealtime()
        if (key == lastRuntimeKey && now - lastRuntimeAt < RUNTIME_REWRITE_MS) return
        lastRuntimeKey = key
        lastRuntimeAt = now
        RuntimeDiagnostics.publishRuntime(
            ctx = context,
            activeRule = rule,
            detail = detail,
            transport = lastTransport,
            foreground = lastForeground,
            blocked = blocked?.text.orEmpty(),
            blockNeedsUser = blocked?.needsUser == true,
            readiness = readiness.name,
            attempt = if (expectedOn && !connected) maxOf(externalAttempts, reapplyCount) else 0,
            trace = verdict.trace,
            // 连上了就不用查设置；只有可能要给「从没连上过」下结论时才读一次，
            // 而且这句写在节流 return 之后，平时根本走不到
            everConnected = connected || ExternalControl.everConnected(context, focus.vpnPackage),
        )
    } catch (t: Throwable) {
        // 诊断失败不能影响控制逻辑
    }
}

/**
 * 「规则要求开、隧道没起来」这一刻的卡点。
 *
 * 冷却与「在等客户端初始化」用的是模块自己的计时字段，不需要重新探测；
 * 「有没有成功连上过」读的是一份很小的设置，查一次够用。
 */
private fun Engine.startBlock(
    ctx: Context,
    cfg: Config,
    readiness: ClientReadiness,
    connected: Boolean,
): BlockMessage? {
    val now = SystemClock.elapsedRealtime()
    val external = ExternalControl.modeOf(ctx, cfg.vpnPackage) != null
    val interval = if (external) EXTERNAL_ONLY_GUARD_MS else REAPPLY_FIRST_MS
    val sinceApply = if (lastApplyAt == 0L) Long.MAX_VALUE else now - lastApplyAt
    return StartBlockPolicy.of(
        BlockInput(
            expectedOn = true,
            vpnConnected = connected,
            readiness = readiness,
            attempts = maxOf(externalAttempts, reapplyCount),
            cooldownMs = (interval - sinceApply).coerceAtLeast(0L),
            waitingClient = externalAttempts > 0 &&
                lastStartAt != 0L &&
                now - lastStartAt < EXTERNAL_INIT_GRACE_MS,
            everConnected = ExternalControl.everConnected(ctx, cfg.vpnPackage),
        ),
    )
}
