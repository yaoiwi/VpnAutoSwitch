package com.vpnautoswitch.module.system

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.vpnautoswitch.module.Config

// 低电量门控：环境触发条件，和指定 Wi-Fi / 时段同类。
// 电量变化由广播驱动立即重评估，看门狗每拍顺带刷新兜底（广播可能漏投）。

/**
 * 从系统读一次电量状态并刷新 [Engine.batteryLow]。
 *
 * 用 `registerReceiver(null, filter)` 取 sticky 的 ACTION_BATTERY_CHANGED——这是系统
 * 唯一保证「注册即返回当前值」的广播，不用真注册一个常驻接收器。读不到（level 非法）
 * 时保持原状态，不当成「电量恢复」误触发开启。
 *
 * @return 低电量状态这一拍是否发生变化（进入或离开）
 */
internal fun Engine.refreshBattery(ctx: Context, cfg: Config): Boolean {
    val previous = batteryLow
    if (!cfg.batteryLowEnabled) {
        batteryLow = false
        batteryLevel = -1
        batteryCharging = false
        return previous // 从开到关也算「变了」，调用方据此清理压制
    }
    val intent = try {
        ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    } catch (t: Throwable) {
        null
    }
    val level = BatteryPolicy.percent(
        intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1,
        intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100,
    )
    val charging = BatteryPolicy.isCharging(
        intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0,
        intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1,
        BatteryManager.BATTERY_STATUS_CHARGING,
        BatteryManager.BATTERY_STATUS_FULL,
    )
    batteryLevel = level
    batteryCharging = charging
    // 读不到电量时维持原状态：不能因为一次读失败就把压制解除、把 VPN 连回来
    batteryLow = if (level < 0 && !charging) {
        previous
    } else {
        BatteryPolicy.isLow(
            enabled = true,
            level = level,
            charging = charging,
            threshold = cfg.batteryLowThreshold,
            wasLow = previous,
        )
    }
    return batteryLow != previous
}

/**
 * 电量广播到达时的即时处理：重算状态，进入低电量就走正常关闭链，离开只发日志，
 * 恢复交给看门狗下一拍（目标应用还活着就会自然重连，和锁屏解锁恢复同理）。
 */
internal fun Engine.onBatteryBroadcast(ctx: Context) {
    val cfg = ConfigRepo.getOrNull(ctx) ?: return
    if (!cfg.batteryLowEnabled) return
    reactToBatteryChange(ctx, refreshBattery(ctx, cfg))
}

/**
 * 把一次电量状态变化落到动作上。广播和看门狗兜底共用这一份，避免两处逻辑跑偏。
 *
 * @param changed 状态是否变化（refreshBattery 的返回值）
 */
internal fun Engine.reactToBatteryChange(ctx: Context, changed: Boolean) {
    if (!changed) return
    log(
        ctx,
        LogCat.NET,
        "battery ${batteryLevel}% ${if (batteryCharging) "charging" else "unplugged"} -> " +
            if (batteryLow) "low power, turn off" else "recovered",
    )
    if (batteryLow) {
        // 进入低电量：和「离开时段窗口」一样走正常关闭链，别顶用户手动关的意图。
        // 看门狗兜底这一拍可能已经在关链里，重复 turnOff 会多一条日志但不会出错，
        // 所以这里只记 offToken++，真正关由 turnOff 统一处理。
        offToken++
        turnOff("low battery ${batteryLevel}%")
    }
    publishRuntime(ctx)
}

/** 判定链/诊断用：当前是否被低电量压制 */
internal fun Engine.isBatteryLowActive(cfg: Config): Boolean =
    cfg.batteryLowEnabled && batteryLow
