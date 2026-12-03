package com.vpnautoswitch.module.system

import java.util.Calendar
import java.util.TimeZone

/**
 * 按「星期几 + 起止时刻」判断当前该不该开 VPN。
 *
 * 用 `java.util.Calendar` 而不是 java.time：模块要跑在 Android 8.0（API 26）上，
 * java.time 要到 API 26 才有且 desugaring 未必开。这里的输入是「某一刻」，全部作为参数传进来，
 * 不读系统时钟、不读时区——测试可以喂固定时刻推演，跨午夜、跨周都覆盖得到。
 *
 * 时间点统一用「当天第几分钟」表示（0..1439），由 App 侧的时间选择器产生。
 */
internal object SchedulePolicy {

    /** 一天多少分钟 */
    const val MINUTES_PER_DAY = 24 * 60

    /**
     * 当前这一刻是否落在开启窗口内。
     *
     * @param dayOfWeek Calendar 的星期（Calendar.MONDAY..SUNDAY，1..7）
     * @param minuteOfDay 当天第几分钟（0..1439）
     * @param days 允许的星期集合；空集合表示每天。元素用 Calendar 常量（1..7）
     * @param start 窗口起点分钟
     * @param end 窗口终点分钟
     *
     * 跨午夜（如 22:00→06:00）用 `start > end` 表示：满足「晚于起点」或「早于终点」，
     * 且只覆盖起点当天与终点当天。例如 22:00 起、06:00 止：周一 23:00 命中（起点当天），
     * 周二 03:00 也命中（终点当天，属于周一的窗口延续）——所以判定终点当天时，
     * 要看「前一天」是否在 [days] 里。
     */
    fun inWindow(
        dayOfWeek: Int,
        minuteOfDay: Int,
        days: Set<Int>,
        start: Int,
        end: Int,
    ): Boolean {
        if (days.isNotEmpty() && dayOfWeek !in days) {
            // 跨午夜时，终点这天还可能属于「前一天」的窗口
            if (start <= end || minuteOfDay >= end) return false
        }
        return if (start <= end) {
            minuteOfDay in start until end
        } else {
            // 跨午夜：起点当天从 start 到午夜，或终点当天从 0 到 end
            val prevDay = previousDay(dayOfWeek)
            val activeFromPrev = days.isEmpty() || prevDay in days
            (minuteOfDay >= start && (days.isEmpty() || dayOfWeek in days)) ||
                (minuteOfDay < end && activeFromPrev)
        }
    }

    /**
     * 距离下一次窗口边界还有多少分钟（>0），供引擎定时到点重评估。
     *
     * 在窗口内返回到终点的剩余分钟；在窗口外返回到起点的等待分钟。永远至少返回 1，
     * 免得边界那一分钟反复触发。调用方据此 postDelayed。
     */
    fun minutesToBoundary(
        dayOfWeek: Int,
        minuteOfDay: Int,
        days: Set<Int>,
        start: Int,
        end: Int,
    ): Int {
        val inside = inWindow(dayOfWeek, minuteOfDay, days, start, end)
        // 最多往后找 8 天（一周七天 + 跨午夜的一天余量），总能碰到下一个边界
        for (offset in 0..8) {
            val day = shiftDay(dayOfWeek, offset)
            val dayAllowed = days.isEmpty() || day in days
            val prevAllowed = days.isEmpty() || previousDay(day) in days
            if (start <= end) {
                if (!dayAllowed) continue
                if (offset == 0) {
                    if (inside && minuteOfDay < end) return (end - minuteOfDay).coerceAtLeast(1)
                    if (!inside && minuteOfDay < start) return (start - minuteOfDay).coerceAtLeast(1)
                    if (!inside && minuteOfDay >= end) continue
                } else {
                    return (start + offset * MINUTES_PER_DAY - minuteOfDay).coerceAtLeast(1)
                }
            } else {
                // 跨午夜：窗口是当天 start..24h 与次日 0..end
                if (offset == 0) {
                    if (inside && minuteOfDay >= start) return (MINUTES_PER_DAY - minuteOfDay).coerceAtLeast(1)
                    if (inside && minuteOfDay < end) return (end - minuteOfDay).coerceAtLeast(1)
                    if (!inside && minuteOfDay < start) return (start - minuteOfDay).coerceAtLeast(1)
                    // minuteOfDay in [end, start) 且不在窗口：等当天 start
                    return (start - minuteOfDay).coerceAtLeast(1)
                } else {
                    if (dayAllowed) return (start + offset * MINUTES_PER_DAY - minuteOfDay).coerceAtLeast(1)
                    if (prevAllowed) return (offset * MINUTES_PER_DAY + end - minuteOfDay).coerceAtLeast(1)
                }
            }
        }
        return MINUTES_PER_DAY
    }

    /** 从某一刻取出 Calendar 的星期与当天分钟 */
    fun snapshot(atMillis: Long, zone: TimeZone = TimeZone.getDefault()): Pair<Int, Int> {
        val cal = Calendar.getInstance(zone).apply { timeInMillis = atMillis }
        val day = cal.get(Calendar.DAY_OF_WEEK)
        val minute = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return day to minute
    }

    private fun previousDay(day: Int): Int = when (day) {
        Calendar.SUNDAY -> Calendar.SATURDAY
        else -> day - 1
    }

    private fun shiftDay(day: Int, offset: Int): Int {
        var d = day
        repeat(offset) {
            d = if (d == Calendar.SATURDAY) Calendar.SUNDAY else d + 1
        }
        return d
    }

    /** App 侧展示用：把分钟格式化成 HH:mm */
    fun format(minute: Int): String {
        val m = minute.coerceIn(0, MINUTES_PER_DAY - 1)
        return "%02d:%02d".format(m / 60, m % 60)
    }

    /** App 侧解析：HH:mm → 分钟，非法返回 null */
    fun parse(text: String): Int? {
        val parts = text.trim().split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }
}
