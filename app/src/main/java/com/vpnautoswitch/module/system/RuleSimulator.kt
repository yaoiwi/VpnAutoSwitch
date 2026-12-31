package com.vpnautoswitch.module.system

import com.vpnautoswitch.module.Config

/**
 * 规则模拟器：在给定「现场」下，按引擎的判定顺序推演一遍，看哪条规则命中、哪一步被挡。
 *
 * 纯函数，不读系统状态。它不能替代真实引擎（那还要看进程、开关链、冷却），
 * 但足以回答「为什么这个应用打开没连上」「某个时段到底用哪一组」。
 */
internal enum class SimGate {
    ENABLED, DISABLED, PAUSED, WIFI_OFF, LOW_BATTERY, CHARGE_ONLY, SCHEDULE_OUTSIDE,
    OFF_TARGET, WIFI_ON, GLOBAL_SCHEDULE, GROUP_SCHEDULE, NETWORK_DISABLED,
    MANUAL_OFF, TARGET, IDLE,
}

internal data class SimStep(val gate: SimGate, val arg: String = "")

internal data class SimOutcome(
    val rule: String,
    val steps: List<SimStep>,
    val detail: String,
)

internal data class SimInput(
    val foreground: String? = null,
    val alive: Set<String> = emptySet(),
    val ssid: String? = null,
    val bssid: String? = null,
    /** 0 未知 / 1 Wi-Fi / 2 移动数据 / 3 其他，与引擎的 lastTransport 一致 */
    val transport: Int = 1,
    val charging: Boolean = true,
    val batteryLevel: Int = 80,
    val dayOfWeek: Int = 1,
    val minuteOfDay: Int = 0,
    val paused: Boolean = false,
    val userOff: Boolean = false,
)

internal object RuleSimulator {

    fun simulate(cfg: Config, input: SimInput): SimOutcome {
        val steps = ArrayList<SimStep>(8)
        fun end(rule: String, detail: String, gate: SimGate, arg: String = ""): SimOutcome {
            steps += SimStep(gate, arg)
            return SimOutcome(rule, steps.toList(), detail)
        }

        if (!cfg.enabled || !cfg.hasAnyClient()) {
            return SimOutcome("disabled", listOf(SimStep(SimGate.DISABLED)), "模块已关闭或未选择 VPN 客户端")
        }
        steps += SimStep(SimGate.ENABLED)
        if (input.paused) {
            return end("paused", "快捷磁贴已暂停自动联动", SimGate.PAUSED)
        }
        val ssid = input.ssid?.takeIf { input.transport == 1 && it.isNotEmpty() }
        if (ssid != null && WifiRule.matchesAny(cfg.wifiOff, ssid, input.bssid)) {
            return end("wifiOff", "Wi-Fi \"$ssid\" 命中关闭规则", SimGate.WIFI_OFF, ssid)
        }
        if (BatteryPolicy.isLow(
                enabled = cfg.batteryLowEnabled,
                level = input.batteryLevel,
                charging = input.charging,
                threshold = cfg.batteryLowThreshold,
                wasLow = false,
            )
        ) {
            return end(
                "batteryLow",
                "电量 ${input.batteryLevel}% 偏低，保持断开",
                SimGate.LOW_BATTERY,
                input.batteryLevel.toString(),
            )
        }
        if (BatteryPolicy.isChargeOnlyBlocked(cfg.chargeOnly, known = true, charging = input.charging)) {
            return end("chargeOnly", "未在充电，仅充电时自动连接", SimGate.CHARGE_ONLY)
        }
        val inWindow = cfg.scheduleEnabled &&
            SchedulePolicy.inWindow(
                input.dayOfWeek,
                input.minuteOfDay,
                cfg.scheduleDays,
                cfg.scheduleStart,
                cfg.scheduleEnd,
            )
        if (cfg.scheduleEnabled && cfg.scheduleOffOutside && !inWindow) {
            return end("scheduleOff", "当前不在时段开启窗口内", SimGate.SCHEDULE_OUTSIDE)
        }
        input.foreground?.let { fg ->
            if (fg in cfg.offTargets) {
                return end("offTarget", "打开 $fg 时保持断开", SimGate.OFF_TARGET, fg)
            }
        }

        val probe = RuleProbe(
            ssid = ssid,
            isWifi = input.transport == 1,
            aliveTargets = input.alive,
            foreground = input.foreground,
            bssid = input.bssid,
            dayOfWeek = input.dayOfWeek,
            minuteOfDay = input.minuteOfDay,
        )
        val hit = cfg.hitGroup(probe)

        // 「指定 Wi-Fi 开 VPN」压过一切开启规则
        if (hit?.reason == REASON_WIFI) {
            return end(
                "wifiOn",
                "Wi-Fi \"$ssid\" 命中${groupTag(hit.rule)}的开启规则",
                SimGate.WIFI_ON,
                ssid.orEmpty(),
            )
        }
        val defaultWifiOn = ssid != null && WifiRule.matchesAny(cfg.wifiOn, ssid, input.bssid)
        if (hit == null && defaultWifiOn) {
            return end("wifiOn", "Wi-Fi \"$ssid\" 命中开启规则", SimGate.WIFI_ON, ssid.orEmpty())
        }
        if (hit == null && cfg.scheduleEnabled && inWindow) {
            return end("scheduleOn", "当前处于时段开启窗口", SimGate.GLOBAL_SCHEDULE)
        }

        // 模拟器里用户只填了前台应用：默认组没有 hitGroup 命中时，得把前台本身算进来，
        // 否则「打开默认组的目标应用」会被误报成空闲
        val fg = input.foreground
        val defaultMatched =
            if (hit == null && fg != null && fg in cfg.targets) setOf(fg) else emptySet()
        val alive = if (hit == null) input.alive + defaultMatched else input.alive
        val driving = if (hit == null) alive else hit.matched.toSet()
        val effective = if (hit == null) cfg else cfg.forClient(hit.rule.vpnPackage, hit.rule.id)
        if (!anyTargetAllowedNetwork(effective, input.transport, driving)) {
            return end("networkDisabled", "当前网络类型已关闭自动开关", SimGate.NETWORK_DISABLED)
        }
        if (input.userOff) {
            return end("userOff", "已手动关闭，等待重新打开目标应用", SimGate.MANUAL_OFF)
        }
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
        if (hit != null) {
            // 命中组但 matched 为空且不是时段：理论上不会发生，保守当作空闲
            return end("idle", "当前没有目标应用或触发条件", SimGate.IDLE)
        }
        return end("idle", "当前没有目标应用或触发条件", SimGate.IDLE)
    }

    private fun anyTargetAllowedNetwork(cfg: Config, transport: Int, driving: Set<String>): Boolean =
        if (driving.isEmpty()) {
            isNetworkAllowed(transport, cfg.allowWifi, cfg.allowMobile)
        } else {
            anyTargetAllowed(transport, driving, cfg.networkOverride, cfg.allowWifi, cfg.allowMobile)
        }
}
