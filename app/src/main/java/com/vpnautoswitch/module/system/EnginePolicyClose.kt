package com.vpnautoswitch.module.system

import com.vpnautoswitch.module.Config

/** 不依赖 Android 的核心判断，便于固定旧行为并覆盖时序边界。 */
internal enum class StopStep { BROADCAST, ACTIVITY, TILE, FORCE_STOP }

/**
 * 关闭链的步骤顺序。
 *
 * 只决定「允许尝试哪些步骤」，不判断运行时是否真的成功；
 * 这样关闭逻辑可以脱离 Android 环境做回归测试。
 */
/**
 * 关闭时第一阶段是否允许直接强制停止客户端。
 *
 * 开了「保留客户端进程」就先只用温和手段（停止广播 / 快捷磁贴），
 * 让进程活着；确实关不掉时 Engine 再单独补一次强停。
 * 用户主动开了「直接强制停止」时以他的选择为准——那个开关本身就意味着不要留进程。
 */
internal fun allowForceStopOnClose(
    forceStopEnabled: Boolean,
    keepClientAlive: Boolean,
    directForceStop: Boolean = false,
): Boolean = forceStopEnabled && (directForceStop || !keepClientAlive)

/**
 * 关闭链结束后要不要接力启动关后守卫。
 *
 * 两个条件是「什么时候需要盯」：没接管常驻设置（接管了系统自己会 unbind），
 * 以及关闭前隧道确实是通的（本来就没连，没什么好守的）。
 * 用户手动关过的那条隧道不守——他已经明确表达了「不要它」，再盯着关第二次是越权。
 */
internal fun shouldHandOffToGuard(
    guardEnabled: Boolean,
    tookOwnership: Boolean,
    wasActive: Boolean,
    wasUserOff: Boolean,
): Boolean = guardEnabled && !tookOwnership && wasActive && !wasUserOff

/**
 * 关闭链正在跑的时候，守卫不许动手。
 *
 * 守卫和主链用的是同一套手段（停止广播 → 磁贴 → 强停），同时跑会互相作废对方排队的复查，
 * 日志里就是同一秒两条 verify、磁贴被点两次、强停计数从 1 重来。
 * [busyMs] 是兜底：主链某条路径被代次作废后没人释放标志，超时后守卫自行接管。
 */
internal fun guardMayAct(busy: Boolean, busyForMs: Long, maxBusyMs: Long): Boolean =
    !busy || busyForMs >= maxBusyMs

/**
 * 锁屏到点后是否断开。
 *
 * [screenOn] 在计时期间又亮屏了就不要再断；[configuredMinutes] 只用于展示与兜底校验，
 * 真正的计时由调用方的定时器负责。
 */
internal fun shouldDisconnectOnScreenOff(
    enabled: Boolean,
    screenOn: Boolean,
    hasTunnel: Boolean,
    elapsedMs: Long,
    configuredMinutes: Int,
): Boolean =
    enabled &&
        !screenOn &&
        hasTunnel &&
        elapsedMs >= configuredMinutes.coerceIn(1, 120) * 60_000L

internal fun stopOrder(
    hasPackage: Boolean,
    allowActivityUi: Boolean,
    hasTile: Boolean,
    forceStopEnabled: Boolean,
    directForceStop: Boolean = false,
): List<StopStep> {
    // 「直接强制停止」跳过所有温和手段：用户嫌中间过程慢或客户端不响应时用
    if (directForceStop && forceStopEnabled) return listOf(StopStep.FORCE_STOP)
    if (!hasPackage) {
        return if (forceStopEnabled) listOf(StopStep.FORCE_STOP) else emptyList()
    }
    val steps = mutableListOf(StopStep.BROADCAST)
    if (allowActivityUi) steps += StopStep.ACTIVITY
    if (hasTile) steps += StopStep.TILE
    if (forceStopEnabled) steps += StopStep.FORCE_STOP
    return steps
}

/** 停止广播的等待时长：service 模式大多不响应，少等一会儿 */
internal fun broadcastWaitMs(isServiceMode: Boolean): Long = if (isServiceMode) 700L else 1_200L

/**
 * 连续这么多次发 STOP 广播都没反应，就别再等了。
 *
 * 等待窗口是 700~1200 毫秒，专门留给「会响应广播」的客户端。FlClash 改版这类只认
 * VpnService 的客户端从来不响应，每次关闭都白等满一个窗口。跳过之后还有
 * stopService / 磁贴 / 强停兜底，最坏情况只是多走一步，不会关不掉。
 *
 * 只统计「连着没反应」：中间成功过一次就清零（客户端可能升级了新行为）。
 */
internal fun shouldSkipBroadcast(failures: Int, threshold: Int = 2): Boolean = failures >= threshold

/**
 * 是否处理“从最近任务划掉”。
 *
 * 只有目标应用、功能开启、没有暂停/关闭规则压制，并且这个包确实在存活集合里时才处理，
 * 避免把任务恢复、分屏里另一个任务等场景误判成退出。
 */
internal fun shouldHandleTaskRemoval(
    enabled: Boolean,
    featureEnabled: Boolean,
    paused: Boolean,
    offAppForeground: Boolean,
    wifiSuppressed: Boolean,
    target: Boolean,
    aliveTarget: Boolean,
): Boolean =
    taskRemovalVerdict(
        enabled = enabled,
        featureEnabled = featureEnabled,
        paused = paused,
        offAppForeground = offAppForeground,
        wifiSuppressed = wifiSuppressed,
        target = target,
        aliveTarget = aliveTarget,
    ) == TaskRemovalVerdict.HANDLE

/** 划掉任务时可能卡在哪一步 */
internal enum class TaskRemovalVerdict {
    /** 该关 */
    HANDLE,
    DISABLED,
    FEATURE_OFF,
    PAUSED,
    OFF_APP_FOREGROUND,
    WIFI_SUPPRESSED,
    NOT_TARGET,
    NOT_ALIVE,
}

/**
 * 和 [shouldHandleTaskRemoval] 同一套判定，但说清是哪一条不满足。
 *
 * 原来七个条件串成一串 `&&`，任一条不满足就静默 return。issue #16 里用户
 * 三指上滑关掉应用、VPN 没断开，日志里干干净净，只能靠读代码猜是哪些条件
 * 没满足——而其中多数是配置问题，用户自己就能改。
 */
/**
 * 这个包是不是默认组或任意启用规则组的目标应用。
 *
 * 「划掉任务」的主路径和延时复查必须共用同一份口径：以前复查只查
 * [Config.targets]，规则组应用走「仍是前台应用 → 两秒后复查」这条路径时
 * 会被判成 NOT_TARGET，划掉后 VPN 不断。
 */
internal fun isTargetPackage(cfg: Config, pkg: String): Boolean =
    cfg.targets.contains(pkg) ||
        cfg.rules.any { it.enabled && it.vpnPackage.isNotEmpty() && pkg in it.targets }

/** 默认组或任意启用规则组正在使用的 VPN 客户端（适配向导可按组逐个测试） */
internal fun isConfiguredClient(cfg: Config, pkg: String): Boolean =
    pkg.isNotEmpty() && (pkg == cfg.vpnPackage ||
        cfg.rules.any { it.enabled && it.vpnPackage == pkg })

/**
 * 预热请求里的客户端是否还在当前配置里。
 *
 * 多组配置下顶层 `cfg.vpnPackage` 只是默认组的客户端，关掉规则组自己的客户端后
 * 拿它和 [PrewarmRequest.vpnPackage] 比较会把所有规则组客户端的预热一律判成
 * 「客户端已变」而取消。这里按完整客户端集合判断：包从配置里彻底移除才取消。
 */
internal fun prewarmClientStillConfigured(cfg: Config, pkg: String): Boolean =
    pkg.isNotEmpty() && pkg in cfg.knownClients()

internal fun taskRemovalVerdict(
    enabled: Boolean,
    featureEnabled: Boolean,
    paused: Boolean,
    offAppForeground: Boolean,
    wifiSuppressed: Boolean,
    target: Boolean,
    aliveTarget: Boolean,
): TaskRemovalVerdict = when {
    !enabled -> TaskRemovalVerdict.DISABLED
    !featureEnabled -> TaskRemovalVerdict.FEATURE_OFF
    paused -> TaskRemovalVerdict.PAUSED
    offAppForeground -> TaskRemovalVerdict.OFF_APP_FOREGROUND
    wifiSuppressed -> TaskRemovalVerdict.WIFI_SUPPRESSED
    !target -> TaskRemovalVerdict.NOT_TARGET
    !aliveTarget -> TaskRemovalVerdict.NOT_ALIVE
    else -> TaskRemovalVerdict.HANDLE
}

/** 日志里那句话，说给用户看，不说给代码看 */
internal fun taskRemovalSkipReason(verdict: TaskRemovalVerdict): String = when (verdict) {
    TaskRemovalVerdict.HANDLE -> ""
    TaskRemovalVerdict.DISABLED -> "自动开关已关闭"
    TaskRemovalVerdict.FEATURE_OFF -> "「划掉最近任务即断开」没开"
    TaskRemovalVerdict.PAUSED -> "自动联动已暂停"
    TaskRemovalVerdict.OFF_APP_FOREGROUND -> "正在用「打开即关闭」的应用"
    TaskRemovalVerdict.WIFI_SUPPRESSED -> "当前 Wi-Fi 在关闭列表里"
    TaskRemovalVerdict.NOT_TARGET -> "不在目标应用列表"
    TaskRemovalVerdict.NOT_ALIVE -> "已不在存活集合，按正常退出处理"
}

/** null 表示进程列表不可信，不能当成全部死亡。 */
internal fun shouldEnsureForProcessState(anyTargetAlive: Boolean?): Boolean = anyTargetAlive != false

/**
 * 重写常驻设置前要等多久。
 *
 * 首次（[reapplyCount] 为 0）用 [firstMs]：这时往往只是客户端还没把隧道建好，
 * 等一个完整的建隧道时间就够，没必要按「防打断」的 12 秒硬等。
 * 连续失败以后才拉长，避免反复 unbind 把正在建隧道的过程打断。
 */
internal fun reapplyInterval(
    reapplyCount: Int,
    maxFastReapply: Int = 4,
    fastMs: Long = 6_000L,
    slowMs: Long = 60_000L,
    firstMs: Long = fastMs,
): Long = when {
    reapplyCount <= 0 -> firstMs
    reapplyCount >= maxFastReapply -> slowMs
    else -> fastMs
}

/**
 * 看门狗下一拍的间隔。
 *
 * 已经发起连接但隧道还没起来时用短间隔，免得「第一次没连上、第二次要等 5 秒」；
 * 连续快跑 [maxFastTicks] 拍仍未连上就退回常规间隔，避免长期高频轮询耗电。
 */
internal fun reconcileDelay(
    connected: Boolean,
    connectingTicks: Int,
    maxFastTicks: Int = 8,
    fastMs: Long = 900L,
    normalMs: Long = 5_000L,
): Long = if (!connected && connectingTicks < maxFastTicks) fastMs else normalMs

internal fun cooldownReady(now: Long, lastAt: Long, cooldownMs: Long): Boolean =
    now - lastAt >= cooldownMs

/**
 * 外部控制模式下，是否该「等客户端把隧道建完」而不是再发一次启动请求。
 *
 * 客户端进程还活着，说明上一次启动请求已经被系统接受，隧道多半正在建；
 * 这时候再 startService，不少客户端会把它当成一次新的连接，把正在建的那条推倒重来
 * （日志里就是「启动两次 → 7~11 秒才通，通了又掉」）。
 * 只在「本轮已经启动过、进程还在、距开始不超过 [graceMs]」时等待，
 * 超过 [graceMs] 后照常重试，免得客户端真的卡死时一直干等。
 */
internal fun waitForClientInit(
    alreadyStarted: Boolean,
    sinceStartMs: Long,
    processAlive: Boolean,
    graceMs: Long,
): Boolean = alreadyStarted && processAlive && sinceStartMs in 0 until graceMs

internal fun shouldRunDelayedStart(
    token: Int,
    currentToken: Int,
    scheduledVpnPackage: String,
    enabled: Boolean,
    currentVpnPackage: String,
    offAppForeground: Boolean,
    userOff: Boolean,
    wifiSuppressed: Boolean,
    networkAllowed: Boolean,
    hasAliveTarget: Boolean,
    wifiOnActive: Boolean,
    hasTunnel: Boolean = false,
    scheduledInFront: Boolean = false,
): Boolean =
    token == currentToken &&
        enabled &&
        currentVpnPackage.isNotEmpty() &&
        currentVpnPackage == scheduledVpnPackage &&
        !offAppForeground &&
        !userOff &&
        !wifiSuppressed &&
        networkAllowed &&
        // 目标进程刚起来的那几百毫秒里 aliveTargets 还是空的（launching 阶段
        // 只知道包名、拿不到进程），这时候取消排队启动，等于把「打开应用」最该
        // 抓的那一拍丢掉，白等下一个 4 秒宽限。日志 17:47:32 启动、17:47:33
        // 就被这条判掉，attempt 1 根本没发出去。
        (hasAliveTarget || wifiOnActive || scheduledInFront) &&
        // 排队的这几百毫秒里隧道可能已经通了：这时再发一次启动，客户端会把刚建好的
        // 隧道推倒重建（日志 02:00:31 连上、02:00:36 掉就是这么来的）
        !hasTunnel

internal fun shouldRunDelayedOff(
    token: Int,
    currentToken: Int,
    hasAliveTarget: Boolean,
    wifiOnActive: Boolean,
): Boolean = token == currentToken && !hasAliveTarget && !wifiOnActive

/**
 * 失效的关闭链是否仍占着 busy 标志。
 *
 * 只有当前代次才允许自己清理；更旧或更新的代次都不能动，否则会把新链的 busy 标志清掉。
 */
internal fun ownsCloseChainBusy(generation: Int, closeChainGen: Int): Boolean =
    generation == closeChainGen

internal fun isCloseChainValid(
    generation: Int,
    currentGeneration: Int,
    expectedVpnPackage: String,
    currentVpnPackage: String,
    canTouchVpn: Boolean,
): Boolean =
    generation == currentGeneration &&
        currentVpnPackage == expectedVpnPackage &&
        canTouchVpn

/** 预热前的判定结果：要么现在动手，要么再等等，要么这一轮就别做 */
internal enum class PrewarmGate { GO, WAIT_CHAIN, WAIT_GUARD, WAIT_TIME, SKIP_TRANSPORT, SKIP_ALIVE, SKIP_FORCE_STOP }

/**
 * 「保留客户端进程」能不能现在就 bind。
 *
 * 顺序就是优先级：主链没跑完不动手，守卫还在盯不动手，时间没到不动手；
 * 隧道还连着、进程还活着、刚强停过，都属于这一轮不该预热。
 * 预热会把客户端从后台叫醒，对「关闭后继续抑制」是纯干扰，所以这两条链必须先收尾。
 */
internal fun prewarmGate(
    chainRunning: Boolean,
    now: Long,
    guardUntil: Long,
    notBefore: Long,
    hasTransport: Boolean,
    processAlive: Boolean,
    sinceForceStopMs: Long,
    forceStopGuardMs: Long,
): PrewarmGate = when {
    chainRunning -> PrewarmGate.WAIT_CHAIN
    now < guardUntil -> PrewarmGate.WAIT_GUARD
    now < notBefore -> PrewarmGate.WAIT_TIME
    hasTransport -> PrewarmGate.SKIP_TRANSPORT
    processAlive -> PrewarmGate.SKIP_ALIVE
    sinceForceStopMs < forceStopGuardMs -> PrewarmGate.SKIP_FORCE_STOP
    else -> PrewarmGate.GO
}

/** 客户端测试里，隧道要连续保持多久才算「这条路能用」 */
internal const val CLIENT_TEST_HOLD_MS = 6_000L

/**
 * 客户端测试看到的隧道是否已经稳住。
 *
 * 有的客户端能建隧道，两三秒后自己退出，隧道只活五秒（#21）。看到第一帧就
 * 判成功并把启动方式固定下来，之后每次自动启动都走这条死路，用户看到的是
 * 「闪一下就连上又断」。所以要连续保持一段才认。
 *
 * @param upSince 第一次看到隧道的时刻；0 表示还没看到
 */
internal fun clientTestStillHolding(upSince: Long, now: Long): Boolean =
    upSince != 0L && now - upSince >= CLIENT_TEST_HOLD_MS

/** 接管标记与隧道不一致，撑到这个时长就判为陈旧 */
internal const val STALE_ACTIVE_MS = 20_000L

/**
 * 刚发起连接时，通知继续按「已连接」显示的宽限。
 *
 * 隧道从写完设置到真的起来要一两秒，慢的客户端能到十秒。这段时间里按隧道判会在
 * 通知栏闪一下「未连接」，看着像开失败了。比最慢的成功案例再留一点余量。
 */
internal const val DISPLAY_CONNECTING_MS = 15_000L

/**
 * 「标记说开着、隧道却没了」这个状态，现在能不能清掉。
 *
 * 用户在客户端里手动断开、或者客户端被系统杀掉之后，接管标记还是 1。
 * 磁贴、通知、以及关闭链里「能不能动 VPN」都读它，于是一直显示「已连接」，
 * 或者把别人的隧道当成自己的。
 *
 * 不能一看到不一致就清：客户端可能只是断了一拍又自己连回来。所以要求连续
 * [STALE_ACTIVE_MS] 都看不到隧道——这个时长比最慢的冷启动还长一截。
 *
 * @param staleSince 第一次发现不一致的时刻，0 表示这一拍才刚发现
 */
internal fun staleActiveExpired(now: Long, staleSince: Long): Boolean =
    staleSince != 0L && now - staleSince >= STALE_ACTIVE_MS

/**
 * 离开「指定 Wi-Fi 开 VPN」的网络时，这一拍要不要主动断开。
 *
 * 只在「上一拍还在这条网络上、这一拍已经离开」的那一次成立：每拍都判的话，
 * 在外面打开目标应用会立刻被关掉，变成「开了又断」。
 *
 * 另外几种情况都不动它：VPN 本来就没开、不是模块拉起的（用户自己连的）、
 * 「打开即关闭」的应用还压着、用户手动关过（他本来就想关着）。
 */
internal fun shouldDropAfterLeavingWifiOn(
    onlyOnWifi: Boolean,
    wasOnWifi: Boolean,
    nowOnWifi: Boolean,
    vpnOn: Boolean,
    moduleDriven: Boolean,
    offAppOpen: Boolean,
    userOff: Boolean,
): Boolean = onlyOnWifi && wasOnWifi && !nowOnWifi && vpnOn && moduleDriven &&
    !offAppOpen && !userOff

/**
 * 离开「指定 Wi-Fi 关 VPN」的网络时，这一拍要不要主动把 VPN 开回来。
 *
 * 和上面那条对称，但方向相反：这里是「上一拍在关闭名单里、这一拍离开了」。
 * 每拍都判的话，在别处打开目标应用会立刻又被判成「刚离开」再开一次，
 * 所以同样只看那一次翻转。
 *
 * 另外几种情况都不动它：VPN 本来就开着（没事可做）、「打开即关闭」的应用
 * 还压着、用户手动关过（他刚在通知栏点掉，不该被我们顶回来）。
 */
internal fun shouldStartAfterLeavingWifiOff(
    resumeOnLeave: Boolean,
    wasOnWifi: Boolean,
    nowOnWifi: Boolean,
    vpnOn: Boolean,
    offAppOpen: Boolean,
    userOff: Boolean,
): Boolean = resumeOnLeave && wasOnWifi && !nowOnWifi && !vpnOn && !offAppOpen && !userOff

/**
 * importance 不高于这个值就算目标「仍在屏幕上」。
 *
 * 100 前台、125 前台服务、150 锁屏（交给锁屏断开那条功能处理）、
 * 200 可见（分屏另一侧 / 小窗 / 画中画，部分 ROM 会报 200）。
 * 再往下 300 SERVICE、400 CACHED 才是真的退到后台。
 */
internal const val BACKGROUND_PRESENT_IMPORTANCE = 200

internal fun processCountsAsPresent(importance: Int): Boolean =
    importance in 0..BACKGROUND_PRESENT_IMPORTANCE

/**
 * 这一轮「退出后自动断开」是否对该组生效。
 *
 * 全局开关是总闸，关着时一律不生效；打开后只有名单里勾选的目标应用才算数，
 * 未勾选（包括从未单独设过）的应用默认不生效。有最近前台目标时以它为准：
 * 用户最后用的是那个应用，它退到后台且被勾选才算「退出」；没有记录时才看组里
 * 有没有被勾选的目标，避免规则组 / 进程表异常时功能整个失效。
 */
internal fun backgroundCloseApplies(
    globalEnabled: Boolean,
    enabledApps: Set<String>,
    targets: Set<String>,
    lastForegroundTarget: String?,
): Boolean {
    if (!globalEnabled || targets.isEmpty()) return false
    val last = lastForegroundTarget?.takeIf { it in targets }
    return if (last != null) last in enabledApps else targets.any { it in enabledApps }
}

/**
 * 实验性「退出后自动断开」的计时推进。
 *
 * 目标退到后台（进程还活着）后开始计时，宽限期内回到屏幕就清零；
 * 到点返回 due = true，由看门狗断开并结束会话。
 *
 * @param enabled 配置开关；关着时永远不启动计时
 * @param present 目标是否仍在屏幕上；null 表示进程表读不到，按在场处理，不冒险关
 * @param armedAt 之前的计时起点，0 表示未计时
 * @return Pair(新的计时起点, 是否到点该断开)
 */
internal fun advanceBackgroundClose(
    enabled: Boolean,
    present: Boolean?,
    now: Long,
    armedAt: Long,
    graceMs: Long,
): Pair<Long, Boolean> {
    if (!enabled || present != false) return 0L to false
    if (armedAt <= 0L || now < armedAt) return now to false
    if (now - armedAt >= graceMs) return 0L to true
    return armedAt to false
}
