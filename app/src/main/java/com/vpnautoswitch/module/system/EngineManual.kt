package com.vpnautoswitch.module.system

import android.content.Context

/**
 * 通知栏按钮与磁贴长按菜单里的「立即连接 / 立即断开」。
 *
 * 和规则驱动分开：用户点了就立刻执行一次。立即断开会挂上 [Engine.userOff]
 * （直到重新打开目标应用或再次手动连接），否则看门狗下一拍就会把 VPN 拉回来。
 */
internal fun Engine.manualConnect(ctx: Context, label: String) {
    val cfg = ConfigRepo.get(ctx)
    if (!cfg.enabled || !cfg.hasAnyClient()) {
        log(ctx, LogCat.DIAG, "$label: connect ignored (module disabled or no client)")
        return
    }
    log(ctx, LogCat.BOOT, "$label: turn on")
    userOff = false
    userOffRule = null
    offAppForeground = null
    // 挑这次要拉谁：优先还在跑的那个客户端（带着它所属的组），其次当前命中的组，
    // 再次默认组，最后任一启用的规则组。只配了规则组、没配默认组时顶层
    // cfg.vpnPackage 是空的，照旧条路 forClient("", ...) 会拿空包名去启动
    val hit = ruleHit(cfg)
    val client = when {
        activePkg.isNotEmpty() -> cfg.forClient(activePkg, activeRuleId) to
            cfg.rules.firstOrNull { it.id == activeRuleId && it.enabled }
        hit != null -> cfg.forClient(hit.rule.vpnPackage, hit.rule.id) to hit.rule
        cfg.vpnPackage.isNotEmpty() -> cfg.forClient(cfg.vpnPackage, "") to null
        else -> cfg.rules.firstOrNull { it.enabled && it.vpnPackage.isNotEmpty() }
            ?.let { cfg.forClient(it.vpnPackage, it.id) to it }
            ?: (cfg to null)
    }
    // 暂停只停自动联动：这里用户点的就是「立刻连上」，不能因为暂停而静默跳过
    ensureVpn(ctx, client.first, rule = client.second, allowWhilePaused = true)
    startWatchdog()
    publishRuntime(ctx)
}

internal fun Engine.manualDisconnect(ctx: Context, label: String) {
    log(ctx, LogCat.BOOT, "$label: turn off")
    stopWatchdog()
    turnOff(label)
    // turnOff 会清掉 userOff（它面向规则驱动的关闭）；这里补回手动关闭的压制，
    // 否则下一次网络回调或看门狗立刻又把 VPN 连回来
    userOff = true
    userOffRule = null
    publishRuntime(ctx)
}
