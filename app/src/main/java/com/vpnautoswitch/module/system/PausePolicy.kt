package com.vpnautoswitch.module.system

import java.util.Calendar
import java.util.TimeZone

/**
 * 暂停状态：paused 为 true 时，until > 0 表示定时恢复的墙钟时刻，0 表示一直暂停到手动恢复。
 */
internal data class PauseState(val paused: Boolean, val until: Long = 0L)

/**
 * 暂停相关的纯逻辑：状态编解码、到期判定、剩余分钟与「到早上几点」的分钟数。
 *
 * 单独抽出来是为了能直接单测：以前这些判断和 Settings、Handler 揉在 EnginePause 里，
 * 到期行为只能靠真机验证。
 */
internal object PausePolicy {

    private const val FORMAT_VERSION = "1"

    /** 编码成设置里的一个字符串：`0` 或 `1|<到期毫秒>` */
    fun encode(state: PauseState): String =
        if (!state.paused) "0" else "$FORMAT_VERSION|${state.until.coerceAtLeast(0L)}"

    /** 解析设置字符串；格式不对返回 null，由调用方回退去读旧版的键 */
    fun decode(raw: String?): PauseState? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (text == "0") return PauseState(false, 0L)
        val parts = text.split("|")
        if (parts.size != 2 || parts[0] != FORMAT_VERSION) return null
        val until = parts[1].toLongOrNull()?.takeIf { it >= 0L } ?: return null
        return PauseState(true, until)
    }

    /** 定时暂停是否已经到期；手动暂停（until = 0）永不到期 */
    fun isExpired(state: PauseState, now: Long): Boolean =
        state.paused && state.until > 0L && state.until <= now

    /** 还剩多少分钟（向上取整）；已到期或手动暂停返回 0 */
    fun remainingMinutes(until: Long, now: Long): Int {
        val left = until - now
        if (left <= 0L) return 0
        return ((left + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
    }

    /**
     * 下一个「hour 点整」还有多少分钟（向上取整）。
     *
     * 已经过了今天的 hour 点就算明天；还没到就算今天（例如 6:30 时下一个 7:00 是 30 分钟后）。
     */
    fun minutesUntilHour(now: Long, hour: Int, zone: TimeZone = TimeZone.getDefault()): Int {
        val cal = Calendar.getInstance(zone).apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= now) cal.add(Calendar.DAY_OF_YEAR, 1)
        return (((cal.timeInMillis - now) + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
    }

    /** now 是否还没到当天的 hour 点：区分「暂停到 7 点」和「暂停到明早 7 点」 */
    fun beforeHour(now: Long, hour: Int, zone: TimeZone = TimeZone.getDefault()): Boolean =
        Calendar.getInstance(zone).apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY) < hour
}
