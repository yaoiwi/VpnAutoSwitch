package com.vpnautoswitch.module.system

import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.VpnRule

/**
 * 判定链的输入：把「此刻现场」翻译成一组明确的事实，由调用方负责填。
 *
 * 引擎从自己的状态字段填，模拟器从用户填的表单推导填；判定顺序、命中规则与
 * 展示文案只在 [RuleDecisionEngine] 里维护一份。
 */
internal data class DecisionFacts(
    /** 0 未知 / 1 Wi-Fi / 2 移动数据 / 3 其他，与引擎的 lastTransport、SimInput.transport 一致 */
    val transport: Int,
    /** 展示用的 SSID（引擎已按配置脱敏，模拟器用原值）；null 表示没有可展示的 Wi-Fi */
    val ssidDisplay: String?,
    val paused: Boolean,
    val wifiSuppressed: Boolean,
    val batteryLow: Boolean,
    val batteryLevel: Int,
    val chargeOnlyBlocked: Boolean,
    val scheduleEnabled: Boolean,
    val scheduleOffOutside: Boolean,
    val inWindow: Boolean,
    val offAppForeground: String?,
    val probe: RuleProbe,
    /** 手动指定的规则组（非默认组）；null 表示没有手动指定 */
    val forcedRule: VpnRule? = null,
    /** 手动指定的是默认组 */
    val forcedDefault: Boolean = false,
    val userOff: Boolean = false,
    /** 手动关闭压住的是哪一组；null 表示压住全部（单组时代的语义） */
    val userOffRule: String? = null,
)

/**
 * 引擎判定链的唯一实现（纯函数）。
 *
 * 真实引擎（[Engine.judge]）和规则模拟器（[RuleSimulator]）都走这里：两边的
 * 判定顺序、每一步的文案、哪一步通过哪一步命中只维护一份。2.2.1 修的模拟器
 * 偏差（把全部目标应用当成在场）就是两份实现各自演化的结果，以后不要再复制。
 */
internal object RuleDecisionEngine {

    fun decide(cfg: Config, facts: DecisionFacts): SimOutcome {
        val steps = ArrayList<SimStep>(8)
        fun end(rule: String, detail: String, gate: SimGate, arg: String = ""): SimOutcome {
            steps += SimStep(gate, arg)
            return SimOutcome(rule, steps.toList(), detail)
        }

        if (!cfg.enabled || !cfg.hasAnyClient()) {
            return SimOutcome("disabled", listOf(SimStep(SimGate.DISABLED)), "模块已关闭或未选择 VPN 客户端")
        }
        steps += SimStep(SimGate.ENABLED)
        if (facts.paused) {
            return end("paused", "快捷磁贴已暂停自动联动", SimGate.PAUSED)
        }
        steps += SimStep(SimGate.PAUSED)
        if (facts.wifiSuppressed) {
            val display = facts.ssidDisplay
            return end(
                "wifiOff",
                display?.let { "Wi-Fi \"$it\" 命中关闭规则" } ?: "命中关闭 Wi-Fi 规则",
                SimGate.WIFI_OFF,
                display.orEmpty(),
            )
        }
        steps += SimStep(SimGate.WIFI_OFF)
        if (cfg.batteryLowEnabled && facts.batteryLow) {
            return end(
                "batteryLow",
                "电量 ${facts.batteryLevel}% 偏低，保持断开",
                SimGate.LOW_BATTERY,
                facts.batteryLevel.toString(),
            )
        }
        steps += SimStep(SimGate.LOW_BATTERY)
        if (cfg.chargeOnly && facts.chargeOnlyBlocked) {
            return end("chargeOnly", "未在充电，仅充电时自动连接", SimGate.CHARGE_ONLY)
        }
        steps += SimStep(SimGate.CHARGE_ONLY)
        if (facts.scheduleEnabled && facts.scheduleOffOutside && !facts.inWindow) {
            return end("scheduleOff", "当前不在时段开启窗口内", SimGate.SCHEDULE_OUTSIDE)
        }
        steps += SimStep(SimGate.SCHEDULE_OUTSIDE)
        facts.offAppForeground?.let { pkg ->
            return end("offTarget", "打开 $pkg 时保持断开", SimGate.OFF_TARGET, pkg)
        }
        steps += SimStep(SimGate.OFF_TARGET)

        // 哪一组在驱动这一拍。组里网络命中本来就排在应用命中之前，见 [Config.hitGroup]
        val hit: GroupHit? = when {
            facts.forcedRule != null -> forcedHit(facts.forcedRule, facts.probe)
            facts.forcedDefault -> null
            else -> cfg.hitGroup(facts.probe)
        }

        // 「指定 Wi-Fi 开 VPN」与全局时段是环境触发，不受目标应用约束，但同样要过
        // 网络类型与手动关闭闸门——否则模拟器和看门狗说得不一致
        val wifiOnHit = hit?.reason == REASON_WIFI
        val defaultWifiOn = hit == null && facts.probe.ssid != null && facts.probe.isWifi &&
            WifiRule.matchesAny(cfg.wifiOn, facts.probe.ssid, facts.probe.bssid)
        val scheduleOn = hit == null && facts.scheduleEnabled && facts.inWindow
        // 手动指定的组也是「没有应用命中也该开」的环境触发，和 [Engine.hasIdleTrigger] 同口径：
        // 这时网络闸门只看全局类型开关，不能让组里某个应用的「仅移动数据」覆盖把强制组判死
        val forcedTrigger = facts.forcedRule != null || facts.forcedDefault
        val idleTrigger = wifiOnHit || defaultWifiOn || scheduleOn || forcedTrigger

        // 下面都只关心「命中组自己的目标」：别的组留在后台的应用不该替这一组做决定。
        // 模拟器里只填了前台应用：默认组没有 hitGroup 命中时把前台本身算进存活集合，
        // 并且只统计默认组自己的目标，随便打开一个应用不能算命中。
        val fg = facts.probe.foreground
        val defaultMatched = if (hit == null && fg != null && fg in cfg.targets) setOf(fg) else emptySet()
        val alive = if (hit == null) {
            (facts.probe.aliveTargets + defaultMatched).filter { it in cfg.targets }.toSet()
        } else {
            hit.matched.toSet()
        }
        val driving = if (hit == null) alive else hit.matched.toSet()
        val effective = if (hit == null) cfg else cfg.forClient(hit.rule.vpnPackage, hit.rule.id)
        // 环境触发（Wi-Fi 开启规则 / 全局时段）没有应用在驱动时只看网络类型总开关，
        // 不能让某个存活应用的「仅 Wi-Fi」覆盖替这条规则做决定
        val netDriving = if (idleTrigger) emptySet() else driving
        if (!networkAllowed(effective, facts.transport, netDriving)) {
            return end("networkDisabled", "当前网络类型已关闭自动开关", SimGate.NETWORK_DISABLED)
        }
        steps += SimStep(SimGate.NETWORK_DISABLED)
        val hitRuleId = hit?.rule?.id.orEmpty()
        if (facts.userOff && (facts.userOffRule == null || facts.userOffRule == hitRuleId)) {
            return end("userOff", "已手动关闭，等待重新打开目标应用", SimGate.MANUAL_OFF)
        }
        steps += SimStep(SimGate.MANUAL_OFF)

        // 「指定 Wi-Fi 开 VPN」压过目标应用：组的 Wi-Fi 规则和默认组的都算
        if (hit != null && hit.reason == REASON_WIFI) {
            return end(
                "wifiOn",
                "Wi-Fi \"${facts.ssidDisplay}\" 命中${groupTag(hit.rule)}的开启规则",
                SimGate.WIFI_ON,
                facts.ssidDisplay.orEmpty(),
            )
        }
        // 默认组的 Wi-Fi 规则只在没有组命中时才算数：组一旦命中（应用触发），
        // 看门狗用的是那一组的配置，那里没有这条 Wi-Fi 规则
        if (defaultWifiOn) {
            return end(
                "wifiOn",
                "Wi-Fi \"${facts.ssidDisplay}\" 命中开启规则",
                SimGate.WIFI_ON,
                facts.ssidDisplay.orEmpty(),
            )
        }
        steps += SimStep(SimGate.WIFI_ON)
        // 时段窗口内：和 Wi-Fi 开启规则同级，没有目标应用也该开
        if (scheduleOn) {
            return end("scheduleOn", "当前处于时段开启窗口", SimGate.GLOBAL_SCHEDULE)
        }
        steps += SimStep(SimGate.GLOBAL_SCHEDULE)

        // 已通过上面的网络 / 手动关闭闸门：手动指定的组（含默认组）直接算目标命中
        if (facts.forcedRule != null || facts.forcedDefault) {
            val forcedName = if (facts.forcedDefault) "默认组" else groupTag(facts.forcedRule!!)
            return end("target", "已手动切换到$forcedName", SimGate.TARGET, forcedName)
        }
        // 时段组只负责「这段时间默认用哪一组」，没有具体应用在驱动
        if (hit?.reason == REASON_SCHEDULE) {
            return end(
                "groupSchedule",
                "处于${groupTag(hit.rule)}的时段窗口",
                SimGate.GROUP_SCHEDULE,
                hit.rule.displayName(),
            )
        }
        val matched = hit?.matched.orEmpty()
        if (matched.isNotEmpty() && hit != null) {
            val sample = matched.take(3).joinToString("、")
            val more = if (matched.size > 3) " 等 ${matched.size} 个" else ""
            return end(
                "target",
                "目标应用在前台：$sample$more · ${groupTag(hit.rule)}",
                SimGate.TARGET,
                "$sample$more · ${groupTag(hit.rule)}",
            )
        }
        if (alive.isNotEmpty()) {
            val sample = alive.take(3).joinToString("、")
            val more = if (alive.size > 3) " 等 ${alive.size} 个" else ""
            return end(
                "target",
                "目标应用在前台：$sample$more",
                SimGate.TARGET,
                "$sample$more",
            )
        }
        return end("idle", "当前没有目标应用或触发条件", SimGate.IDLE)
    }

    /** 手动指定的组命中：和 [Engine.ruleHit] 的 forced 分支同口径 */
    private fun forcedHit(rule: VpnRule, probe: RuleProbe): GroupHit {
        val fg = probe.foreground
        val matched = if (fg != null && fg in rule.targets) {
            listOf(fg)
        } else {
            rule.targets.filter { it in probe.aliveTargets }
        }
        return GroupHit(rule, REASON_FORCED, matched)
    }

    private fun networkAllowed(cfg: Config, transport: Int, driving: Set<String>): Boolean =
        if (driving.isEmpty()) {
            isNetworkAllowed(transport, cfg.allowWifi, cfg.allowMobile)
        } else {
            anyTargetAllowed(transport, driving, cfg.networkOverride, cfg.allowWifi, cfg.allowMobile)
        }
}
