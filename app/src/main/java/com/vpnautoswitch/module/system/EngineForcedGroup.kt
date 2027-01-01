package com.vpnautoswitch.module.system

import android.content.Context
import android.provider.Settings
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.ModuleContract

/** 把外部 / 界面传来的组名解析成规则组 id 的结果 */
internal sealed class GroupTarget {
    /** 恢复自动匹配 */
    data object Auto : GroupTarget()

    /** 强制默认组（id 为空串） */
    data object Default : GroupTarget()

    /** 指定规则组 */
    data class Group(val id: String) : GroupTarget()

    /** 找不到对应的启用组 */
    data object Unknown : GroupTarget()
}

/**
 * 解析组 id / 组名 / 客户端显示名。
 *
 * 空串与 "auto" 恢复自动，"default" 与「默认组」指向默认组；只认启用且配了客户端的组。
 * 抽成纯函数是为了让磁贴、通知、外部广播共用同一套解析，也方便单测。
 */
internal fun resolveGroupTarget(cfg: Config, raw: String?): GroupTarget {
    val target = raw?.trim().orEmpty()
    return when {
        target.isEmpty() || target.equals("auto", true) -> GroupTarget.Auto
        target.equals("default", true) || target == "默认组" -> GroupTarget.Default
        else -> {
            val rule = cfg.rules.firstOrNull {
                it.enabled && it.vpnPackage.isNotEmpty() && (
                    it.id == target ||
                        it.label.equals(target, true) ||
                        it.vpnPackage.equals(target, true) ||
                        it.displayName().equals(target, true)
                    )
            }
            if (rule == null) GroupTarget.Unknown else GroupTarget.Group(rule.id)
        }
    }
}

/**
 * 手动切换规则组（磁贴菜单 / 通知 / 外部广播调用）。
 *
 * @param raw 组 id、组名、客户端显示名；空或 "auto" 恢复自动匹配，"default" 或
 *   "默认组" 切到默认组。未知组直接忽略，不动当前状态。
 *
 * 强制只在本次 system_server 进程生命周期内有效：重启手机或模块重载后回到自动。
 */
internal fun Engine.applyForcedGroup(ctx: Context, raw: String?) {
    val cfg = ConfigRepo.get(ctx)
    val next: String? = when (val target = resolveGroupTarget(cfg, raw)) {
        GroupTarget.Auto -> null
        GroupTarget.Default -> ""
        is GroupTarget.Group -> target.id
        GroupTarget.Unknown -> {
            log(ctx, LogCat.DIAG, "forced group ignored: unknown group ${raw?.trim()}")
            return
        }
    }
    forcedRuleId = next
    // 手动切组是一次新的开启 / 关闭意图：作废此前排队的延迟服务启动、延迟关闭与预热复查，
    // 否则 250ms 后旧组的启动回调仍可能把默认组客户端拉起来，和刚指定的组互踢
    startToken++
    offToken++
    prewarmToken++
    // 通知 / 磁贴菜单需要显示当前手动指定的组；重启后进程内状态会回到自动，
    // 所以写入一份给界面读，boot 时再清回 auto
    try {
        Settings.Secure.putString(
            ctx.contentResolver,
            ModuleContract.FORCED_GROUP_KEY,
            next ?: "auto",
        )
    } catch (t: Throwable) {
        // 写不进只影响界面高亮，不影响切组本身
    }
    // 显式切组说明用户现在就要用，清掉「手动关闭」的压制
    userOff = false
    userOffRule = null
    log(ctx, LogCat.DIAG, "forced group -> ${next ?: "auto"}")
    // 立刻重对账：正在跑旧客户端时走切换链，空闲时直接拉起目标组的客户端
    handler.removeCallbacks(watchdog)
    watchdogRunning = true
    handler.post(watchdog)
    publishRuntime(ctx)
}
