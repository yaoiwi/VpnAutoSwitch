package com.vpnautoswitch.module.system

import android.content.Context
import android.os.SystemClock
import de.robv.android.xposed.XposedBridge

/** [Engine] 的几个小工具：状态字段的写入入口与 system context 懒解析。 */

internal fun Engine.markPendingExternalMode(mode: String?) {
    pendingExternalMode = mode
    pendingExternalModeAt = if (mode == null) 0L else SystemClock.elapsedRealtime()
}

internal fun Engine.noteStartOutcome(outcome: String) {
    lastStartOutcome = outcome
    lastStartOutcomeAt = SystemClock.elapsedRealtime()
}

/** 十秒内的观察结果才算数；过时或没观察过返回空串 */
internal fun Engine.freshStartOutcome(now: Long): String =
    if (lastStartOutcomeAt != 0L && now - lastStartOutcomeAt <= START_OUTCOME_TTL_MS) {
        lastStartOutcome
    } else {
        ""
    }

internal fun Engine.context(): Context? {
    appContext?.let { return it }
    val resolved = try {
        val cls = Class.forName("android.app.ActivityThread")
        val current = cls.getMethod("currentActivityThread").invoke(null)
        cls.getMethod("getSystemContext").invoke(current) as? Context
    } catch (t: Throwable) {
        null
    }
    if (resolved != null) {
        appContext = resolved
        XposedBridge.log("[$TAG] system context resolved lazily")
    }
    return resolved
}
