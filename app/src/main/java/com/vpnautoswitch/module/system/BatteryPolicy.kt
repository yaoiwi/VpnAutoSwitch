package com.vpnautoswitch.module.system


/**
 * 低电量门控的纯判定。
 *
 * 电量变化是连续的，阈值附近会反复横跳（20→19→20→19），每跳一次都去关/开一次 VPN
 * 既耗电又烦人。所以判定带滞回：进入用 [threshold]，解除要等到 [threshold] + [HYSTERESIS]，
 * 或者插上充电器立即解除。所有输入都作为参数传进来，不读系统服务，测试可以喂固定序列。
 *
 * 这是「环境触发条件」，和指定 Wi-Fi / 时段同类：低电量时压过一切开启规则，
 * 但只在「未充电」时才生效——插着电就算只剩 5% 也照常连 VPN。
 */
internal object BatteryPolicy {

    /** 解除阈值比进入阈值高这么多，避免在临界点反复开关 */
    const val HYSTERESIS = 5

    /**
     * 当前这一拍的低电量状态。
     *
     * @param enabled 功能开关；关掉时永远返回 false
     * @param level 电量百分比（0..100）；无效值（负数或 >100）当作「读不到」，不触发
     * @param charging 是否正在充电
     * @param threshold 进入阈值（5..50），来自配置
     * @param wasLow 上一拍是否已被低电量压制，用于滞回
     */
    fun isLow(
        enabled: Boolean,
        level: Int,
        charging: Boolean,
        threshold: Int,
        wasLow: Boolean,
    ): Boolean {
        if (!enabled || charging) return false
        if (level !in 0..100) return false
        val enter = threshold.coerceIn(5, 50)
        return if (wasLow) {
            // 已经被压制：要回到阈值 + 滞回才解除
            level <= enter + HYSTERESIS
        } else {
            level <= enter
        }
    }

    /**
     * 从系统电量广播的原始 extra 算出百分比。
     *
     * `level` / `scale` 是 BatteryManager 的原始值，scale 通常为 100，但按规范要按比例换算。
     * scale 非法（<=0）或 level 缺失（<0）时返回 -1，交给 [isLow] 当作「读不到」处理。
     */
    fun percent(level: Int, scale: Int): Int {
        if (level < 0 || scale <= 0) return -1
        return (level * 100L / scale).toInt().coerceIn(0, 100)
    }

    /**
     * 是否处于充电状态。
     *
     * @param plugged BatteryManager.EXTRA_PLUGGED（0 表示没插电）
     * @param status BatteryManager.EXTRA_STATUS（BatteryManager.BATTERY_STATUS_CHARGING / FULL）
     * 两者任一表明在充电就算——部分 ROM 只填其中一个。
     */
    fun isCharging(plugged: Int, status: Int, chargingStatus: Int, fullStatus: Int): Boolean =
        plugged != 0 || status == chargingStatus || status == fullStatus

    /**
     * 「仅在充电时自动连接」是否应压制开启规则。
     *
     * 读不到电量（[known] 为 false）时保守返回 false：宁可先按原规则走，也不要在
     * 刚开机还没收到电量广播时把用户挡在门外。
     */
    fun isChargeOnlyBlocked(enabled: Boolean, known: Boolean, charging: Boolean): Boolean =
        enabled && known && !charging
}
