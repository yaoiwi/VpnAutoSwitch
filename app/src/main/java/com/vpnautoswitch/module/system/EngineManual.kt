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
    ensureVpn(ctx, cfg.forClient(activePkg, activeRuleId))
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
