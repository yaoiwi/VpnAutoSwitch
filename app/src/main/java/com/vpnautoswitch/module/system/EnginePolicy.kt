package com.vpnautoswitch.module.system

import com.vpnautoswitch.module.Config

/** 不依赖 Android 的核心判断，便于固定旧行为并覆盖时序边界。 */

internal enum class ForegroundKind { OFF_TARGET, TARGET, IGNORE }

internal fun foregroundKind(
    packageName: String,
    targets: Set<String>,
    offTargets: Set<String>,
): ForegroundKind = when {
    offTargets.contains(packageName) -> ForegroundKind.OFF_TARGET
    targets.contains(packageName) -> ForegroundKind.TARGET
    else -> ForegroundKind.IGNORE
}

internal fun isFreshOpen(lastForeground: String?, packageName: String, vpnPackage: String): Boolean =
    lastForeground != packageName && lastForeground != vpnPackage

internal fun shouldResumeAfterUserOff(freshOpen: Boolean): Boolean = freshOpen

/**
 * 「打开即关闭」的应用退出（进程结束 / 任务被划掉）后，要不要立刻重新对账。
 *
 * 进入这类应用时会停掉看门狗并关闭 VPN；如果退出后不重新拉起看门狗，
 * 有 Wi-Fi 开启规则 / 时段窗口这类「没有目标也该开」的触发条件时，
 * VPN 会一直停在断开状态，直到下一次网络变化或用户打开目标应用。
 *
 * 暂停中、锁屏断开中、模块停用或没有客户端时不恢复，交给各自的恢复入口处理。
 */
internal fun shouldResumeAfterOffSuppressor(
    enabled: Boolean,
    hasAnyClient: Boolean,
    paused: Boolean,
    screenOff: Boolean,
): Boolean = enabled && hasAnyClient && !paused && !screenOff

/**
 * 是不是「刚关掉」的这一小段时间。
 *
 * 断开后客户端常常自己重连，或系统按常驻设置把它拉回来；那一下不是用户打开的，
 * 再提示「VPN 已开启」会和他刚点的「关闭」正好相反。[sinceOffMs] 为负（时钟回拨）也不认。
 */
internal fun isFreshOff(sinceOffMs: Long, windowMs: Long = 3_000L): Boolean =
    sinceOffMs >= 0 && sinceOffMs < windowMs

/**
 * 这一拍的「连上」能不能归功于本轮的外部启动方式。
 *
 * 隧道通了有两种来源：本轮 startService / 发广播从无到有拉起来的，和命令发出前
 * 就已经存在的（客户端自己恢复的旧隧道，模块只是 [VpnSwitcher.adopt] 补个接管标记）。
 * 只有前者才算这种方式成功，否则会把客户端固定到一条虚假的通路上。
 *
 * 1.11.1 用 `!adopted` 一票否决，代价是把**所有** service 方式都判死了：走 service 的
 * 客户端（v2rayNG 等）隧道必然由自己的 VpnService 建、模块不写 active 标记，于是必然
 * adopt——结果这种方式永远记不住，每次都重新探测、多花几秒。其实 adopt 只说明
 * 「模块没写过 active 标记」，不能等价「隧道是旧的」。
 *
 * 真正的区分信号是 [firstUp]（连上这一拍 connectedAt 从 0 变来，即本轮从无到有）。
 * 于是：本轮新建的隧道即使 adopt 也归因；非 adopt 的（always-on 路径）照旧归因；
 * 只有「既有隧道 + 又走过 adopt」这一条才是 1.11.1 要防的误归因，继续否决。
 */
internal fun canAttributeExternalMode(
    pendingMode: String?,
    firstUp: Boolean,
    adopted: Boolean,
): Boolean = pendingMode != null && (firstUp || !adopted)

/**
 * 判定为「用户保持关闭」后，要不要压住客户端服务的自启。
 *
 * 隧道掉下来判为手动关闭时，客户端进程往往还活着（v2rayNG 的 CoreVpnService 是
 * START_STICKY）。模块已经停了看门狗、设了 userOff，不会再主动拉起；但系统或客户端
 * 自己会在几秒内把服务 bind 回来，用户看到的就是「关了磁贴，服务又开了」。
 * 这条路径不像强停那样经过 [EngineClose.finishVerifyOff]，所以要在这里单独补一次抑制。
 *
 * 只有进程还活着时才需要压；进程已经退出的场合没有自启源，压了也是白压。
 */
internal fun shouldSuppressClientAfterStayOff(clientAlive: Boolean, vpnPackage: String): Boolean =
    clientAlive && vpnPackage.isNotEmpty()

/** 连上后不到这么久就掉，算「客户端这次没连成」，而不是用户手动断开 */
internal const val STARTUP_FLAP_MS = 2_000L

/**
 * 目标应用还停在前台时的抖动窗口。
 *
 * 用户开着目标应用、刚连上就掉，意图很明确就是「要连上」，这时候把掉落当成
 * 手动断开是最容易误判的：日志里 15:02:57 连上、15:02:59 掉，按 2 秒窗口正好卡在
 * 边界上判成「保持关闭」，于是开着 Twitter 干等 18 秒才有网。
 * 窗口放到 6 秒，同时把重试次数照旧限死，不会和客户端无限拉扯。
 */
internal const val TARGET_FLAP_MS = 6_000L

/** 连上超过这么久才算「稳定」；不到这个时长不清零抖动重试次数，免得连不稳的客户端无限重试 */
internal const val STABLE_CONNECTION_MS = 8_000L

/**
 * 隧道刚连上就掉：这是客户端建隧道失败（有的客户端会先 establish 再断开），
 * 不是用户点了关闭。
 *
 * 这种一次性的抖动以前会被当成手动断开，于是 `userOff` 一直挂着，
 * 用户得退出再重新打开应用才会再连——日志里就是连上 1 秒后
 * `vpn dropped -> stay off until a target app is reopened`，然后干等几十秒。
 * 现在按「重试」处理，最多 [maxRetries] 次；真的连不稳才放弃。
 */
internal fun isStartupFlap(
    connectedForMs: Long,
    retries: Int,
    maxRetries: Int,
    windowMs: Long = STARTUP_FLAP_MS,
): Boolean = connectedForMs >= 0 && connectedForMs < windowMs && retries < maxRetries

/**
 * 隧道断掉、目标应用还停在前台时，要不要自己把它接回来。
 *
 * 原来这里还要求「客户端进程也还活着」，那条判断是反的：MIUI 这类 ROM 清后台时
 * 会把客户端连同 VPN 一起带走，此时隧道没了、目标应用还开着，模块却因为「进程不在」
 * 判成用户手动断开，于是 `userOff` 一挂、整个会话作废，用户得切走再切回才有网。
 * 进程被杀恰恰说明不是他点的断开——真要手动关，他得先切到客户端或设置，
 * 那一刻 [Engine.lastForeground] 就不是目标应用了，[targetForeground] 自然不成立。
 *
 * @param connectedForMs 这一轮隧道活了多久；[Long.MAX_VALUE] 表示不知道何时连上的
 */
internal fun shouldRecoverAfterDrop(
    targetForeground: Boolean,
    connectedForMs: Long,
    retries: Int,
    maxRetries: Int,
    windowMs: Long = TARGET_FLAP_MS,
    /**
     * 客户端刚刚主动停掉了自己的 VpnService。
     *
     * 用户从通知栏/控制中心点客户端自己的 VPN 磁贴断开时，前台 Activity 不会变——
     * 他多半正开着目标应用，下拉面板点一下就断。[targetForeground] 因此仍是 true，
     * 单看它会把这次「主动断开」误判成「客户端断流」，于是模块立刻把它重连回来，
     * 还弹出「VPN 已开启」——和用户刚点的「关闭」正好相反。
     *
     * 这种主动断开一定伴随客户端 stop 自己的服务；而断流、远端超时、ROM 清进程
     * 都不会走 stopService。所以用这个信号把「用户主动」从「要救」里摘出来。
     * 见 [ClientStopDetector]。
     */
    clientJustStopped: Boolean = false,
): Boolean =
    !clientJustStopped &&
        targetForeground &&
        // 抖动窗口内的掉落归 [isStartupFlap] 管，这里只接「用了一会儿才掉」
        connectedForMs >= windowMs &&
        connectedForMs != Long.MAX_VALUE &&
        retries < maxRetries

/**
 * 关闭时这条隧道是不是「用户自己连的」。
 *
 * [Engine.userOff] 只代表「上一轮我们判断他不要」，它会一直挂到下次打开目标应用。
 * 中间客户端或系统完全可能把隧道重新拉起来（日志 22:38 判了关闭，23:23 隧道又在），
 * 那时再按「用户自己连的」禁止强停，关闭链就只能放弃，VPN 一直挂到下次打开应用。
 *
 * 只有两种情况仍然算他的：前台就是 VPN 客户端（他刚在里面点了连接），
 * 或者距上次关闭还不到 [windowMs]（短时间内自己又连上，通常是从磁贴开的）。
 */
internal fun tunnelIsUserOwned(
    userOff: Boolean,
    foregroundIsClient: Boolean,
    sinceOffMs: Long,
    windowMs: Long = USER_OWN_TUNNEL_MS,
): Boolean = userOff && (foregroundIsClient || sinceOffMs in 0 until windowMs)

/** 关掉后这么久之内又连上，仍算「用户自己连的」；再久就是客户端/系统自己恢复的 */
internal const val USER_OWN_TUNNEL_MS = 120_000L

/**
 * 补偿重试要绕开正常冷却：把「上次动手时刻」往前挪到只剩 [retryMs] 冷却的位置。
 *
 * 外部控制模式的冷却有 6 秒，抖动一次就要再等 6 秒才轮到下一次尝试，
 * 用户感知是「开了应用要等十几秒才有网」。抖动后的重试只等几百毫秒。
 */
internal fun rewindForRetry(now: Long, lastApplyAt: Long, cooldownMs: Long, retryMs: Long): Long =
    minOf(lastApplyAt, now - cooldownMs + retryMs)

/** 模块版本变化（含首次安装）时清空旧日志，保证只看得到当前版本的记录。 */
internal fun shouldClearLogsOnBoot(previousVersion: Int, currentVersion: Int): Boolean =
    previousVersion != currentVersion

internal fun isNetworkAllowed(transport: Int, allowWifi: Boolean, allowMobile: Boolean): Boolean =
    when (transport) {
        1 -> allowWifi
        2 -> allowMobile
        else -> true
    }

/**
 * 全局时段配置成「只在这个时段用」且当前不在窗口内时，一切自动开启都必须被挡住。
 *
 * 引擎的多个事件入口（前台、网络、预热、解锁、切换接力）都要过同一道闸门，
 * 以前有的入口漏了，会出现「窗口外打开目标应用先连一下、看门狗下一拍再断开」的抖动。
 */
internal fun scheduleBlocksAutoStart(
    scheduleEnabled: Boolean,
    scheduleOffOutside: Boolean,
    inWindow: Boolean,
): Boolean = scheduleEnabled && scheduleOffOutside && !inWindow

/**
 * 带应用覆盖的网络判定。
 *
 * [mode] 为空表示跟随全局；`any` 无视全局开关——这是有意的：
 * 用户把某个应用单独设成「都允许」，就是想让它不受全局的 Wi-Fi / 移动数据限制。
 * 其余取值按「只在这种网络下生效」处理。
 */
internal fun isNetworkAllowedFor(
    transport: Int,
    mode: String,
    allowWifi: Boolean,
    allowMobile: Boolean,
): Boolean = when (mode) {
    Config.NET_ANY -> true
    Config.NET_WIFI -> transport == 1
    Config.NET_MOBILE -> transport == 2
    else -> isNetworkAllowed(transport, allowWifi, allowMobile)
}

/**
 * 一组存活目标里，是否至少有一个在当前网络下允许生效。
 *
 * 看门狗要靠它决定「网络不支持就断开」：只要还有一个目标能在当前网络下工作，
 * 就不能因为别的目标被限制而把隧道断掉。
 */
internal fun anyTargetAllowed(
    transport: Int,
    packages: Collection<String>,
    overrides: Map<String, String>,
    allowWifi: Boolean,
    allowMobile: Boolean,
): Boolean = packages.any {
    isNetworkAllowedFor(transport, overrides[it].orEmpty(), allowWifi, allowMobile)
}

internal fun shouldScheduleOffAfterDeath(removedTarget: Boolean, remainingTargets: Int): Boolean =
    removedTarget && remainingTargets == 0

/**
 * 离开一个目标后，剩下的是不是全是「挂在后台的残留进程」。
 *
 * 这里不看「离开的是不是刚在用的那个」，而是看现在有没有别的目标还停在前台：
 * 有就说明用户还在用别的目标，会话要留着；没有就说明目标全在后台，可以收掉。
 */
internal fun anotherTargetInForeground(
    foreground: String?,
    leavingPackage: String,
    aliveTargets: Set<String>,
): Boolean = foreground != null && foreground != leavingPackage && aliveTargets.contains(foreground)

/**
 * 这条「进程死亡」是不是上一轮进程的残留回调。
 *
 * AMS 处理死掉的进程时会先清理它的 ProcessRecord，应用重新启动时也可能再清一次；
 * 这些回调都带着正确的包名，单看包名分不出「用户退了」和「旧记录被清掉」。
 * 唯一可靠的区分是时间：刚 resume 过的应用，进程一定还活着。
 *
 * [lastForegroundAtMs] 为 0（本轮还没见过前台事件）时不作判断。
 */
internal fun isStaleProcessDeath(
    pkg: String,
    lastForeground: String?,
    lastForegroundAtMs: Long,
    now: Long,
    windowMs: Long,
): Boolean {
    if (lastForeground != pkg || lastForegroundAtMs <= 0L) return false
    val since = now - lastForegroundAtMs
    // since < 0 说明时钟被重置过（重启后 elapsedRealtime 变小），保守起见不拦
    return since in 0..windowMs
}

/**
 * 这条「任务被移除」是不是同一应用另一条任务记录的残留回调。
 *
 * 一条任务被移除之后，它不可能还停在前台。引擎里这个包仍是 lastForeground，
 * 就说明被移除的是另一条 task：浏览器每开一个窗口都会新建 task，旧的那条被系统
 * 清掉时同样回调 `removeTask(..., "remove-task")`，包名一点没错。
 *
 * 以前这种回调被当成「用户划掉了应用」，日志里就是「打开 → 两秒后 task removed
 * → 关 VPN」反复循环。真划掉时桌面会紧接着 resume，所以调用方还会再做一次
 * 延时复查，确认它确实离开了前台才真正处理。
 */
internal fun isStaleTaskRemoval(pkg: String, lastForeground: String?): Boolean = lastForeground == pkg

/**
 * 同一个包的「残留死亡」日志要不要写。
 *
 * 结论（忽略这次回调）每次都要照做，只有日志需要节流：一次切应用里 AMS 会为同一个包
 * 连着回调好几次，内容只差 pid，全打出来会淹没紧随其后的 reconcile 结论。
 * [lastAt] 为 0 表示这个包还没记过。
 */
internal fun shouldLogStaleDeath(
    now: Long,
    lastAt: Long,
    windowMs: Long = 1_000L,
): Boolean = lastAt == 0L || now - lastAt >= windowMs

/**
 * 这条「任务被移除」是不是我们自己把客户端界面拉到前台造成的。
 *
 * [isStaleTaskRemoval] 只在「被移除的包仍是 lastForeground」时生效；而打开客户端界面后
 * lastForeground 已经变成客户端包名，目标应用这条回调就一路畅通、直接把 VPN 关掉——
 * 拉起客户端的动作反而成了断线原因。
 *
 * [uiShownAt] 是最近一次打开界面的时刻，0 表示这次会话里没打开过。
 */
internal fun isUiInducedTaskRemoval(now: Long, uiShownAt: Long, windowMs: Long): Boolean =
    uiShownAt != 0L && now - uiShownAt in 0..windowMs

/**
 * 目标应用是否仍在冷启动的「前台尚未确立」宽限窗口内（#30）。
 *
 * 必须同时满足：包名对得上、窗口未过期、进程还活着。进程已经没了说明用户
 * 点了又立刻退出，这时不能拦，否则 VPN 会白白多开十秒。
 * [graceUntil] 减去 [now] 超过 [windowMs] 视为时钟回拨，保守不拦。
 */
internal fun inLaunchGrace(
    now: Long,
    gracePkg: String?,
    graceUntil: Long,
    pkg: String,
    processAlive: Boolean,
    windowMs: Long,
): Boolean {
    if (!processAlive) return false
    return inLaunchGraceWindow(now, gracePkg, graceUntil, pkg, windowMs)
}

/**
 * 只按时间窗口判断宽限，不看进程列表。
 *
 * 用在「刚回到前台、进程表却还没刷出来」的场合：日志 10:44:47 Twitter 刚 foreground
 * （46ms 前），看门狗拿 runningAppProcesses 判 target process gone 把刚连上的 VPN
 * 关掉了。targets 里有这个包、窗口也还在，就说明不是用户退出。
 */
internal fun inLaunchGraceWindow(
    now: Long,
    gracePkg: String?,
    graceUntil: Long,
    pkg: String,
    windowMs: Long,
): Boolean {
    if (now < 0L || gracePkg == null || gracePkg != pkg || graceUntil <= 0L) return false
    val remaining = graceUntil - now
    return remaining in 1..windowMs
}

/** 看门狗快拍时，时段/电量这类环境读数要不要重刷 */
internal fun shouldRefreshEnv(now: Long, lastAt: Long, minIntervalMs: Long): Boolean =
    lastAt == 0L || now < lastAt || now - lastAt >= minIntervalMs

/**
 * 离开一个目标后，是不是该把整段会话收掉。
 *
 * 三种口径：
 * - [Config.DISMISS_CURRENT] 只认「刚在用的那个」，后台残留的进程不影响会话；
 * - [Config.DISMISS_ANY] 目标都在后台时，划掉任意一个也算会话结束；
 * - [Config.DISMISS_ALL] 不收，等最后一个目标也走掉，由 reconcile 关闭。
 *
 * 不管哪种口径，只要有别的目标还停在前台就不收——那是用户正在用的那个。
 */
internal fun shouldEndSessionOnLeave(
    removedWasForeground: Boolean,
    remainingTargets: Int,
    dismissMode: String = Config.DISMISS_CURRENT,
    anotherTargetInForeground: Boolean = false,
): Boolean = when {
    remainingTargets <= 0 -> false
    anotherTargetInForeground -> false
    dismissMode == Config.DISMISS_ALL -> false
    dismissMode == Config.DISMISS_ANY -> true
    else -> removedWasForeground
}

/**
 * 关后守卫是否继续观察。
 *
 * 只在「没有接管常驻设置」时才有意义：always-on 模式关掉设置就断了，
 * 只有靠重启 VpnService 拉起的外部控制模式，才可能被客户端自己再拉回来。
 */
internal fun shouldGuard(
    guardEnabled: Boolean,
    tookOwnership: Boolean,
    attempts: Int,
    maxAttempts: Int,
    closable: Boolean,
): Boolean = guardEnabled && !tookOwnership && closable && attempts <= maxAttempts

/** 观察间隔递增，前密后疏，避免 8 秒里反复唤醒 */
internal fun nextGuardInterval(currentMs: Long): Long =
    (currentMs * 1.6f).toLong().coerceAtMost(2_400L)

/**
 * 快捷磁贴能不能点。
 *
 * 磁贴是**切换**语义，不是「关闭」：VPN 已经断开时再点一次会把它打开。
 * 关闭链和关后守卫各自都会走一遍磁贴，两条链挨得太近时就会互相抵消，
 * 日志里表现为「关掉又起来」和重复的 `vpn is down (qs tile)`。
 */
internal fun tileToggleAllowed(now: Long, lastToggleAt: Long, guardMs: Long): Boolean =
    lastToggleAt == 0L || now - lastToggleAt >= guardMs

/** 关闭链里的一步，顺序由 [stopOrder] 决定 */
