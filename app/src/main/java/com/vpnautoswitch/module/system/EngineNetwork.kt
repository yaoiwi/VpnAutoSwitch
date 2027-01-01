package com.vpnautoswitch.module.system

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.provider.Settings
import com.vpnautoswitch.module.Config

// 网络与 Wi-Fi：默认网络回调、SSID 读取、网络类型判定

internal fun Engine.registerNetworkCallback(ctx: Context) {
    if (networkCallback != null) {
        // 重复进入（开机重试）时不会再有 registered 那行日志，看起来像「回调没建起来」。
        // 顺手确认一次当前网络：开机早期注册成功、回调却迟迟不来时，lastTransport
        // 会一直停在 0，Wi-Fi 规则就整条失效。
        if (probeNetwork(ctx)) {
            log(ctx, LogCat.NET, "network callback alive, current ${transportLabel()} ssid=${ssidForLog(ctx, currentSsid)}")
            handler.post {
                handleNetworkChanged()
                publishRuntime(ctx)
            }
        }
        return
    }
    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            // VPN 作为默认网络时 caps 只有 TRANSPORT_VPN，真正的上行是 Wi-Fi 还是移动数据
            // 要另外找。以前这里直接 return，等于 VPN 一连上就把网络类型冻在上一次的值，
            // 客户端自启并自动连接的用户，「指定 Wi-Fi」规则从来没生效过。
            val transport = transportOf(cm, caps)
            if (transport == 0) return
            // 信号强弱也会走这个回调，每次都写日志会把 500 行的缓冲冲干净，
            // 只在类型或 SSID 真的变了的时候记一行。
            val changed = transport != lastTransport
            lastTransport = transport
            val beforeSsid = currentSsid
            refreshSsid(ctx, transport == 1)
            if (changed || beforeSsid != currentSsid) {
                log(ctx, LogCat.NET, "network -> ${transportLabel()} ssid=${ssidForLog(ctx, currentSsid)}")
            }
            handler.post {
                handleNetworkChanged()
                publishRuntime(ctx)
            }
        }

        override fun onLost(network: Network) {
            handler.post {
                handleNetworkChanged()
                publishRuntime(ctx)
            }
        }
    }
    try {
        cm.registerDefaultNetworkCallback(callback, handler)
        networkCallback = callback
        log(ctx, LogCat.NET, "network callback registered")
        // 注册只保证「之后的变化」，注册这一刻网络已经连好时会不会补一次回调，各家 ROM
        // 不一样。这里主动看一眼当前网络，把 lastTransport / SSID 先填上。
        if (probeNetwork(ctx)) {
            log(ctx, LogCat.NET, "network now ${transportLabel()} ssid=${ssidForLog(ctx, currentSsid)}")
            handler.post {
                handleNetworkChanged()
                publishRuntime(ctx)
            }
        }
    } catch (t: Throwable) {
        log(ctx, LogCat.NET, "register network callback failed: $t")
    }
}

/**
 * 把 [NetworkCapabilities] 换算成模块内部使用的传输类型。
 *
 * 返回 0 表示这次认不出来（VPN 网络又找不到底层），调用方应当保留旧值而不是清零。
 */
private fun transportOf(cm: ConnectivityManager, caps: NetworkCapabilities): Int = when {
    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 1
    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 2
    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 3
    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> underlyingTransport(cm)
    else -> 3
}

/**
 * VPN 网络没有自己的传输类型，去所有网络里找一条非 VPN 的 Wi-Fi / 移动数据。
 *
 * 优先 Wi-Fi：同一个 VPN 下面可能同时挂着两个上行（Wi-Fi 和蜂窝），模块关心的是
 * 「用户现在走的是哪个」，有 Wi-Fi 就按 Wi-Fi 算。
 */
private fun underlyingTransport(cm: ConnectivityManager): Int {
    return try {
        var mobile = false
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return 1
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) mobile = true
        }
        if (mobile) 2 else 0
    } catch (t: Throwable) {
        0
    }
}

/**
 * 主动读一次默认网络，不依赖回调。
 *
 * @return 是否读到了可用的传输类型
 */
internal fun Engine.probeNetwork(ctx: Context): Boolean {
    // 切应用时会连着进来好几次，500ms 内的重复探测没有意义
    val now = SystemClock.elapsedRealtime()
    if (now - lastProbeAt < PROBE_MIN_INTERVAL_MS) return lastTransport != 0
    lastProbeAt = now
    val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val caps = try {
        cm.getNetworkCapabilities(cm.activeNetwork)
    } catch (t: Throwable) {
        null
    } ?: return false
    val transport = transportOf(cm, caps)
    if (transport == 0) return false
    lastTransport = transport
    refreshSsid(ctx, transport == 1)
    return true
}

private const val PROBE_MIN_INTERVAL_MS = 500L

internal fun Engine.transportLabel(): String = when (lastTransport) {
    1 -> "wifi"
    2 -> "mobile"
    3 -> "other"
    else -> "unknown"
}

internal fun Engine.isNetworkAllowed(cfg: Config, pkg: String? = null): Boolean =
    isNetworkAllowedFor(
        lastTransport,
        pkg?.let { cfg.networkModeOf(it) }.orEmpty(),
        cfg.allowWifi,
        cfg.allowMobile,
    )

/**
 * 存活目标里是否还有在当前网络下能生效的。
 *
 * 没有存活目标时退回全局判定：此时多半是 Wi-Fi 规则或用户手动开启的场景，
 * 全局开关才是唯一说得清的判据。
 *
 * @param targets 只算这些目标。多组时传命中组的应用，别让别的组留在后台的应用
 *   （它在「仅 Wi-Fi」名单里）替这一组把网络类型判成可用。
 */
internal fun Engine.anyTargetAllowedOnNetwork(
    cfg: Config,
    targets: Set<String> = aliveTargets,
): Boolean {
    if (targets.isEmpty()) return isNetworkAllowed(cfg)
    return anyTargetAllowed(
        lastTransport,
        targets,
        cfg.networkOverride,
        cfg.allowWifi,
        cfg.allowMobile,
    )
}

internal fun Engine.isWifiOnActive(cfg: Config): Boolean {
    val ssid = currentSsid ?: return false
    return lastTransport == 1 && WifiRule.matchesAny(cfg.wifiOn, ssid, currentBssid)
}

/**
 * 读取当前 Wi-Fi 名称并写进 Settings（App 侧没有定位权限，读不到 SSID）。
 *
 * 模块跑在 system_server，正常情况下 `connectionInfo.ssid` 不会脱敏；
 * 但 Android 13 起系统加了 SSID 脱敏，部分 ROM 对 system uid 也一并处理，
 * 读回来是 `<unknown ssid>`。这时退回按 networkId 查已配置网络——
 * 那条路径读的是用户自己保存的网络名，不受定位权限影响。
 */
internal fun Engine.refreshSsid(ctx: Context, isWifi: Boolean): String? {
    val raw = if (!isWifi) null else readSsid(ctx)
    val clean = raw?.takeIf { it.isNotEmpty() && it != UNKNOWN_SSID }
    // BSSID 跟着 SSID 一起刷新，供 SSID|BSSID 规则匹配。非 Wi-Fi 时清空，
    // 免得离开网络后还留着上一条路由器的 MAC 误命中
    currentBssid = if (isWifi && clean != null) readBssid(ctx) else null
    val state = when {
        !isWifi -> "off"
        clean != null -> "ok"
        else -> "masked"
    }
    val changed = clean != currentSsid || state != ssidState
    currentSsid = clean
    ssidState = state
    // 默认网络回调在信号强弱变化时也会触发，值没变就不必再写一遍 Settings：
    // 每次写入都会唤醒所有观察者，锁屏待机时这是实打实的耗电
    if (!changed) return clean
    try {
        Settings.Secure.putString(ctx.contentResolver, SSID_KEY, clean ?: "")
        Settings.Secure.putString(ctx.contentResolver, SSID_STATE_KEY, state)
    } catch (t: Throwable) {
        // 忽略
    }
    return clean
}

/**
 * 重新算一遍「当前 Wi-Fi 是否在关闭名单里」，只更新状态，不做任何开关动作。
 *
 * 网络回调没来、或者配置比网络晚到时，靠它按当下这一刻的网络补判断，
 * 而不是继续沿用上一次留下的 [wifiSuppressed]。
 *
 * @return 命中的 SSID，没命中返回 null
 */
internal fun Engine.refreshWifiSuppression(ctx: Context, cfg: Config): String? {
    val ssid = refreshSsid(ctx, lastTransport == 1)
    val hit = ssid?.takeIf { WifiRule.matchesAny(cfg.wifiOff, it, currentBssid) }
    wifiSuppressed = hit != null
    return hit
}

private fun Engine.wifiManager(ctx: Context): WifiManager? = try {
    ctx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
} catch (t: Throwable) {
    null
}

/**
 * 读当前路由器的 BSSID。system_server 身份一般拿得到；读不到返回 null，
 * SSID|BSSID 规则在这种设备上会退化成「不命中」，纯 SSID 规则不受影响。
 */
private fun Engine.readBssid(ctx: Context): String? = try {
    wifiManager(ctx)?.connectionInfo?.bssid
        ?.takeIf { it.isNotEmpty() && it != "00:00:00:00:00:00" && it != UNKNOWN_SSID }
} catch (t: Throwable) {
    null
}

@SuppressLint("MissingPermission")
private fun Engine.readSsid(ctx: Context): String? {
    val wm = wifiManager(ctx) ?: return null
    val info = try {
        wm.connectionInfo
    } catch (t: Throwable) {
        null
    }
    val direct = info?.ssid?.trim('"')?.takeIf { it.isNotEmpty() && it != UNKNOWN_SSID }
    if (direct != null) return direct

    // 兜底：连接信息里只剩 networkId（或带上 <unknown ssid>）时，去已保存网络里反查
    val netId = info?.networkId ?: -1
    if (netId < 0) return null
    return try {
        @Suppress("DEPRECATION")
        wm.configuredNetworks
            ?.firstOrNull { it.networkId == netId }
            ?.SSID
            ?.trim('"')
            ?.takeIf { it.isNotEmpty() && it != UNKNOWN_SSID }
    } catch (t: Throwable) {
        // Android 13+ 对普通应用要定位权限；system_server 一般放行，被拦就当作读不到
        null
    }
}

internal fun Engine.handleNetworkChanged() {
    val ctx = context() ?: return
    // 兜底：回调可能没来（或被 ROM 吞掉），lastTransport 会停在旧值上——开机时是 0，
    // 也可能是「先连移动数据、后连 Wi-Fi」留下的 2。两种情况都会让 SSID 读不到，
    // Wi-Fi 规则整条失效，所以这里每次都按当下网络重算，不做「是不是 0」的假设。
    probeNetwork(ctx)
    val cfg = ConfigRepo.getOrNull(ctx)
    if (cfg == null) {
        noteConfigMissing(ctx, "network")
        return
    }
    // 网络变化时顺便刷新时段窗口与边界定时：休眠错过边界后用户解锁/切网是常见恢复点
    refreshSchedule(ctx, cfg)
    if (!cfg.enabled || !cfg.hasAnyClient()) return
    if (automationPaused && !expirePauseIfDue(ctx)) return
    // 锁屏断开后保持断开，直到解锁；网络变化不能绕过它把 VPN 拉回来
    if (screenOffActive) return

    // 指定 Wi-Fi 规则优先于「网络类型总开关」
    val hit = refreshWifiSuppression(ctx, cfg)
    if (hit != null) {
        // 客户端自己连上的隧道也要算「开着」，不然这里会打一行 keep off 就收工（#20）
        if (isVpnOn(ctx)) {
            log(ctx, LogCat.NET, "wifi \"$hit\" -> turn off")
            turnOff("wifi off: ${ssidForLog(ctx, hit)}")
        } else {
            log(ctx, LogCat.NET, "wifi \"${ssidForLog(ctx, hit)}\" -> keep off")
        }
        stopWatchdog()
        // 命中关闭规则时不在开启名单里，别把上一拍的「在开启网络上」带到下一次判断
        wasOnWifiRule = false
        wasOnWifiOffRule = true
        return
    }
    // 上一拍在「指定 Wi-Fi 关 VPN」的网络上，这一拍离开了：记下来，等下面判完
    // wifiOn 再决定要不要开（可能刚好切到了另一条「开 VPN」的网络，那条会自己开）
    val leavingWifiOff = shouldStartAfterLeavingWifiOff(
        resumeOnLeave = cfg.wifiOffResume && cfg.wifiOff.isNotEmpty(),
        wasOnWifi = wasOnWifiOffRule,
        nowOnWifi = false,
        vpnOn = isVpnOn(ctx),
        offAppOpen = offAppForeground != null,
        userOff = userOff,
    )
    wasOnWifiOffRule = false
    // 离开「指定 Wi-Fi 开 VPN」的网络：网络回调比看门狗快，就地关掉，不用等那 5 秒
    val nowOnWifiRule = lastTransport == 1 &&
        WifiRule.matchesAny(cfg.wifiOn, currentSsid, currentBssid)
    val leavingWifiOn = shouldDropAfterLeavingWifiOn(
        onlyOnWifi = cfg.wifiOnOnly && cfg.wifiOn.isNotEmpty(),
        wasOnWifi = wasOnWifiRule,
        nowOnWifi = nowOnWifiRule,
        vpnOn = isVpnOn(ctx),
        moduleDriven = autoSession,
        offAppOpen = offAppForeground != null,
        userOff = userOff,
    )
    wasOnWifiRule = nowOnWifiRule
    if (leavingWifiOn) {
        log(ctx, LogCat.NET, "left wifi-on network -> turn off")
        turnOff("left wifi-on network")
        return
    }
    // 全局时段「只在这个时段用」：窗口外一律保持断开，压过 Wi-Fi / 目标应用等开启条件
    if (scheduleBlocksAutoStart(cfg)) {
        if (isVpnOn(ctx)) {
            log(ctx, LogCat.NET, "outside schedule window -> turn off")
            turnOff("outside schedule window")
        }
        return
    }
    // 「打开即关闭」的应用在前台时任何自动开启都不做，等它退出或目标应用回到前台
    if (offAppForeground != null) return
    val ssid = currentSsid
    // 连上某个 Wi-Fi 可能是「切到另一组」的理由：旁路由组只配了 Wi-Fi，没配应用。
    // cfg 换成命中组的等效配置，下面的 targets / wifiOn / 客户端都跟着变
    val group = ruleHit(cfg)
    val effective = if (group == null) cfg else cfg.forClient(group.rule.vpnPackage, group.rule.id)
    val targets = if (group == null) aliveTargets else group.matched.toSet()

    if (WifiRule.matchesAny(effective.wifiOn, ssid, currentBssid)) {
        // 网络类型总开关同样约束「指定 Wi-Fi 开 VPN」：判定链里这条规则要过
        // networkAllowed 闸门，这里也保持一致，否则模拟器和实际行为对不上
        if (!isNetworkAllowed(effective)) {
            if (isVpnOn(ctx)) {
                log(ctx, LogCat.NET, "wifi \"${ssidForLog(ctx, ssid)}\" matched, network type disabled -> turn off")
                turnOff("network type disabled")
            } else {
                log(ctx, LogCat.DIAG, "network type disabled, skip enabling")
            }
            return
        }
        log(
            ctx,
            LogCat.NET,
            "wifi \"${ssidForLog(ctx, ssid)}\" -> turn on" +
                (group?.let { " · ${groupTag(it.rule)}" } ?: ""),
        )
        // 这是一个新的开启意图，取消此前排队的关闭任务
        offToken++
        // 隧道已经连着、但连着的是别的客户端：走切换，别直接开新的
        when (maybeSwitch(ctx, group?.rule ?: cfg.defaultRule(), isVpnOn(ctx), cfg)) {
            SwitchDecision.STARTED, SwitchDecision.UNKNOWN -> {
                startWatchdog()
                return
            }
            // 冷却里这一拍不动，不代表不切了：排下一拍，别让用户卡在旧客户端上
            SwitchDecision.DEFERRED -> {
                log(ctx, LogCat.NET, "switch to ${effective.vpnPackage} postponed by cooldown")
                startWatchdog()
                return
            }
            SwitchDecision.NONE -> Unit
        }
        ensureVpn(ctx, effective, rule = group?.rule)
        startWatchdog()
        return
    }

    // 时段窗口 / 强制规则组 / 规则组时段是「没有目标应用也该开」的环境触发：
    // 网络切换是常见的恢复点（开机解锁、离开 Wi-Fi 关网络后切回），
    // 以前这里只处理 Wi-Fi 规则和目标应用，环境触发要等看门狗下一拍甚至根本没人叫醒
    if (hasIdleTrigger(cfg)) {
        if (!isNetworkAllowed(effective)) {
            if (isVpnOn(ctx)) {
                log(ctx, LogCat.NET, "idle trigger matched, network type disabled -> turn off")
                turnOff("network type disabled")
            } else {
                log(ctx, LogCat.DIAG, "network type disabled, skip idle trigger")
            }
            return
        }
        when (maybeSwitch(ctx, group?.rule ?: cfg.defaultRule(), isVpnOn(ctx), cfg)) {
            SwitchDecision.STARTED, SwitchDecision.UNKNOWN -> {
                startWatchdog()
                return
            }
            SwitchDecision.DEFERRED -> {
                log(ctx, LogCat.NET, "switch to ${effective.vpnPackage} postponed by cooldown")
                startWatchdog()
                return
            }
            SwitchDecision.NONE -> Unit
        }
        log(ctx, LogCat.NET, "idle trigger -> turn on")
        offToken++
        ensureVpn(ctx, effective, rule = group?.rule)
        startWatchdog()
        return
    }

    if (!anyTargetAllowedOnNetwork(effective, targets)) {
        if (isVpnOn(ctx)) {
            log(ctx, LogCat.NET, "network type disabled -> turn off")
            turnOff("network type disabled")
        }
        return
    }

    // 刚离开「指定 Wi-Fi 关 VPN」的网络：把 VPN 开回来。这一步不看当前有没有目标应用——
    // 这个开关的意思就是「出了这条网络就恢复」，非要等目标应用才开等于没实现。
    // 网络类型总开关还是要尊重，所以放在上面那一级之后
    if (leavingWifiOff) {
        log(ctx, LogCat.NET, "left wifi-off network -> turn on")
        // 新的开启意图，取消此前排队的关闭任务
        offToken++
        ensureVpn(ctx, effective, rule = group?.rule)
        startWatchdog()
        return
    }
    if (targets.isNotEmpty() && offAppForeground == null) {
        when (maybeSwitch(ctx, group?.rule ?: cfg.defaultRule(), isVpnOn(ctx), cfg)) {
            SwitchDecision.NONE -> ensureVpn(ctx, effective, rule = group?.rule)
            // 认不出隧道归谁时什么都不做：adopt 会把旧客户端的隧道记成这一组的
            SwitchDecision.UNKNOWN -> Unit
            SwitchDecision.DEFERRED ->
                log(ctx, LogCat.NET, "switch to ${effective.vpnPackage} postponed by cooldown")
            SwitchDecision.STARTED -> Unit
        }
        startWatchdog()
    }
}

/** 系统对 SSID 脱敏时返回的占位值 */
private const val UNKNOWN_SSID = "<unknown ssid>"
