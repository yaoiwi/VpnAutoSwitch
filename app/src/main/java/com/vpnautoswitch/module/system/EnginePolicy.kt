package com.vpnautoswitch.module.system

import com.vpnautoswitch.module.Config

/** 不依赖 Android 的核心判断，便于固定旧行为并覆盖时序边界。 */
internal object EnginePolicy {

    enum class ForegroundKind { OFF_TARGET, TARGET, IGNORE }

    fun foregroundKind(
        packageName: String,
        targets: Set<String>,
        offTargets: Set<String>,
    ): ForegroundKind = when {
        offTargets.contains(packageName) -> ForegroundKind.OFF_TARGET
        targets.contains(packageName) -> ForegroundKind.TARGET
        else -> ForegroundKind.IGNORE
    }

    fun isFreshOpen(lastForeground: String?, packageName: String, vpnPackage: String): Boolean =
        lastForeground != packageName && lastForeground != vpnPackage

    fun shouldResumeAfterUserOff(freshOpen: Boolean): Boolean = freshOpen

    /**
     * 是不是「刚关掉」的这一小段时间。
     *
     * 断开后客户端常常自己重连，或系统按常驻设置把它拉回来；那一下不是用户打开的，
     * 再提示「VPN 已开启」会和他刚点的「关闭」正好相反。[sinceOffMs] 为负（时钟回拨）也不认。
     */
    fun isFreshOff(sinceOffMs: Long, windowMs: Long = 3_000L): Boolean =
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
    fun canAttributeExternalMode(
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
    fun shouldSuppressClientAfterStayOff(clientAlive: Boolean, vpnPackage: String): Boolean =
        clientAlive && vpnPackage.isNotEmpty()

    /** 连上后不到这么久就掉，算「客户端这次没连成」，而不是用户手动断开 */
    const val STARTUP_FLAP_MS = 2_000L

    /**
     * 目标应用还停在前台时的抖动窗口。
     *
     * 用户开着目标应用、刚连上就掉，意图很明确就是「要连上」，这时候把掉落当成
     * 手动断开是最容易误判的：日志里 15:02:57 连上、15:02:59 掉，按 2 秒窗口正好卡在
     * 边界上判成「保持关闭」，于是开着 Twitter 干等 18 秒才有网。
     * 窗口放到 6 秒，同时把重试次数照旧限死，不会和客户端无限拉扯。
     */
    const val TARGET_FLAP_MS = 6_000L

    /** 连上超过这么久才算「稳定」；不到这个时长不清零抖动重试次数，免得连不稳的客户端无限重试 */
    const val STABLE_CONNECTION_MS = 8_000L

    /**
     * 隧道刚连上就掉：这是客户端建隧道失败（有的客户端会先 establish 再断开），
     * 不是用户点了关闭。
     *
     * 这种一次性的抖动以前会被当成手动断开，于是 `userOff` 一直挂着，
     * 用户得退出再重新打开应用才会再连——日志里就是连上 1 秒后
     * `vpn dropped -> stay off until a target app is reopened`，然后干等几十秒。
     * 现在按「重试」处理，最多 [maxRetries] 次；真的连不稳才放弃。
     */
    fun isStartupFlap(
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
    fun shouldRecoverAfterDrop(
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
    fun tunnelIsUserOwned(
        userOff: Boolean,
        foregroundIsClient: Boolean,
        sinceOffMs: Long,
        windowMs: Long = USER_OWN_TUNNEL_MS,
    ): Boolean = userOff && (foregroundIsClient || sinceOffMs in 0 until windowMs)

    /** 关掉后这么久之内又连上，仍算「用户自己连的」；再久就是客户端/系统自己恢复的 */
    const val USER_OWN_TUNNEL_MS = 120_000L

    /**
     * 补偿重试要绕开正常冷却：把「上次动手时刻」往前挪到只剩 [retryMs] 冷却的位置。
     *
     * 外部控制模式的冷却有 6 秒，抖动一次就要再等 6 秒才轮到下一次尝试，
     * 用户感知是「开了应用要等十几秒才有网」。抖动后的重试只等几百毫秒。
     */
    fun rewindForRetry(now: Long, lastApplyAt: Long, cooldownMs: Long, retryMs: Long): Long =
        minOf(lastApplyAt, now - cooldownMs + retryMs)

    /** 模块版本变化（含首次安装）时清空旧日志，保证只看得到当前版本的记录。 */
    fun shouldClearLogsOnBoot(previousVersion: Int, currentVersion: Int): Boolean =
        previousVersion != currentVersion

    fun isNetworkAllowed(transport: Int, allowWifi: Boolean, allowMobile: Boolean): Boolean =
        when (transport) {
            1 -> allowWifi
            2 -> allowMobile
            else -> true
        }

    /**
     * 带应用覆盖的网络判定。
     *
     * [mode] 为空表示跟随全局；`any` 无视全局开关——这是有意的：
     * 用户把某个应用单独设成「都允许」，就是想让它不受全局的 Wi-Fi / 移动数据限制。
     * 其余取值按「只在这种网络下生效」处理。
     */
    fun isNetworkAllowedFor(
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
    fun anyTargetAllowed(
        transport: Int,
        packages: Collection<String>,
        overrides: Map<String, String>,
        allowWifi: Boolean,
        allowMobile: Boolean,
    ): Boolean = packages.any {
        isNetworkAllowedFor(transport, overrides[it].orEmpty(), allowWifi, allowMobile)
    }

    fun shouldScheduleOffAfterDeath(removedTarget: Boolean, remainingTargets: Int): Boolean =
        removedTarget && remainingTargets == 0

    /**
     * 离开一个目标后，剩下的是不是全是「挂在后台的残留进程」。
     *
     * 这里不看「离开的是不是刚在用的那个」，而是看现在有没有别的目标还停在前台：
     * 有就说明用户还在用别的目标，会话要留着；没有就说明目标全在后台，可以收掉。
     */
    fun anotherTargetInForeground(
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
    fun isStaleProcessDeath(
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
    fun isStaleTaskRemoval(pkg: String, lastForeground: String?): Boolean = lastForeground == pkg

    /**
     * 同一个包的「残留死亡」日志要不要写。
     *
     * 结论（忽略这次回调）每次都要照做，只有日志需要节流：一次切应用里 AMS 会为同一个包
     * 连着回调好几次，内容只差 pid，全打出来会淹没紧随其后的 reconcile 结论。
     * [lastAt] 为 0 表示这个包还没记过。
     */
    fun shouldLogStaleDeath(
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
    fun isUiInducedTaskRemoval(now: Long, uiShownAt: Long, windowMs: Long): Boolean =
        uiShownAt != 0L && now - uiShownAt in 0..windowMs

    /**
     * 目标应用是否仍在冷启动的「前台尚未确立」宽限窗口内（#30）。
     *
     * 必须同时满足：包名对得上、窗口未过期、进程还活着。进程已经没了说明用户
     * 点了又立刻退出，这时不能拦，否则 VPN 会白白多开十秒。
     * [graceUntil] 减去 [now] 超过 [windowMs] 视为时钟回拨，保守不拦。
     */
    fun inLaunchGrace(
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
    fun inLaunchGraceWindow(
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
    fun shouldRefreshEnv(now: Long, lastAt: Long, minIntervalMs: Long): Boolean =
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
    fun shouldEndSessionOnLeave(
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
    fun shouldGuard(
        guardEnabled: Boolean,
        tookOwnership: Boolean,
        attempts: Int,
        maxAttempts: Int,
        closable: Boolean,
    ): Boolean = guardEnabled && !tookOwnership && closable && attempts <= maxAttempts

    /** 观察间隔递增，前密后疏，避免 8 秒里反复唤醒 */
    fun nextGuardInterval(currentMs: Long): Long =
        (currentMs * 1.6f).toLong().coerceAtMost(2_400L)

    /**
     * 快捷磁贴能不能点。
     *
     * 磁贴是**切换**语义，不是「关闭」：VPN 已经断开时再点一次会把它打开。
     * 关闭链和关后守卫各自都会走一遍磁贴，两条链挨得太近时就会互相抵消，
     * 日志里表现为「关掉又起来」和重复的 `vpn is down (qs tile)`。
     */
    fun tileToggleAllowed(now: Long, lastToggleAt: Long, guardMs: Long): Boolean =
        lastToggleAt == 0L || now - lastToggleAt >= guardMs

    /** 关闭链里的一步，顺序由 [stopOrder] 决定 */
    enum class StopStep { BROADCAST, ACTIVITY, TILE, FORCE_STOP }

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
    fun allowForceStopOnClose(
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
    fun shouldHandOffToGuard(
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
    fun guardMayAct(busy: Boolean, busyForMs: Long, maxBusyMs: Long): Boolean =
        !busy || busyForMs >= maxBusyMs

    /**
     * 锁屏到点后是否断开。
     *
     * [screenOn] 在计时期间又亮屏了就不要再断；[configuredMinutes] 只用于展示与兜底校验，
     * 真正的计时由调用方的定时器负责。
     */
    fun shouldDisconnectOnScreenOff(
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

    fun stopOrder(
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
    fun broadcastWaitMs(isServiceMode: Boolean): Long = if (isServiceMode) 700L else 1_200L

    /**
     * 连续这么多次发 STOP 广播都没反应，就别再等了。
     *
     * 等待窗口是 700~1200 毫秒，专门留给「会响应广播」的客户端。FlClash 改版这类只认
     * VpnService 的客户端从来不响应，每次关闭都白等满一个窗口。跳过之后还有
     * stopService / 磁贴 / 强停兜底，最坏情况只是多走一步，不会关不掉。
     *
     * 只统计「连着没反应」：中间成功过一次就清零（客户端可能升级了新行为）。
     */
    fun shouldSkipBroadcast(failures: Int, threshold: Int = 2): Boolean = failures >= threshold

    /**
     * 是否处理“从最近任务划掉”。
     *
     * 只有目标应用、功能开启、没有暂停/关闭规则压制，并且这个包确实在存活集合里时才处理，
     * 避免把任务恢复、分屏里另一个任务等场景误判成退出。
     */
    fun shouldHandleTaskRemoval(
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
    enum class TaskRemovalVerdict {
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
    fun isTargetPackage(cfg: Config, pkg: String): Boolean =
        cfg.targets.contains(pkg) || cfg.rules.any { it.enabled && pkg in it.targets }

    /** 默认组或任意启用规则组正在使用的 VPN 客户端（适配向导可按组逐个测试） */
    fun isConfiguredClient(cfg: Config, pkg: String): Boolean =
        pkg.isNotEmpty() && (pkg == cfg.vpnPackage ||
            cfg.rules.any { it.enabled && it.vpnPackage == pkg })

    fun taskRemovalVerdict(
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
    fun taskRemovalSkipReason(verdict: TaskRemovalVerdict): String = when (verdict) {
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
    fun shouldEnsureForProcessState(anyTargetAlive: Boolean?): Boolean = anyTargetAlive != false

    /**
     * 重写常驻设置前要等多久。
     *
     * 首次（[reapplyCount] 为 0）用 [firstMs]：这时往往只是客户端还没把隧道建好，
     * 等一个完整的建隧道时间就够，没必要按「防打断」的 12 秒硬等。
     * 连续失败以后才拉长，避免反复 unbind 把正在建隧道的过程打断。
     */
    fun reapplyInterval(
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
    fun reconcileDelay(
        connected: Boolean,
        connectingTicks: Int,
        maxFastTicks: Int = 8,
        fastMs: Long = 900L,
        normalMs: Long = 5_000L,
    ): Long = if (!connected && connectingTicks < maxFastTicks) fastMs else normalMs

    fun cooldownReady(now: Long, lastAt: Long, cooldownMs: Long): Boolean =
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
    fun waitForClientInit(
        alreadyStarted: Boolean,
        sinceStartMs: Long,
        processAlive: Boolean,
        graceMs: Long,
    ): Boolean = alreadyStarted && processAlive && sinceStartMs in 0 until graceMs

    fun shouldRunDelayedStart(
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

    fun shouldRunDelayedOff(
        token: Int,
        currentToken: Int,
        hasAliveTarget: Boolean,
        wifiOnActive: Boolean,
    ): Boolean = token == currentToken && !hasAliveTarget && !wifiOnActive

    fun isCloseChainValid(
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
    enum class PrewarmGate { GO, WAIT_CHAIN, WAIT_GUARD, WAIT_TIME, SKIP_TRANSPORT, SKIP_ALIVE, SKIP_FORCE_STOP }

    /**
     * 「保留客户端进程」能不能现在就 bind。
     *
     * 顺序就是优先级：主链没跑完不动手，守卫还在盯不动手，时间没到不动手；
     * 隧道还连着、进程还活着、刚强停过，都属于这一轮不该预热。
     * 预热会把客户端从后台叫醒，对「关闭后继续抑制」是纯干扰，所以这两条链必须先收尾。
     */
    fun prewarmGate(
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
    const val CLIENT_TEST_HOLD_MS = 6_000L

    /**
     * 客户端测试看到的隧道是否已经稳住。
     *
     * 有的客户端能建隧道，两三秒后自己退出，隧道只活五秒（#21）。看到第一帧就
     * 判成功并把启动方式固定下来，之后每次自动启动都走这条死路，用户看到的是
     * 「闪一下就连上又断」。所以要连续保持一段才认。
     *
     * @param upSince 第一次看到隧道的时刻；0 表示还没看到
     */
    fun clientTestStillHolding(upSince: Long, now: Long): Boolean =
        upSince != 0L && now - upSince >= CLIENT_TEST_HOLD_MS

    /** 接管标记与隧道不一致，撑到这个时长就判为陈旧 */
    const val STALE_ACTIVE_MS = 20_000L

    /**
     * 刚发起连接时，通知继续按「已连接」显示的宽限。
     *
     * 隧道从写完设置到真的起来要一两秒，慢的客户端能到十秒。这段时间里按隧道判会在
     * 通知栏闪一下「未连接」，看着像开失败了。比最慢的成功案例再留一点余量。
     */
    const val DISPLAY_CONNECTING_MS = 15_000L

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
    fun staleActiveExpired(now: Long, staleSince: Long): Boolean =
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
    fun shouldDropAfterLeavingWifiOn(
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
    fun shouldStartAfterLeavingWifiOff(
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
    const val BACKGROUND_PRESENT_IMPORTANCE = 200

    fun processCountsAsPresent(importance: Int): Boolean =
        importance in 0..BACKGROUND_PRESENT_IMPORTANCE

    /**
     * 这一轮「退出后自动断开」是否对该组生效。
     *
     * 全局开关是总闸，关着时一律不生效；打开后只有名单里勾选的目标应用才算数，
     * 未勾选（包括从未单独设过）的应用默认不生效。有最近前台目标时以它为准：
     * 用户最后用的是那个应用，它退到后台且被勾选才算「退出」；没有记录时才看组里
     * 有没有被勾选的目标，避免规则组 / 进程表异常时功能整个失效。
     */
    fun backgroundCloseApplies(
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
    fun advanceBackgroundClose(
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
}
