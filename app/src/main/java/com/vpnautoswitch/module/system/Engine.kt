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
import android.os.UserManager
import android.provider.Settings
import android.widget.Toast
import com.vpnautoswitch.module.BuildConfig
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.ModuleContract
import de.robv.android.xposed.XposedBridge

/**
 * 状态机：所有逻辑都在独立工作线程执行，绝不在 AMS 的锁里做跨进程调用。
 *
 * 核心思路：不信任任何一个「缓存状态」，而是每 5 秒对账一次——
 *   目标应用还活着 + 网络允许  → VPN 必须是开着的（用户手动关掉也会被拉回来）
 *   目标应用任务被移除 / 进程没了 → VPN 立刻关掉
 *
 * 这里只放常量、状态字段和两个常驻任务（心跳、看门狗）。具体逻辑按职责拆在同包的
 * 扩展文件里：EngineBoot（启动与心跳）、EngineDispatch（事件入口）、EngineNetwork（网络与 Wi-Fi）、
 * EngineScreen（锁屏断开）、EnginePause（暂停）、EngineClientTest（客户端测试）、
 * EngineRule（规则描述与快照）、EngineStart / EngineClose / EngineWatch / EngineEvents（控制链）。
 */
internal object Engine {
    /** App 读走完整日志之后请求清空，避免一百多 KB 常驻在设置里 */
    const val ACTION_CLEAR_LOG_FULL = "com.vpnautoswitch.module.action.CLEAR_LOG_FULL"
    /** 跟随 applicationId，和清单里的 signature 权限保持一致 */
    internal val REBOOT_PERMISSION = "${BuildConfig.APPLICATION_ID}.permission.REBOOT"

    internal var offGuardToken = 0

    /** 残留死亡日志的节流记录（包名 -> 上次打印时刻）；只在工作线程访问 */
    internal val staleDeathLogAt = HashMap<String, Long>()

    /** 是否已经因为「设备未解锁」记过一条日志，避免每 30 秒重复 */
    internal var lockedWaitLogged = false

    internal val thread = HandlerThread("VpnAutoSwitch").apply {
        priority = Thread.NORM_PRIORITY
        start()
    }
    internal val handler = Handler(thread.looper)
    internal var heartbeatStarted = false

    init {
        // 日志合并写入跟着工作线程走，不额外起线程
        ModuleLog.attach(handler)
    }

    /** 「客户端还在初始化，先不重复启动」这一轮是否已经记过日志（看门狗 900ms 一拍，别刷屏） */
    internal var initWaitLogged = false

    /**
     * 「服务方式拉不起来，去客户端适配换个方式」这一轮是否已经提示过。
     *
     * 固定成 service 时模块不会走外部控制兜底，每轮重试都失败，同一个建议
     * 每次连接都记一条就成了噪音，一轮只记一次。
     */
    internal var serviceModeHintLogged = false

    /**
     * 最近一次真正发出启动请求的时刻。
     *
     * 宽限期要按「这次启动」算，不能按整轮算：用户划掉再打开时会先失败一次，
     * 整轮早就超过宽限，用整轮时刻算会让宽限对之后的每一次重发都失效，
     * 结果变成每 900ms 重发一次、把客户端反复推倒。
     */
    internal var lastStartAt = 0L

    /**
     * 最近一次「我们自己把客户端界面拉到前台」的时刻（0 表示没做过）。
     *
     * 只给 [isUiInducedTaskRemoval] 用：界面顶掉目标应用之后那条
     * removeTask 回调不能当成用户离开，否则拉起客户端的动作本身就会关掉 VPN。
     */
    internal var uiShownAt = 0L

    /**
     * 本轮关闭是否已经试过「让客户端自己停 VpnService」。
     *
     * 强停是最后手段，代价不只是进程没了：VPN 会话还登记在 system_server 时，
     * 进程一被杀就会被重新 bind 起来（日志里「强停后 app alive=true、再停一次才断」）。
     * 先调 stopService 让客户端走自己的 onDestroy，既温和又能真正拆掉会话。
     * 只试一次，没效果就照常强停。
     */
    internal var stopServiceTried = false

    /** 关后守卫的结束时刻：窗口内不预热，否则 bind 正好把守卫要抑制的客户端拉回来 */
    internal var guardUntil = 0L

    /**
     * 主关闭链是否还在跑，以及跑的是哪一代。
     *
     * 守卫只能等这条链彻底收尾后再出手：两条链会互相把对方排队的复查作废
     * （`offGeneration` 一变，另一边的 `closeChainValid` 就全部静默返回）。
     */
    internal var closeChainRunning = false
    internal var closeChainGen = 0
    internal var closeChainStartedAt = 0L

    /** 主链结束后要接力的守卫请求；主链没跑完之前先存着，别提前开窗 */
    internal var pendingGuard: GuardRequest? = null

    /**
     * 主链和守卫都收尾后再预热客户端进程；在那之前只记着这个请求。
     *
     * 预热（bind VpnService）会把客户端进程叫醒，正好撞在守卫「别让它回来」的枪口上，
     * 所以两条链没跑完之前不能动手——以前是靠「主链 15s + 守卫 8s」估一个 23 秒，
     * 结果正常关闭也要等半分钟才变热，等于白开这个开关。
     */
    internal var pendingPrewarm: PrewarmRequest? = null

    /**
     * 预热复查的代次。新的开启 / 关闭意图都会推进它，让此前排队的
     * `verifyPrewarm` 作废：否则用户在 7 秒复查窗口里手动连上、或 Wi-Fi /
     * 时段规则把 VPN 拉起来，会被误判成「预热把客户端唤醒了」，客户端被记进
     * 预热黑名单并再关一次。
     */
    internal var prewarmToken = 0

    /** 锁屏已到点、正在保持断开：期间不自动重连，直到用户解锁 */
    internal var screenOffActive = false
    internal var screenOffToken = 0
    internal var screenOffAt = 0L

    /**
     * 实验性「退出后自动断开」的计时起点（elapsedRealtime）。
     *
     * 0 表示当前没有在计时（目标还在屏幕上，或功能没开）。目标离开界面后由看门狗记下起点，
     * 超过 [BACKGROUND_CLOSE_GRACE_MS] 仍没回到屏幕才断开；期间回到前台立刻清零。
     */
    internal var backgroundSince = 0L

    /** VPN 隧道检测的记忆值：一拍里多处问到同一个状态时不再重复遍历网络 */
    internal var transportAt = 0L
    internal var transportValue = false

    /**
     * 「接管标记还在、隧道却没了」是从什么时候开始的，0 表示当前没发现这种不一致。
     *
     * 客户端自己断开或被系统杀掉之后，标记不会自己回 0。磁贴、通知都看它，
     * 会一直说「已连接」。撑过 [STALE_ACTIVE_MS] 就清掉，
     * 让显示回到真实状态，见 [sweepStaleActive]。
     */
    internal var staleActiveSince = 0L

    /** foreground 日志去重：同一个应用 30 秒内只记一条 */
    internal var lastForegroundLogAt = 0L
    internal var lastLoggedForegroundPkg = ""

    /** 心跳计数，用来决定哪一次心跳顺手重写一次版本号 */
    internal var versionTicks = 0

    internal val heartbeat = object : Runnable {
        override fun run() {
            val ctx = context()
            if (ctx != null) {
                beat(ctx)
                // 心跳是唯一「不管有没有事件都会来」的地方：用户手动断开客户端之后
                // 可能什么回调都没有，只能靠这里把陈旧的标记收掉
                sweepStaleActive(ctx)
                publishRuntime(ctx)
            }
            handler.postDelayed(this, heartbeatDelay())
        }
    }

    @Volatile
    internal var appContext: Context? = null

    internal val aliveTargets = HashSet<String>()

    /**
     * 最近一个真正回到前台的目标应用。
     *
     * [lastForeground] 会被任何应用（含桌面）覆盖，划掉任务的回调又可能晚于桌面 resume，
     * 用它判断「用户刚收起的是不是正在用的那个」会看走眼，所以单独记一份。
     */
    internal var lastForegroundTarget: String? = null

    /**
     * 当前正在前台的「打开即关闭」应用。
     * 非空期间不再自动开启 VPN，直到它自己退出进程、或用户回到目标应用。
     */
    internal var offAppForeground: String? = null

    /**
     * 这一轮 VPN 是模块自己拉起来的（而不是用户手动连的）。
     * 关掉后清零；看门狗只在它为 true 时才敢主动断开，避免误杀用户手动连的 VPN。
     */
    internal var autoSession = false

    /**
     * 这一轮实际拉起来的是哪个客户端。
     *
     * 没有多组之前它就是 `cfg.vpnPackage`，现在配置里可能有五六组、每组一个客户端，
     * 关的时候必须关「正在跑的那个」，不能关「配置里当前命中的那个」——切换中途
     * 两者正好相反，照配置关会把还没起来的客户端关一遍，旧的那个一直留着。
     *
     * 空串表示还没开过、或刚关完。模块重启后这个值会丢，[Engine.turnOff] 里
     * 有兜底：先看 always_on 指着谁。
     */
    internal var activePkg = ""

    /** [activePkg] 属于哪个组；默认组（顶层配置）为空串 */
    internal var activeRuleId = ""

    /**
     * 上一次切换组到现在还没切完时，目标是哪一组。
     *
     * 切换不能「直接开新的」：系统只有一条隧道，直接开会顶掉旧的，旧客户端的
     * 自动重连再把它顶回来，两边互踢。所以流程是「先关、确认断开、再开」，
     * 中间这个空档用这个字段记住要开谁。空串是默认组。
     */
    internal var pendingSwitchRuleId: String? = null

    internal var pendingSwitchAt = 0L

    /** 上一次真正发起切换的时刻，用来压冷却 */
    internal var lastSwitchAt = 0L

    /**
     * 切换途中连上时要说的那句提示（「已切换到 X」），由 [Engine.resumePendingSwitch]
     * 放下、[Engine.ensureVpn] 连上时取走。隧道一直起不来就自然过期，不会留到下次误报。
     */
    internal var switchToast: String? = null
    internal var switchToastAt = 0L

    /** 同一目标连续切了几次没成，以及冷却到什么时候；见 [SwitchTrouble] */
    internal var switchTrouble = SwitchTrouble()
    internal var switchBlockLoggedAt = 0L

    /** 上一次试图切换、但认不出隧道归谁：这行日志按分钟节流 */
    internal var unknownClientLoggedAt = 0L

    /** 正在执行切换的第二段（关完拉起新的），用来把「off cancelled」那条日志换成切换的说法 */
    internal var switchInProgress = false

    /**
     * 用户手动关掉了 VPN（下拉磁贴 / 在 VPN 客户端里点断开）。
     * 置 true 后不再自动重连，直到他重新打开目标应用（不是应用内部的页面切换）。
     */
    internal var userOff = false

    /**
     * [userOff] 压住的是哪一组。
     *
     * 只有一组的时候这个字段永远是 null，行为没变。多组时它必须记清楚：
     * 用户手动关掉 Clash，然后打开内网穿透的应用，那一组应该照常连——
     * 不记的话一次手动关闭会把所有组都压死，只能退出应用再进。
     */
    internal var userOffRule: String? = null

    /** 最近出现在前台的包：用来区分「重新打开应用」和「应用内部 resume」 */
    internal var lastForeground: String? = null

    /**
     * 最近一次看到目标应用回到前台的时刻（elapsedRealtime）。
     *
     * 专门用来识别「滞后到达的进程死亡」：AMS 清理上一轮残留 ProcessRecord 时也会回调，
     * 而这个回调带着正确的包名，很容易被当成「用户刚把应用退了」。Chrome 这种多进程应用
     * 每次从被杀状态拉起都会走一遍，日志里表现为 launching 与 process died 同一秒。
     */
    internal var lastForegroundSeenAt = 0L

    /**
     * 正在冷启动、前台尚未确立的目标包，与 [launchGraceUntil] 配对（#30）。
     *
     * prewarm 时记下包名，目标 foreground 时续期；它只用于压住「启动途中」
     * 的误判，不参与配置或开关决策。
     */
    internal var launchGracePkg: String? = null
    internal var launchGraceUntil = 0L

    /** 上次刷新时段定时器与电量兜底读数的时刻（elapsedRealtime） */
    internal var lastEnvRefreshAt = 0L

    internal var watchdogRunning = false

    /** 连接窗口里已经快轮询了几拍，连上就清零 */
    internal var connectingTicks = 0

    /** 上一次提前连接的包与时间，用来给同一次启动去重 */
    internal var lastPrewarmPkg: String? = null
    internal var lastPrewarmAt = 0L
    internal var lastApplyAt = 0L
    internal var lastTileClickAt = 0L
    internal var tileAttempts = 0

    /** 关闭链里最后一次点快捷磁贴的时刻：磁贴是切换语义，短时间点两次会把 VPN 又打开 */
    internal var lastTileToggleAt = 0L

    /** 本轮关闭链是否允许强停。用户手动关过的那条隧道置 false，避免越权杀掉他连的客户端 */
    internal var chainForceStopAllowed = true

    /** 最后一次强制停止客户端的时刻：刚停完不能立刻预热，否则等于把它拉回来 */
    internal var lastForceStopAt = 0L

    /** 刚被强停、还没在下一次连接时清掉 stopped 标记的包（只用于那条日志） */
    internal var lastForceStopPkg: String? = null
    internal var reapplyCount = 0
    internal var externalAttempts = 0
    internal var clientTestToken = 0

    /**
     * 客户端测试第一次看到隧道的时刻；0 表示还没看到。
     *
     * 看到隧道不等于这条路能用（见 [EngineClientTest.pollClientTest]）：有些客户端
     * 能建隧道，两三秒后自己退出，隧道只活 5 秒。
     */
    internal var clientTestUpAt = 0L
    internal var lastExternalAt = 0L
    /** 本轮接管是否已经提示过「VPN 已开启」，避免设置写完但隧道没起来就误报 */
    internal var connectedNotified = false
    internal var wasConnected = false

    /**
     * 这一轮关闭还欠用户一条「VPN 已关闭」提示。
     *
     * 提示不能在下发关闭时就发：请求发出后目标应用可能马上又回到前台（划掉 A 切到 B），
     * 关闭链整轮作废、VPN 其实一直连着，先说「已关闭」就成了假消息。
     * 改到 [noteVpnDown] 里，等隧道真的没了再说。
     */
    internal var offToastPending = false

    /** 本轮第一次看到「已连接」的时刻，用来分辨「刚连上就掉」和「用了一会儿才掉」 */
    internal var connectedAt = 0L

    /** 本轮开始动手连接的时刻；连上后算出「打开应用多久有网」写进诊断 */
    internal var connectStartedAt = 0L

    /** 本轮开始关闭的时刻；确认隧道真的没了就算出「关闭花了多久」 */
    internal var offStartedAt = 0L

    /** 刚连上就掉的补偿重试次数；稳定连上后清零 */
    internal var flapRetries = 0

    /** 客户端自己掉线后的自动恢复次数；连上后清零，见 [MAX_CLIENT_DROP_RETRIES] */
    internal var clientDropRetries = 0

    internal var offToken = 0
    internal var startToken = 0

    /** 「任务被移除」判定成残留后排队的那次复查；换一个就作废上一个 */
    internal var taskRecheckToken = 0

    /** 每个包最近一次任务复查的 token；不同包的复查互不作废 */
    internal val taskRecheckTokens = HashMap<String, Int>()

    /**
     * 划掉任务被忽略时，每种原因上一次记日志的时刻。
     *
     * 用户反复上滑同一个应用会连着触发回调，不节流的话日志会被同一句话刷满。
     * key 是「包名/原因」，最多几十条，不需要清理。
     */
    internal val taskSkipLoggedAt = HashMap<String, Long>()

    /**
     * 上一次「断开」发生的时刻（模块主动关，或检测到用户手动断开）。
     *
     * 断开后一两秒里 VPN 常常又被客户端自己重连、或被「始终开启的 VPN」拉回来；
     * 那一下不是用户打开的，不能再提示「VPN 已开启」，否则他刚点了关闭却看到已开启。
     */
    internal var lastOffAt = 0L

    /**
     * 最近一次关闭的原因原文，形如 `com.chrome.canary task removed`。
     *
     * 只给诊断用：用户说「VPN 自己断了」时，报告里直接写清是哪条规则关的，
     * 不用再让他导日志。断开确认（[noteVpnDown]）时才连耗时一起写出去，
     * 所以这里记的是「最后一次真的关成功」的那条原因。
     */
    internal var lastOffReason = ""

    /** 心跳与运行时快照的写入节流，见 [BEAT_MIN_INTERVAL_MS] / [RUNTIME_REWRITE_MS] */
    internal var lastBeatAt = 0L
    internal var lastRuntimeAt = 0L
    internal var lastRuntimeKey: String? = null

    /** 每次关闭验证链的代次；新的开启意图或新的关闭链都会推进它 */
    internal var offGeneration = 0

    /** 快捷磁贴暂停自动联动；只影响自动化，不改用户配置 */
    internal var automationPaused = false

    /** 定时暂停的到期时刻（墙钟毫秒）；0 表示手动暂停、不会自动恢复 */
    internal var pausedUntil = 0L

    /** 定时暂停的到期定时器 token */
    internal var pauseToken = 0

    /** 初始化还没完成时按顺序缓存事件，避免先操作 VPN、随后又被 boot 清理掉 */
    internal val pendingEvents = ArrayDeque<PendingEvent>()

    /** 本轮是通过哪种外部方式发起启动的，连上后据此记住该客户端 */
    internal var pendingExternalMode: String? = null

    /**
     * [pendingExternalMode] 是在什么时刻写下的。
     *
     * 以前只有模式本身，没有时刻：一次「排队后被取消」的服务启动也会把 "service" 留在
     * 这里（21:31:58、21:32:53 两条 cancelled），半小时后用户点「测试外部控制」连上了，
     * 隧道就被记成 service——日志 21:33:35 那句 `external mode 'service' works`
     * 就是这么写出来的，而同一秒上一行刚说 `client test success: ... / activity (pinned)`。
     */
    internal var pendingExternalModeAt = 0L

    internal var failureStreak = 0
    internal var failureLogged = false

    /**
     * 最近一次启动请求的观察结果，取值见 [ExternalControl.OUTCOME_REJECTED] 等。
     *
     * 失败归因要靠它区分「系统拒绝了」「进程没留住」「进程在但没隧道」——
     * 这三种情况在日志里原本都是「restart VPN service」加一片空白。
     */
    internal var lastStartOutcome = ""
    internal var lastStartOutcomeAt = 0L

    /** 当前连着的 Wi-Fi 名称（不带引号）；非 Wi-Fi 时为 null */
    internal var currentSsid: String? = null

    /**
     * 当前连着的Wi-Fi BSSID（路由器 MAC）；非 Wi-Fi 或读不到时为 null。
     *
     * 供 `SSID|BSSID` 规则做精确匹配。BSSID 只在模块侧读得到（App 没有 Wi-Fi 权限），
     * 不写进 Settings——它属于定位敏感信息，日志里也跟着 SSID 一起脱敏。
     */
    internal var currentBssid: String? = null

    /** 上一次写进 Settings 的 SSID 状态（ok/off/masked），用来跳过重复写入 */
    internal var ssidState: String? = null

    /** 当前 Wi-Fi 命中「指定 Wi-Fi 关 VPN」规则：期间不再自动开启 */
    internal var wifiSuppressed = false

    /**
     * 上一拍是否停在「指定 Wi-Fi 开 VPN」的网络上。
     *
     * 只用来抓「刚刚离开」的那一次（[shouldDropAfterLeavingWifiOn]）。
     * 每拍都按当前值覆盖，模块重启后是 false，第一次网络切换不会被误判成「离开」。
     */
    internal var wasOnWifiRule = false

    /**
     * 上一拍是否停在「指定 Wi-Fi 关 VPN」的网络上。
     *
     * 和 [wasOnWifiRule] 对称，用来抓「刚刚离开」的那一次
     * （[shouldStartAfterLeavingWifiOff]）。同样每拍覆盖，
     * 模块重启后是 false，不会把第一次网络切换误判成「离开关闭网络」。
     */
    internal var wasOnWifiOffRule = false

    /**
     * 当前是否处在时段开启窗口内（由 [refreshSchedule] 与 [onScheduleBoundary] 重算）。
     *
     * 和 SSID 一样属于「环境触发条件」：窗口内没有目标应用也能把 VPN 拉起来。
     */
    internal var scheduleInWindow = false

    /** 当前落在时段窗口内的规则组 id 签名（逗号分隔，按列表顺序）；空串表示没有 */
    internal var groupScheduleKey = ""

    /** 下一次时段边界定时安排的墙钟时刻；用来跳过重复排程（避免每次刷新都重设 Handler / 闹钟） */
    internal var scheduleNextAt = 0L

    /**
     * 当前是否被低电量压制（环境触发条件，和 wifiSuppressed 同级）。
     *
     * 由 [refreshBattery] 每拍覆盖，带滞回（见 [BatteryPolicy]）。广播到达时也会立即重算，
     * 这样插上充电器不用等下一个看门狗拍就能恢复。
     */
    internal var batteryLow = false
    /** 最近一次读到的电量百分比；-1 表示读不到。仅诊断用 */
    internal var batteryLevel = -1
    /** 最近一次读到的充电状态。仅诊断用 */
    internal var batteryCharging = false
    /** 最近一次是否成功读到电池广播（读不到时保守不启用「仅充电时连接」） */
    internal var batteryKnown = false

    /**
     * 当前是否被「仅充电时自动连接」压制（未插电）。
     *
     * 和 [batteryLow] 同类：由 [refreshBattery] 每拍覆盖；插上充电器立即解除。
     */
    internal var chargeOnlyBlocked = false

    /**
     * 手动指定的规则组 id：null = 自动匹配；空串 = 默认组；其他 = 对应规则组。
     *
     * 由通知 / 磁贴菜单 / 外部广播的「切换规则组」设置，模块进程重启后回到自动。
     */
    internal var forcedRuleId: String? = null

    /** 正在探测启动方式的客户端包名；空表示没在探测 */
    internal var probePackage: String = ""

    /** 当前默认网络的传输类型：0 未知 / 1 Wi-Fi / 2 移动数据 / 3 其他 */
    internal var lastTransport = 0
    internal var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** 上一次主动探测网络的时间，避免切应用时连着查好几次 */
    internal var lastProbeAt = 0L
    internal var rebootReceiverRegistered = false
    /** 电量广播接收器是否已注册（独立于 reboot receiver，见 EngineBoot） */
    internal var batteryReceiverRegistered = false
    /** 系统广播（息屏 / 亮屏 / 解锁）接收器是否已注册（见 EngineBoot） */
    internal var screenReceiverRegistered = false
    /** 锁屏延时断开唤醒闹钟的接收器是否已注册（见 EngineBoot） */
    internal var screenAlarmReceiverRegistered = false
    /** 定时暂停唤醒闹钟的接收器是否已注册（见 EngineBoot） */
    internal var pauseAlarmReceiverRegistered = false
    /** 时段边界唤醒闹钟的接收器是否已注册（见 EngineBoot） */
    internal var scheduleAlarmReceiverRegistered = false
    internal var booted = false

    /** 上一次记「配置读不到」的时间，用于去重（参见 [noteConfigMissing]） */
    internal var lastConfigMissingAt = 0L

    /** 每 5 秒对账一次；具体逻辑在 EngineWatch.kt 的 [watchdogTick] 里 */
    internal val watchdog = Runnable { watchdogTick() }

    /** 定时暂停到期时自动恢复；具体逻辑在 EnginePause.kt */
    internal val pauseTick = Runnable { onPauseExpired() }

    /** 时段边界到点；具体逻辑在 EngineSchedule.kt */
    internal val scheduleTick = Runnable { onScheduleBoundary() }

}
