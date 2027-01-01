package com.vpnautoswitch.module.system

import android.os.SystemClock
import com.vpnautoswitch.module.BuildConfig

// 事件入口：把 AMS 回调转成工作线程上的任务，初始化未完成时先排队

internal fun Engine.onForeground(packageName: String) {
    handler.post { dispatchForeground(packageName) }
}

/**
 * 应用刚开始启动（Activity 还没 resumed）时的探测。
 *
 * activityResumed 要等应用画出第一帧才回调，那时才开始连 VPN，
 * 用户看到的就是「应用已经打开了，网还没通」。这里在 startActivity 阶段先看一眼：
 * 是目标应用、VPN 又没连上，就提前把常驻设置写上，让系统在应用启动的同时 bind VpnService。
 */
internal fun Engine.onAppLaunching(packageName: String) {
    if (packageName.isEmpty()) return
    handler.post {
        // 用户自己点开了 VPN 客户端：他要用它，立刻撤掉强停后的自启抑制，
        // 否则他点「连接」会起不来，看起来像模块把客户端弄坏了。
        // 多组时客户端可能只配在某个规则组里，不能只认顶层默认组的包名
        val cfg = ConfigRepo.get(context())
        if (isConfiguredClient(cfg, packageName)) ClientStartGuard.release()
        prewarm(packageName)
    }
}

internal fun Engine.prewarm(pkg: String) {
    val ctx = context() ?: return
    val raw = ConfigRepo.getOrNull(ctx)
    if (raw == null) {
        noteConfigMissing(ctx, pkg)
        return
    }
    // 这个应用属于哪个组：命中组就用组的客户端和目标表，否则按默认组。
    // 手动指定了规则组时以它为准，别把别的组的应用提前拉起来
    val own = raw.ruleOwningTarget(pkg)
    if (own == null && !raw.targets.contains(pkg)) return
    val forced = if (forcedRuleId == null) null else forcedRuleOrNull(raw)
    val owner = forced ?: own
    val cfg = if (owner == null) raw else raw.forClient(owner.vpnPackage, owner.id)
    if (!cfg.enabled || !cfg.hasAnyClient()) return
    if (pkg == cfg.vpnPackage || pkg == BuildConfig.APPLICATION_ID) return
    // 同时进了目标名单和「打开即关闭」名单时，关闭名单优先，别提前把 VPN 拉起来
    if (pkg in raw.offTargets) return
    // 开机早期注册的网络回调可能一直没来，这里按当下网络补一次判断：
    // 否则 lastTransport 是 0、wifiSuppressed 还是初始的 false，Wi-Fi 规则等于没配。
    probeNetwork(ctx)
    refreshWifiSuppression(ctx, raw)
    refreshSchedule(ctx, raw)
    // 手动关闭只压住被关的那一组：prewarm 的是另一组的应用就照常探
    val offBlocked = userOff && (userOffRule == null || userOffRule == owner?.id.orEmpty())
    if (automationPaused || offBlocked || wifiSuppressed || offAppForeground != null) return
    if (screenOffActive) return
    if (isBatteryLowActive(raw) || isChargeOnlyActive(raw) || scheduleBlocksAutoStart(raw)) return
    if (!isNetworkAllowed(cfg, pkg)) return
    // 已经连着就不用插手，resumed 之后走正常流程
    if (hasVpnTransport(ctx)) return

    // 同一次启动会连着走好几次 startActivity，同一个包只提前探一次
    val now = SystemClock.elapsedRealtime()
    if (pkg == lastPrewarmPkg && now - lastPrewarmAt < PREWARM_DEDUPE_MS) return
    lastPrewarmPkg = pkg
    lastPrewarmAt = now

    log(ctx, LogCat.DIAG, "$pkg launching -> prewarm")
    ensureVpn(ctx, cfg, pkg, owner)
    // 前台回调还没来，先记下启动宽限：看门狗首拍别把「尚未确立」当成「已经退出」（#30）
    launchGracePkg = pkg
    launchGraceUntil = SystemClock.elapsedRealtime() + LAUNCH_GRACE_MS
    // 点了又立刻退出时没人收尾，交给看门狗发现「没有目标存活」后再关
    startWatchdog()
}

/**
 * @param detail 触发这次回调的 AMS 方法与进程 pid，只写进日志，用来区分
 *   「真的退出了」和「AMS 清理残留记录」。null 表示调用方没提供。
 */
internal fun Engine.onProcessDied(packageName: String, detail: String? = null) {
    handler.post { dispatchProcessDied(packageName, detail) }
}

internal fun Engine.onTaskRemoved(packageName: String) {
    handler.post { dispatchTaskRemoved(packageName) }
}

internal fun Engine.dispatchForeground(packageName: String) {
    if (!booted) {
        enqueue(PendingEvent.Foreground(packageName))
        return
    }
    handleForeground(packageName)
    publishRuntime(context())
}

internal fun Engine.dispatchProcessDied(packageName: String, detail: String? = null) {
    if (!booted) {
        enqueue(PendingEvent.Died(packageName, detail))
        return
    }
    handleProcessDied(packageName, detail)
    publishRuntime(context())
}

internal fun Engine.dispatchTaskRemoved(packageName: String) {
    if (!booted) {
        enqueue(PendingEvent.TaskRemoved(packageName))
        return
    }
    handleTaskRemoved(packageName)
    publishRuntime(context())
}

internal fun Engine.enqueue(event: PendingEvent) {
    if (pendingEvents.size >= MAX_PENDING_EVENTS) pendingEvents.removeFirst()
    pendingEvents.addLast(event)
}

internal fun Engine.replayPendingEvents() {
    val ctx = context() ?: return
    // 配置还读不到时先别清空队列：开机早期/FBE 未解锁时 App 进程起不来，
    // 这时重放只会每条都撞上「配置不可用」被丢掉；等配置预热成功后再一起补处理。
    if (ConfigRepo.getOrNull(ctx) == null) return
    while (pendingEvents.isNotEmpty()) {
        when (val event = pendingEvents.removeFirst()) {
            is PendingEvent.Foreground -> handleForeground(event.packageName)
            is PendingEvent.Died -> handleProcessDied(event.packageName, event.detail)
            is PendingEvent.TaskRemoved -> handleTaskRemoved(event.packageName)
        }
    }
}
