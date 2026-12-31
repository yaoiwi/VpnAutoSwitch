package com.vpnautoswitch.module.system

import com.vpnautoswitch.module.Config

/**
 * 规则模拟器：在给定「现场」下，按引擎的判定顺序推演一遍，看哪条规则命中、哪一步被挡。
 *
 * 纯函数，不读系统状态。判定本身在 [RuleDecisionEngine] 里，和真实引擎用的是同一份
 * 逻辑；这里只负责把表单输入翻译成 [DecisionFacts]。模拟器不能替代真实引擎
 * （那还要看进程、开关链、冷却），但足以回答「为什么这个应用打开没连上」
 * 「某个时段到底用哪一组」。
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
        val ssid = input.ssid?.takeIf { input.transport == 1 && it.isNotEmpty() }
        val inWindow = cfg.scheduleEnabled && SchedulePolicy.inWindow(
            input.dayOfWeek,
            input.minuteOfDay,
            cfg.scheduleDays,
            cfg.scheduleStart,
            cfg.scheduleEnd,
        )
        val batteryLow = BatteryPolicy.isLow(
            enabled = cfg.batteryLowEnabled,
            level = input.batteryLevel,
            charging = input.charging,
            threshold = cfg.batteryLowThreshold,
            wasLow = false,
        )
        val facts = DecisionFacts(
            transport = input.transport,
            ssidDisplay = ssid,
            paused = input.paused,
            wifiSuppressed = ssid != null && WifiRule.matchesAny(cfg.wifiOff, ssid, input.bssid),
            batteryLow = batteryLow,
            batteryLevel = input.batteryLevel,
            chargeOnlyBlocked = BatteryPolicy.isChargeOnlyBlocked(
                cfg.chargeOnly,
                known = true,
                charging = input.charging,
            ),
            scheduleEnabled = cfg.scheduleEnabled,
            scheduleOffOutside = cfg.scheduleOffOutside,
            inWindow = inWindow,
            offAppForeground = input.foreground?.takeIf { it in cfg.offTargets },
            probe = RuleProbe(
                ssid = ssid,
                isWifi = input.transport == 1,
                // 配置之外的应用即使被填进「在场」也不该参与命中
                aliveTargets = input.alive.filter { it in cfg.allTargets() }.toSet(),
                foreground = input.foreground,
                bssid = input.bssid,
                dayOfWeek = input.dayOfWeek,
                minuteOfDay = input.minuteOfDay,
            ),
            userOff = input.userOff,
        )
        return RuleDecisionEngine.decide(cfg, facts)
    }
}
