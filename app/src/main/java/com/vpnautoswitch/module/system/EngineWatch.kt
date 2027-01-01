package com.vpnautoswitch.module.system

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import com.vpnautoswitch.module.BuildConfig
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.ModuleContract
import de.robv.android.xposed.XposedBridge

internal fun Engine.watchdogTick() {
    val ctx = context() ?: return
    // 标记说开着、隧道却没了（客户端自己断开或被系统杀掉）：看门狗是本来就在跑的
    // 那条定时线，顺手把它收掉，比等心跳快一个数量级
    sweepStaleActive(ctx)
    val raw = ConfigRepo.getOrNull(ctx)
    if (raw == null) {
        // 配置读不到就先不动：下面第一段判断会把空配置当成「模块已停用」，
        // 直接把用户正在用的 VPN 关掉，而且连一句日志都不留
        noteConfigMissing(ctx, "watchdog")
        handler.postDelayed(watchdog, RECONCILE_INTERVAL_MS)
        return
    }

    // 重算时段窗口状态并维持边界定时器；低电量读 sticky 广播兜底（广播本身仍即时触发）。
    // 连接窗口 900ms 一拍时没必要每拍都重排定时器和读一次电量，按 ENV_REFRESH_MIN_MS
    // 节流；正常 5 秒一拍照旧每拍刷新。刚进入低电量就关掉 VPN 并结束本拍，
    // 免得同拍下面的分支又把它连回来。
    val nowElapsed = SystemClock.elapsedRealtime()
    if (shouldRefreshEnv(nowElapsed, lastEnvRefreshAt, ENV_REFRESH_MIN_MS)) {
        lastEnvRefreshAt = nowElapsed
        refreshSchedule(ctx, raw)
        val batteryChanged = refreshBattery(ctx, raw)
        if (batteryChanged && (isBatteryLowActive(raw) || isChargeOnlyActive(raw))) {
            // turnOff 会停掉看门狗，但电量压制期间要留一条慢速对账线：
            // 广播丢了/ROM 不发货时还能靠它读到恢复，不然会一直卡在断开状态
            reactToBatteryChange(ctx, true, raw)
            watchdogRunning = true
            handler.postDelayed(watchdog, RECONCILE_INTERVAL_MS)
            return
        }
        if (batteryChanged) reactToBatteryChange(ctx, true, raw)
    }

    // 这一拍只读一次常驻状态：原来 1~3 个分支各读一遍 Settings.Secure。
    // 用 isVpnOn 而不是只看接管标记：客户端自己连上的隧道也要算「开着」，
    // 否则 hit 关闭规则时模块以为已经关了，什么都不做（#20）
    val active = isVpnOn(ctx)
    // 进程列表同理：一次 tick 里最多用到两处，原来各构造一遍
    var procs: List<ActivityManager.RunningAppProcessInfo>? = null
    var procsLoaded = false
    fun processes(): List<ActivityManager.RunningAppProcessInfo>? {
        if (!procsLoaded) {
            procs = runningProcesses(ctx)
            procsLoaded = true
        }
        return procs
    }

    if (!raw.enabled || !raw.hasAnyClient()) {
        if (active) turnOff("module disabled")
        aliveTargets.clear()
        watchdogRunning = false
        return
    }

    if (automationPaused) {
        watchdogRunning = false
        return
    }

    // 锁屏断开后不再对账：目标进程还在，但用户就是希望它保持断开
    if (screenOffActive) {
        watchdogRunning = false
        return
    }

    // 「指定 Wi-Fi 关 VPN」离开后自动开：必须在 wifiSuppressed 那一级之前。
    // 离开之后这个缓存字段还是上一拍的 true，直接 return 就永远轮不到开
    val nowOnWifiOff = lastTransport == 1 &&
        WifiRule.matchesAny(raw.wifiOff, currentSsid, currentBssid)
    val leavingWifiOff = shouldStartAfterLeavingWifiOff(
        resumeOnLeave = raw.wifiOffResume && raw.wifiOff.isNotEmpty(),
        wasOnWifi = wasOnWifiOffRule,
        nowOnWifi = nowOnWifiOff,
        vpnOn = active,
        offAppOpen = offAppForeground != null,
        userOff = userOff,
    )
    wasOnWifiOffRule = nowOnWifiOff
    if (leavingWifiOff) {
        val group = ruleHit(raw)
        val effective = if (group == null) raw else raw.forClient(group.rule.vpnPackage, group.rule.id)
        val targets = if (group == null) aliveTargets else group.matched.toSet()
        // 离开关闭网络后的恢复同样要尊重时段、网络类型与手动关闭：否则在「只在这个时段用」
        // 的窗口外、或移动数据被关掉时切一下网络就把 VPN 拉起来了
        val allowed = !scheduleBlocksAutoStart(raw) && anyTargetAllowedOnNetwork(effective, targets)
        if (allowed) {
            log(ctx, LogCat.NET, "left wifi-off network -> turn on")
            ensureVpn(ctx, effective, rule = group?.rule)
            startWatchdog()
            return
        }
    }

    if (wifiSuppressed) {
        if (active) turnOff("wifi off")
        watchdogRunning = false
        return
    }

    // 「只在这个时段用」：窗口外一律保持断开，压过目标应用等其它开启条件。
    // 边界到点时 onScheduleBoundary 会断一次，这里每拍兜底（配置晚到、看门狗重启等）。
    if (raw.scheduleEnabled && raw.scheduleOffOutside && !scheduleInWindow) {
        if (active) turnOff("outside schedule window")
        watchdogRunning = false
        return
    }

    // 「打开即关闭」的应用退出后先把残留标记清掉。它要是赖在这里，
    // 下面 wifiOn 那一级会被一个已经不存在的应用一直挡住
    val staleSuppressor = offAppForeground
    if (staleSuppressor != null && !isProcessAlive(ctx, staleSuppressor, processes())) {
        offAppForeground = null
        log(ctx, LogCat.DIAG, "$staleSuppressor is gone, auto vpn available again")
    }

    // 这一拍由哪一组驱动。后面全部用这一组的等效配置：targets / wifiOn / 客户端
    // 都换成组里的，其余开关还是全局的
    val hit = ruleHit(raw)
    val cfg = if (hit == null) raw else raw.forClient(hit.rule.vpnPackage, hit.rule.id)
    // 只算命中组自己的目标。别的组留在后台的应用不该替这一组决定「该不该开」
    val targets = if (hit == null) aliveTargets else hit.matched.toSet()

    // 命中组换客户端了：串行切换，先关、确认断开后再开（见 EngineSwitch）。
    // 不能直接开新的：系统只有一条隧道，旧客户端的自恢复会把它顶回来，两边互踢。
    // want 在没命中组时取默认组——从规则组的应用切回普通应用，也要切回去
    val want = hit?.rule ?: raw.defaultRule()
    when (maybeSwitch(ctx, want, active, raw)) {
        SwitchDecision.STARTED -> return
        SwitchDecision.DEFERRED -> {
            // 冷却里：保持当前这一组。目标应用还开着的话，下一拍会再判断一次。
            // 不能只 postDelayed——watchdogRunning 还是 false，下一次 startWatchdog 进来
            // 会以为已经在跑，直接 return，看门狗就此断掉
            watchdogRunning = true
            handler.postDelayed(watchdog, RECONCILE_INTERVAL_MS)
            return
        }
        // 隧道开着但认不出归谁：这一拍不动它，下一拍再看
        SwitchDecision.UNKNOWN -> {
            watchdogRunning = true
            handler.postDelayed(watchdog, RECONCILE_INTERVAL_MS)
            return
        }
        SwitchDecision.NONE -> Unit
    }

    // 「只在这些 Wi-Fi 下保持连接」（wifiOnOnly）：离开的那一刻断开。
    // 必须放在 wifiOn 那一级之前——离开之后 isWifiOnActive 已经是假，再往下走
    // 只会落到「没有目标进程」，目标应用还挂在后台的话就永远关不掉
    val onWifiRule = lastTransport == 1 && WifiRule.matchesAny(raw.wifiOn, currentSsid, currentBssid)
    val leavingWifiOn = shouldDropAfterLeavingWifiOn(
        onlyOnWifi = raw.wifiOnOnly && raw.wifiOn.isNotEmpty(),
        wasOnWifi = wasOnWifiRule,
        nowOnWifi = onWifiRule,
        vpnOn = active,
        moduleDriven = autoSession,
        offAppOpen = offAppForeground != null,
        userOff = userOffBlocks(hit),
    )
    wasOnWifiRule = onWifiRule
    if (leavingWifiOn) {
        log(ctx, LogCat.STOP, "left wifi-on network -> turn off")
        turnOff("left wifi-on network")
        watchdogRunning = false
        return
    }

    // 「指定 Wi-Fi 开 VPN」/「时段窗口」比目标应用优先：命中时不管目标进程在不在，
    // 都不该因为「没有目标进程」被关掉。原来只有网络回调认 Wi-Fi 这一级，看门狗没有——
    // 在命中 wifiOn 的网络下退出目标应用，reconcile 仍按「没有目标进程」关 VPN（#20）。
    // 时段窗口同属「无目标也该开」的环境触发，走同一条分支。
    if (hasIdleTrigger(cfg)) {
        // 「打开即关闭」的应用在前台时它优先：既不拉起，也不在这里关
        if (offAppForeground != null) {
            watchdogRunning = false
            return
        }
        // 网络类型总开关关掉时，环境触发（Wi-Fi 规则 / 时段）也不能硬开
        if (!isNetworkAllowed(cfg)) {
            if (active || hasVpnTransport(ctx)) {
                log(ctx, LogCat.DIAG, "reconcile: network type disabled -> off")
                turnOff("network type disabled")
            } else {
                handler.postDelayed(watchdog, RECONCILE_INTERVAL_MS)
            }
            return
        }
        // 已经连着就只是保持，不再往下走去关它
        if (active || hasVpnTransport(ctx)) {
            handler.postDelayed(watchdog, RECONCILE_INTERVAL_MS)
            return
        }
        // 没连着时不硬顶用户：手动关掉后等下一个网络回调，免得每 5 秒又把 VPN 顶开
        if (userOffBlocks(hit)) {
            watchdogRunning = false
            return
        }
        ensureVpn(ctx, cfg, rule = hit?.rule)
        val connected = hasVpnTransport(ctx)
        connectingTicks = if (connected) 0 else connectingTicks + 1
        handler.postDelayed(
            watchdog,
            reconcileDelay(
                connected = connected,
                connectingTicks = connectingTicks,
                maxFastTicks = RECONCILE_CONNECTING_TICKS,
                fastMs = RECONCILE_CONNECTING_MS,
                normalMs = RECONCILE_INTERVAL_MS,
            ),
        )
        return
    }

    if (targets.isEmpty()) {
        // 冷启动中：prewarm 已经开了 VPN，但前台回调还没把目标写进 aliveTargets。
        // 只要进程还在，就放宽限等 foreground 确立，别把「尚未确立」当成「已经退出」（#30）。
        val gracePkg = launchGracePkg
        if (gracePkg != null &&
            inLaunchGrace(
                now = SystemClock.elapsedRealtime(),
                gracePkg = gracePkg,
                graceUntil = launchGraceUntil,
                pkg = gracePkg,
                processAlive = isProcessAlive(ctx, gracePkg),
                windowMs = LAUNCH_GRACE_MS,
            )
        ) {
            handler.postDelayed(watchdog, RECONCILE_CONNECTING_MS)
            return
        }
        launchGracePkg = null
        backgroundSince = 0L
        // 兜底：目标进程都没了，VPN 却还开着（例如进程死亡事件被系统吞了），
        // 只要这轮是模块拉起的、且没有「打开即关闭」的应用在压制，就直接关掉。
        if (autoSession && offAppForeground == null && (active || hasVpnTransport(ctx))) {
            log(ctx, LogCat.DIAG, "reconcile: no target alive but vpn still on -> schedule off")
            scheduleOff(ctx, "no target alive")
        }
        watchdogRunning = false
        return
    }

    // 「打开即关闭」的应用还活着就不再拉起 VPN；它退出后恢复自动开启
    // 用户手动关掉了 VPN：他要求保持关闭，看门狗不再轮询
    if (userOffBlocks(hit)) {
        watchdogRunning = false
        return
    }

    val suppressor = offAppForeground
    if (suppressor != null) {
        // 死掉的残留上面已经清过，走到这里说明它确实还活着
        watchdogRunning = false
        return
    }

    if (!anyTargetAllowedOnNetwork(cfg, targets)) {
        if (active) {
            log(ctx, LogCat.DIAG, "reconcile: network type disabled -> off")
            turnOff("network type disabled")
            // turnOff 已经停掉并移除了本看门狗，不能再把自己排回去
            return
        }
        handler.postDelayed(watchdog, RECONCILE_INTERVAL_MS)
        return
    }

    // 冷启动宽限同样要兜住「进程表暂时还没有它」：日志 10:44:47 Twitter 刚回到前台
    // （死亡回调被识别为 46ms 前的残留），看门狗拿 runningAppProcesses 判进程没了，
    // 把刚连上的 VPN 在 1 秒后关掉。目标还在宽限窗口内就不按「进程没了」处理。
    val launchingTarget = launchGracePkg?.let { gp ->
        gp in targets && inLaunchGraceWindow(
            now = SystemClock.elapsedRealtime(),
            gracePkg = gp,
            graceUntil = launchGraceUntil,
            pkg = gp,
            windowMs = LAUNCH_GRACE_MS,
        )
    } ?: false
    if (!launchingTarget &&
        !shouldEnsureForProcessState(anyTargetAlive(ctx, processes(), targets))
    ) {
        log(ctx, LogCat.DIAG, "reconcile: target process gone -> off")
        aliveTargets.clear()
        backgroundSince = 0L
        scheduleOff(ctx, "watchdog")
        watchdogRunning = false
    } else {
        // 实验性「退出后自动断开」：进程还活着但界面已退到后台（按 Home、切到别的应用），
        // 宽限期到了就断开。分屏 / 小窗 / 画中画 / 前台服务算在场；冷启动宽限中不参与计时。
        val bgEnabled = backgroundCloseApplies(
            globalEnabled = cfg.closeOnBackground,
            enabledApps = cfg.closeOnBackgroundApps,
            targets = targets,
            lastForegroundTarget = lastForegroundTarget,
        ) && !launchingTarget
        val wasArmed = backgroundSince
        val bg = advanceBackgroundClose(
            enabled = bgEnabled,
            present = if (bgEnabled) anyTargetPresent(ctx, processes(), targets) else true,
            now = SystemClock.elapsedRealtime(),
            armedAt = wasArmed,
            graceMs = raw.closeOnBgDelaySec * 1000L,
        )
        backgroundSince = bg.first
        if (bg.second) {
            log(ctx, LogCat.DIAG, "reconcile: targets backgrounded (process alive) -> off")
            aliveTargets.clear()
            watchdogRunning = false
            if (active || hasVpnTransport(ctx)) turnOff("target backgrounded")
            return
        }
        if (wasArmed == 0L && bg.first > 0L) {
            log(
                ctx,
                LogCat.DIAG,
                "target left screen (process alive) -> close in ${raw.closeOnBgDelaySec}s",
            )
        }
        // 只有「隧道确实没通、也没接管」才值得记一行：接管标记还没补上的那一两拍里，
        // 隧道其实已经通了，写成「vpn is off」会把人带偏（一口气刷三十条也是这么来的）
        if (!active && !ExternalControl.isKnown(ctx, cfg.vpnPackage) && !hasVpnTransport(ctx)) {
            log(ctx, LogCat.DIAG, "reconcile: vpn is off but target alive -> enable")
        }
        ensureVpn(ctx, cfg, rule = hit?.rule)
        // 没连上就快步重试：原来的固定 5 秒一拍会让「第一次没成功」再白等 5 秒
        val connected = hasVpnTransport(ctx)
        connectingTicks = if (connected) 0 else connectingTicks + 1
        handler.postDelayed(
            watchdog,
            reconcileDelay(
                connected = connected,
                connectingTicks = connectingTicks,
                maxFastTicks = RECONCILE_CONNECTING_TICKS,
                fastMs = RECONCILE_CONNECTING_MS,
                normalMs = RECONCILE_INTERVAL_MS,
            ),
        )
    }
}


internal fun Engine.startWatchdog() {
    if (watchdogRunning) return
    watchdogRunning = true
    // 新一轮连接从快节奏开始：上一轮可能停在 5 秒的慢拍上（计数没清）
    connectingTicks = 0
    // 首拍用连接窗口的短间隔：刚发起连接就复核一次，不用干等 5 秒
    handler.postDelayed(watchdog, RECONCILE_CONNECTING_MS)
}

internal fun Engine.stopWatchdog() {
    watchdogRunning = false
    connectingTicks = 0
    handler.removeCallbacks(watchdog)
}

/** 读一次进程列表。看门狗一拍里会用到两处，由调用方复用同一份快照 */
internal fun Engine.runningProcesses(ctx: Context): List<ActivityManager.RunningAppProcessInfo>? {
    val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
    return try {
        am.runningAppProcesses
    } catch (t: Throwable) {
        null
    }
}

internal fun Engine.isProcessAlive(
    ctx: Context,
    pkg: String,
    snapshot: List<ActivityManager.RunningAppProcessInfo>? = null,
): Boolean {
    val processes = snapshot ?: runningProcesses(ctx) ?: return false
    return processes.any { it.processName == pkg || it.processName.startsWith("$pkg:") }
}

/**
 * 这个包现在是不是「前台进程」。
 *
 * 不依赖 activityResumed hook —— Android 16/17 上它挂不上（日志里
 * `hook activityResumed not installed (0 methods)`），前台只能靠 startActivity 更新，
 * 很容易被 toast、系统界面覆盖。#21 就是这样：应用还在用，task 回调先到，
 * VPN 连上两秒就被关了。
 *
 * 这个值直接读进程的 importance：真被划掉的应用会掉到 SERVICE / CACHED，
 * 还在被使用的才是 FOREGROUND。
 */
internal fun Engine.isProcessForeground(ctx: Context, pkg: String): Boolean {
    val processes = runningProcesses(ctx) ?: return false
    return processes.any {
        (it.processName == pkg || it.processName.startsWith("$pkg:")) &&
            it.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }
}

/**
 * @param targets 只看这些目标；默认是全局存活集合。多组时传命中组的应用
 * @return true 还在运行；false 已经结束；null 无法判断（列表被系统裁剪时）
 */
internal fun Engine.anyTargetAlive(
    ctx: Context,
    snapshot: List<ActivityManager.RunningAppProcessInfo>? = null,
    targets: Set<String> = aliveTargets,
): Boolean? {
    val processes = snapshot ?: runningProcesses(ctx) ?: return null

    if (processes.none { it.uid != Process.myUid() }) return null

    return targets.any { pkg ->
        processes.any { it.processName == pkg || it.processName.startsWith("$pkg:") }
    }
}

/**
 * 目标应用里有没有至少一个进程还「在屏幕上」。
 *
 * 与 [anyTargetAlive] 不同：这里看 importance，不只看进程是否存在。按 Home 或切到别的
 * 应用后进程照样活着，但 importance 会掉到 SERVICE / CACHED；分屏、小窗、画中画、
 * 锁屏、带前台服务的应用仍在 200 及以下，算在场。
 *
 * @return true 至少一个目标在场；false 目标都在后台；null 无法判断（进程表被裁剪）
 */
internal fun Engine.anyTargetPresent(
    ctx: Context,
    snapshot: List<ActivityManager.RunningAppProcessInfo>? = null,
    targets: Set<String> = aliveTargets,
): Boolean? {
    val processes = snapshot ?: runningProcesses(ctx) ?: return null
    if (processes.none { it.uid != Process.myUid() }) return null
    return targets.any { pkg ->
        processes.any {
            (it.processName == pkg || it.processName.startsWith("$pkg:")) &&
                processCountsAsPresent(it.importance)
        }
    }
}

