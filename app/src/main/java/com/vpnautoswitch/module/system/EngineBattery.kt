package com.vpnautoswitch.module.system

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.vpnautoswitch.module.Config

// 低电量门控：环境触发条件，和指定 Wi-Fi / 时段同类。
// 电量变化由广播驱动立即重评估，看门狗每拍顺带刷新兜底（广播可能漏投）。

/**
 * 从系统读一次电量状态并刷新 [Engine.batteryLow] / [Engine.chargeOnlyBlocked]。
 *
 * 用 `registerReceiver(null, filter)` 取 sticky 的 ACTION_BATTERY_CHANGED——这是系统
 * 唯一保证「注册即返回当前值」的广播，不用真注册一个常驻接收器。
 *
 * 两个开关共用这一次读数：低电量保护看「电量低且未充电」，仅充电连接看「未插电」。
 * 读不到（level 非法且无法判断充电）时保持原状态，不当成「电量恢复」误触发开启，
 * 也不启用仅充电压制（否则会误断开）。
 *
 * @return 任一压制状态这一拍是否发生变化（进入或离开）
 */
internal fun Engine.refreshBattery(ctx: Context, cfg: Config): Boolean {
    val previousLow = batteryLow
    val previousChargeOnly = chargeOnlyBlocked
    val intent = try {
        ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    } catch (t: Throwable) {
        null
    }
    if (intent != null) {
        val level = BatteryPolicy.percent(
            intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
            intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100),
        )
        val charging = BatteryPolicy.isCharging(
            intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
            intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1),
            BatteryManager.BATTERY_STATUS_CHARGING,
            BatteryManager.BATTERY_STATUS_FULL,
        )
        batteryLevel = level
        batteryCharging = charging
        batteryKnown = level >= 0 || charging
    }
    batteryLow = if (!cfg.batteryLowEnabled) {
        false
    } else if (!batteryKnown) {
        previousLow
    } else {
        BatteryPolicy.isLow(
            enabled = true,
            level = batteryLevel,
            charging = batteryCharging,
            threshold = cfg.batteryLowThreshold,
            wasLow = previousLow,
        )
    }
    chargeOnlyBlocked = BatteryPolicy.isChargeOnlyBlocked(cfg.chargeOnly, batteryKnown, batteryCharging)
    return batteryLow != previousLow || chargeOnlyBlocked != previousChargeOnly
}

/**
 * 电量广播到达时的即时处理：重算状态，进入任一压制就走正常关闭链，
 * 离开只发日志，恢复交给看门狗下一拍（目标应用还活着就会自然重连，和锁屏解锁恢复同理）。
 */
internal fun Engine.onBatteryBroadcast(ctx: Context) {
    val cfg = ConfigRepo.getOrNull(ctx) ?: return
    // 即使两个电量功能都关着也照常刷新：否则之前留下的 batteryLow / chargeOnlyBlocked
    // 不会再被清掉，电池读数也停在旧值。refreshBattery 在功能关闭时会把对应压制作废。
    reactToBatteryChange(ctx, refreshBattery(ctx, cfg), cfg)
}

/**
 * 把一次电量状态变化落到动作上。广播和看门狗兜底共用这一份，避免两处逻辑跑偏。
 *
 * @param changed 状态是否变化（refreshBattery 的返回值）
 */
internal fun Engine.reactToBatteryChange(ctx: Context, changed: Boolean, cfg: Config) {
    if (!changed) return
    val low = isBatteryLowActive(cfg)
    log(
        ctx,
        LogCat.NET,
        "battery ${batteryLevel}% ${if (batteryCharging) "charging" else "unplugged"} -> " +
            when {
                low -> "low power, turn off"
                isChargeOnlyActive(cfg) -> "not charging, turn off (charge only)"
                else -> "recovered"
            },
    )
    if (low) {
        // 进入低电量：和「离开时段窗口」一样走正常关闭链，别顶用户手动关的意图。
        // 看门狗兜底这一拍可能已经在关链里，重复 turnOff 会多一条日志但不会出错，
        // 所以这里只记 offToken++，真正关由 turnOff 统一处理。
        offToken++
        turnOff("low battery ${batteryLevel}%")
    } else if (isChargeOnlyActive(cfg)) {
        offToken++
        turnOff("charge only")
    } else if (cfg.enabled && cfg.hasAnyClient() && !automationPaused && !screenOffActive) {
        // 恢复：压制期间 turnOff 已经把看门狗停掉了，这里必须重新拉起来对账，
        // 否则用户一直插着电/电量回升，VPN 却停在断开状态再也不恢复
        startWatchdog()
    }
    publishRuntime(ctx)
}

/** 判定链/诊断用：当前是否被低电量压制 */
internal fun Engine.isBatteryLowActive(cfg: Config): Boolean =
    cfg.batteryLowEnabled && batteryLow

/** 判定链/诊断用：当前是否被「仅充电时连接」压制（未插电） */
internal fun Engine.isChargeOnlyActive(cfg: Config): Boolean =
    cfg.chargeOnly && chargeOnlyBlocked
