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
import com.vpnautoswitch.module.VpnRule
import de.robv.android.xposed.XposedBridge

// ---------------------------------------------------------------- VPN 控制

/**
 * @param origin 触发这次开启意图的包名。只用于「关闭被取消」那条日志：
 *   以前取 lastForeground，从桌面点开应用时那里记的是桌面，日志会写成
 *   「off cancelled: com.android.launcher 回到前台」，看起来像被桌面打断了。
 * @param rule 这一轮命中的规则组。为空表示默认组（顶层配置）。只用来记
 *   [Engine.activeRuleId] 和 `userOff` 的归属，控制逻辑全部读 [cfg]。
 */
internal fun Engine.ensureVpn(
    ctx: Context,
    cfg: Config,
    origin: String? = null,
    rule: VpnRule? = null,
) {
    // 「保持关闭」期间客户端自己把隧道又拉了起来（START_STICKY 服务 / 自动连接）。
    // 这个检查以前放在 connected 分支之后，而 connected 会把 userOff 当成
    // 「用户手动重新连上」清掉，于是 3 秒后 VPN 又连上并一直挂着
    // （日志 09:21:02 stay off → 09:21:05 takeover，持续 83 分钟）。
    // 前台正是客户端说明是用户自己点开的，按重新连接接受；否则再关一次。
    if (userOff) {
        val blocked = userOffRule
        if (blocked == null || blocked == rule?.id.orEmpty()) {
            if (hasVpnTransport(ctx)) {
                if (lastForeground == cfg.vpnPackage) {
                    userOff = false
                    userOffRule = null
                } else if (closeChainRunning && lastOffReason == "stay off") {
                    // 上一轮「保持关闭」的关闭链还在跑，别再起一条把它顶掉
                    return
                } else {
                    log(ctx, LogCat.STOP, "stay-off: client restored the tunnel -> turn off again")
                    turnOff("stay off", forceStopDespiteUserOff = true)
                    // turnOff 是显式关闭路径，会把 userOff 清掉；这一轮仍是「保持关闭」，补回去
                    userOff = true
                    userOffRule = blocked
                    return
                }
            } else {
                return
            }
        }
    }
    // 记下这一轮在拉谁。关闭和切换都以它为准：切换中途配置里「命中的组」和
    // 「正在跑的客户端」正好相反，靠配置反推会关错人
    activePkg = cfg.vpnPackage
    activeRuleId = rule?.id.orEmpty()
    // 有开启意图就说明现在要用了：先撤掉强停后那段「不许客户端自启」的窗口，
    // 否则下面重新启动 VpnService 会被自己的闸门挡掉
    ClientStartGuard.release()
    if (automationPaused) return
    // 锁屏断开期间不自动重连，等用户解锁后由 onScreenUnlocked 恢复
    if (screenOffActive) return
    // 低电量压制期间不自动连 VPN：电量回升或插上充电器后解除，看门狗下一拍自然恢复
    if (batteryLow) return
    // 任何新的授权开启意图都让此前排队的关闭验证链失效
    offGeneration++
    // 关闭链还在跑的时候来了开启意图：多半是「划掉目标应用 A，切到目标应用 B」。
    // 这一轮整体作废——排队的复查、守卫、预热，还有「已关闭」的提示都要撤掉：
    // 隧道可能从头到尾没断过，先说「已关闭」再什么都不说，比不提示更让人糊涂。
    val cancelledOff = closeChainRunning
    if (cancelledOff) {
        offToastPending = false
        pendingPrewarm = null
        // 切组的第二段也走这里，但那是「计划内的关」，不是用户回到前台打断的
        if (!switchInProgress) {
            log(
                ctx,
                "off cancelled: ${origin ?: lastForegroundTarget ?: lastForeground ?: "目标应用"} 回到前台，" +
                    "本轮不做关闭",
            )
        }
    }
    // 关闭意图已经被开启取代：主链排队的复查都失效了，busy 标志和守卫请求也要作废，
    // 否则守卫会在兜底时长后跳出来，把用户刚连上的 VPN 又关掉一次
    closeChainRunning = false
    closeChainStartedAt = 0L
    pendingGuard = null
    offGuardToken++
    guardUntil = 0L
    // 新的开启意图说明这条隧道归模块管了，之后的关闭可以按正常力度来
    chainForceStopAllowed = true
    val settingPointsToUs = VpnSwitcher.currentAlwaysOn(ctx) == cfg.vpnPackage
    val active = VpnSwitcher.isActive(ctx.contentResolver)
    val connected = hasVpnTransport(ctx)

    if (connected) {
        // 隧道通了，但不是模块这一轮写的设置（客户端自恢复、用户手动连上）。
        // 不补接管标记的话，看门狗会一直判「没接管」，关闭时还会跳过 disable，
        // 把 always_on_vpn_app 留在原地，下次停完 service 又被系统拉回来。
        val adopted = VpnSwitcher.adopt(ctx)
        // 已经连上了，说明用户「保持关闭」的意图已经结束（例如他自己又手动连上了）
        userOff = false
        userOffRule = null
        // 记一笔「这个客户端确实能在这台机器上连上」。之后如果一直拉不起来，
        // 有这条记录就不该再劝用户「先手动连一次」——他已经连上过了
        ExternalControl.markConnected(ctx, cfg.vpnPackage)
        val nowUp = SystemClock.elapsedRealtime()
        // 这一次是不是「从断开变为连通」，用来决定要不要留一条记录
        val firstUp = connectedAt == 0L
        if (firstUp) connectedAt = nowUp
        // 连稳了才清掉抖动重试的计数：否则「连上—掉—连上—掉」会一直重连下去。
        // 「稳」的门槛要比抖动窗口长，否则窗口内的掉落永远算不完次数。
        if (nowUp - connectedAt >= EnginePolicy.STABLE_CONNECTION_MS) {
            flapRetries = 0
            // 掉线补偿计数同理：只有「稳稳连了一段」才认为客户端是正常的，
            // 否则「连上—掉—连上—掉」会被反复救，变成耗电循环
            clientDropRetries = 0
        }
        // 从「开始动手」到「看到隧道」，就是用户感知的「打开应用多久有网」。
        // 刚连上就掉的抖动这里也会记一次，随后的重连会覆盖成真实值。
        if (connectStartedAt != 0L) {
            val cost = nowUp - connectStartedAt
            connectStartedAt = 0L
            RuntimeDiagnostics.publishTiming(ctx, "on", cost)
        }
        // 设置仍指向我们，说明这轮是模块接管的，看门狗可以负责关掉它
        if (active || settingPointsToUs || adopted) autoSession = true
        // 以前只在「重试过」时才记这一行，第一次就成功的话日志里没有任何「已连接」的证据，
        // 只剩一句 external mode works，排障时容易误判成「只启动了服务、没连上」。
        when {
            failureStreak > 0 -> log(ctx, LogCat.START, "vpn connected (after $failureStreak failed attempts)")
            firstUp -> log(ctx, LogCat.START, "vpn connected")
        }
        // 只有「确实靠外部手段连上」才记录，always-on 能连上的客户端不该被误判。
        // 还要是**刚发生**的那一次：排队之后被取消的服务启动（日志里
        // 「delayed service start cancelled」）也会写下 "service"，如果不管时刻，
        // 半小时后用户自己点「测试外部控制」连上了，就会被记成 service。
        val pendingMode = pendingExternalMode
        val pendingAge = if (pendingMode == null) 0L else nowUp - pendingExternalModeAt
        val pendingFresh = pendingMode != null && pendingAge <= PENDING_MODE_TTL_MS
        // 只有「本轮从无到有建的隧道」才算这种方式成功。adopt 只说明模块没写过 active
        // 标记，不能当「隧道是旧的」——走 service 的客户端必然 adopt，1.11.1 因此把所有
        // service 方式都判死了。改用 firstUp 区分：新建的隧道即使 adopt 也归因；只有
        // 「既有隧道 + adopt」才否决（那才是客户端自恢复、本轮命令没起作用）。
        val attributable = EnginePolicy.canAttributeExternalMode(pendingMode, firstUp, adopted)
        if (pendingMode != null && !pendingFresh) {
            log(
                ctx,
                "external mode '$pendingMode' is ${pendingAge / 1000}s old -> " +
                    "this connection is not attributed to it",
            )
        } else if (pendingMode != null && !attributable) {
            log(
                ctx,
                LogCat.START,
                "external mode '$pendingMode' not attributed: tunnel already existed " +
                    "before this round (adopted)",
            )
        }
        if (pendingMode != null && pendingFresh && attributable) {
            val written = ExternalControl.remember(ctx, cfg.vpnPackage, pendingMode)
            // 这一轮通了，说明当前这条路是好的：把「连续几轮没拉起来」的计数清掉，
            // 否则下次偶尔失败会很快攒到换路阈值，把一条本来能用的路换掉
            ExternalControl.clearPinFailures(ctx, cfg.vpnPackage)
            // 靠界面才连上，说明这一轮的静默启动白试了。连续两轮都这样就不再浪费那几秒
            // 初始化宽限，下一轮直接开界面；改用静默又连上了的，把计数清掉。
            if (pendingMode == "activity") {
                ExternalControl.noteSilentFail(ctx, cfg.vpnPackage)
            } else {
                ExternalControl.clearSilentFails(ctx, cfg.vpnPackage)
            }
            log(
                ctx,
                LogCat.START,
                if (written) {
                    "external mode '$pendingMode' works for ${cfg.vpnPackage}, remembered"
                } else {
                    "external mode '$pendingMode' works for ${cfg.vpnPackage}, " +
                        "but a pin is in place so nothing was written"
                },
            )
        }
        markPendingExternalMode(null)
        // 连上了就说明这条路能走：上一轮的连续失败计数作废
        switchTrouble = SwitchTrouble()
        if (!connectedNotified) {
            connectedNotified = true
            val switched = takeSwitchToast()
            when {
                // 切组收尾：用户刚看到「正在切换到 X」，这里得给个明确的结尾
                switched != null -> toast(ctx, switched, cfg.toastEnabled)
                // 这一轮关闭刚被「目标应用回到前台」取消，VPN 从头到尾没断过：
                // 状态没变，不提示「已开启」也不算漏话
                cancelledOff ->
                    log(ctx, LogCat.START, "off cancelled but vpn stayed up -> skip the 'enabled' toast")
                // 刚断开的一两秒内又连上：多半是客户端自动重连，或系统按常驻设置把它拉了回来。
                // 用户刚点的是「关闭」，这时提示「已开启」与他的操作正好相反，宁可不说。
                !EnginePolicy.isFreshOff(SystemClock.elapsedRealtime() - lastOffAt) ->
                    toast(ctx, "VPN 已开启", cfg.toastEnabled)
                else ->
                    log(ctx, LogCat.START, "vpn came back right after off -> skip the 'enabled' toast")
            }
        }
        failureStreak = 0
        failureLogged = false
        tileAttempts = 0
        reapplyCount = 0
        externalAttempts = 0
        initWaitLogged = false
        serviceModeHintLogged = false
        lastStartAt = 0L
        wasConnected = true
        return
    }

    // 从「已连接」掉下来：可能是用户手动关了（磁贴 / 客户端里断开），也可能是系统掐断。
    // 按你的要求，这时不自动重连——保持断开，等他重新打开目标应用时再连。
    if (wasConnected) {
        val now = SystemClock.elapsedRealtime()
        val connectedFor = if (connectedAt == 0L) Long.MAX_VALUE else now - connectedAt
        wasConnected = false
        connectedAt = 0L
        // 用户是不是从通知栏/控制中心点了客户端自己的 VPN 磁贴断开。
        // 这种断开前台 Activity 不变（目标应用仍在前台），光看 targetForeground 会误判成
        // 客户端断流并重连。客户端主动断开必然 stop 掉自己的 VpnService，用这个信号识别。
        // 这里就消费掉，避免抖动重试 / 掉落重连两个分支重复用它、也避免陈旧信号残留。
        val clientJustStopped = ClientStopDetector.consumeRecent(cfg.vpnPackage, now)
        // 抖动重试靠看门狗下一拍发起。但看门狗在「连不上」时会累计 connectingTicks，
        // 满 8 拍就把节奏从 900ms 退到 5 秒——掉线时这个计数还留着，
        // 于是补偿重发被拖到 5 秒后（日志 15:14:47 掉、15:14:52 才重发）。
        // 掉线就等于重新开始一轮，计数清零，重发能在一拍内发出。
        connectingTicks = 0

        // 刚连上就掉：先怀疑「这次没连成」，不要当成用户手动断开。
        // 否则 userOff 一挂上，用户得退出应用再打开才会重连（日志里干等几十秒就是这个）。
        // 目标应用还停在前台时窗口放到 6 秒：用户明明开着应用，掉落几乎不会是手动断开，
        // 而 2 秒窗口常被采样误差顶到边界（15:02:57 连上、15:02:59 掉就属于这种）。
        if (autoSession && !clientJustStopped && EnginePolicy.isStartupFlap(
                connectedForMs = connectedFor,
                retries = flapRetries,
                maxRetries = MAX_FLAP_RETRIES,
                windowMs = if (aliveTargets.isNotEmpty()) {
                    EnginePolicy.TARGET_FLAP_MS
                } else {
                    EnginePolicy.STARTUP_FLAP_MS
                },
            )
        ) {
            flapRetries++
            externalAttempts = 0
            // 补偿重试不走 6 秒的外部控制冷却：把上次动手时刻往前挪，几百毫秒后就能再试
            lastApplyAt = EnginePolicy.rewindForRetry(
                now = now,
                lastApplyAt = lastApplyAt,
                cooldownMs = EXTERNAL_ONLY_GUARD_MS,
                retryMs = FLAP_RETRY_MS,
            )
            log(
                ctx,
                "vpn dropped after ${connectedFor}ms -> retry " +
                    "($flapRetries/$MAX_FLAP_RETRIES)",
            )
            // 看门狗继续跑，下一拍就会重新发起连接
            return
        }

        // 用了一会儿才掉，而且目标应用正开着：这更像客户端自己断流、或远端把进程清掉了，
        // 不是用户要关。以前还要求「客户端进程活着」才算，可 MIUI 清后台时进程和隧道一起没，
        // 于是这种最该救的情况反而被当成手动断开（日志 15:34、20:10、22:38 全是）。
        // 唯一例外：用户刚从磁贴主动停了服务（clientJustStopped），那不是断流，别重连。
        val clientAlive = isProcessAlive(ctx, cfg.vpnPackage)
        if (
            EnginePolicy.shouldRecoverAfterDrop(
                // 用户在客户端里点断开的那一刻，前台是客户端而不是目标应用，
                // 所以这条判据不会把他刚关掉的又拉回来
                targetForeground = lastForeground in aliveTargets,
                connectedForMs = connectedFor,
                retries = clientDropRetries,
                maxRetries = MAX_CLIENT_DROP_RETRIES,
                clientJustStopped = clientJustStopped,
            )
        ) {
            clientDropRetries++
            externalAttempts = 0
            // 和抖动重试一样绕开 6 秒冷却，几百毫秒后就能重新发起
            lastApplyAt = EnginePolicy.rewindForRetry(
                now = now,
                lastApplyAt = lastApplyAt,
                cooldownMs = EXTERNAL_ONLY_GUARD_MS,
                retryMs = FLAP_RETRY_MS,
            )
            log(
                ctx,
                if (clientAlive) {
                    "vpn dropped after ${connectedFor}ms but ${cfg.vpnPackage} is still alive " +
                        "and the target is in front -> reconnect " +
                        "($clientDropRetries/$MAX_CLIENT_DROP_RETRIES)"
                } else {
                    // 进程都没了：看门狗下一拍会走外部控制重新拉起它，
                    // 启动前那段 unstop 就是为这种情况准备的
                    "vpn dropped after ${connectedFor}ms and ${cfg.vpnPackage} is gone " +
                        "while the target is in front -> restart the client " +
                        "($clientDropRetries/$MAX_CLIENT_DROP_RETRIES)"
                },
            )
            return
        }

        externalAttempts = 0
        reapplyCount = 0
        connectedNotified = false
        autoSession = false
        userOff = true
        // 只压住掉下来的这一组：用户关掉 Clash 之后打开内网穿透的应用，那一组该照常连
        userOffRule = activeRuleId
        startToken++
        stopWatchdog()
        lastOffAt = now
        connectStartedAt = 0L
        // 常驻设置还指着客户端时，系统/客户端往往几秒内就把它重新拉起来，
        // 用户手动点断开，看到的却是「断一下又连上」。这里按关闭时的同一套还原逻辑收尾。
        if (active || settingPointsToUs) {
            val cleared = if (active) {
                VpnSwitcher.disable(ctx, cfg.restoreOriginal, cfg.vpnPackage)
            } else {
                VpnSwitcher.clearIfPointsTo(ctx, cfg.vpnPackage)
            }
            log(ctx, LogCat.START, "vpn dropped, always-on cleared=$cleared so it stays off")
        }
        // 判定为「用户保持关闭」但客户端进程还活着时，压住它的服务自启一小段时间。
        // 这条 drop 路径不像强停那样经过 finishVerifyOff（那里已经 suppress 过），
        // 不补的话 v2rayNG 这类 START_STICKY 服务几秒后就把自己 bind 回来，
        // 用户点完关闭磁贴看到的就是「服务又开了」。用户重新打开目标应用时
        // ensureVpn 会 release，不影响正常恢复。
        if (EnginePolicy.shouldSuppressClientAfterStayOff(clientAlive, cfg.vpnPackage)) {
            ClientStartGuard.suppress(cfg.vpnPackage, now, CLIENT_START_GUARD_MS)
            log(
                ctx,
                LogCat.STOP,
                "stay-off: suppress ${cfg.vpnPackage} service auto-start for " +
                    "${CLIENT_START_GUARD_MS / 1000}s (client still alive)",
            )
        }
        // 把「活了多久」写出来：下次再判成手动断开时，能直接看出是 2.1 秒还是 30 分钟，
        // 不用再靠时间戳反推。现场三项也要带上——判据到底是「前台不是目标」
        // 还是「重试次数用完了」，只看结论这两个原因长得一模一样。
        val lifeText =
            if (connectedFor == Long.MAX_VALUE) "" else " after ${connectedFor}ms"
        log(
            ctx,
            "vpn dropped$lifeText -> stay off until a target app is reopened " +
                "(clientAlive=$clientAlive, foreground=${lastForeground ?: "-"}, " +
                "targets=${aliveTargets.size}, " +
                "retries=$clientDropRetries/$MAX_CLIENT_DROP_RETRIES)",
        )
        return
    }

    // 已经被用户手动关掉，等下次打开目标应用。
    // 只有「压住的是这一组」才停手：手动关掉 Clash 不该顺带压死内网穿透
    if (userOff) {
        val blocked = userOffRule
        if (blocked == null || blocked == rule?.id.orEmpty()) return
    }

    // 从这里往下模块真的要动手了，记下这轮是模块拉起的
    autoSession = true

    val now = SystemClock.elapsedRealtime()
    // 计时的起点放在「模块决定动手」这一刻：前面被冷却挡住的那些调用不算，
    // 否则「打开应用多久有网」会把这半秒的等待也算进去
    if (connectStartedAt == 0L) {
        connectStartedAt = now
        // 新的一轮连接：启动宽限和「已提示过等待」的节流都从这一刻重新算
        initWaitLogged = false
        serviceModeHintLogged = false
        lastStartAt = 0L
    }

    val externalMode = ExternalControl.modeOf(ctx, cfg.vpnPackage)

    // 已经确认这个客户端不响应 always-on：不再写常驻 VPN 设置（避免 unbind 干扰）
    if (externalMode != null) {
        // 上一次关闭只要走过强停，这个包就处在 stopped 状态，系统会拒绝为它启动
        // 任何组件——startForegroundService 直接返回 null（日志 start VPN service
        // rejected）。以前只在开了「直接强制停止」时才清标记，于是普通用户这边
        // 要等十几秒的延迟预热才恢复：日志 00:48:25 强停，00:48:38 才有隧道。
        // 清标记本身是幂等的（Packages 内部有集合缓存），每次连接都做一次没有代价。
        val unstopped = Packages.unstop(cfg.vpnPackage)
        if (unstopped && lastForceStopPkg == cfg.vpnPackage) {
            lastForceStopPkg = null
            log(ctx, LogCat.START, "cleared stopped state for ${cfg.vpnPackage} (after force stop)")
        }

        if (!EnginePolicy.cooldownReady(now, lastApplyAt, EXTERNAL_ONLY_GUARD_MS)) return
        if (externalAttempts >= MAX_EXTERNAL_ATTEMPTS &&
            !EnginePolicy.cooldownReady(now, lastApplyAt, REAPPLY_SLOW_MS)
        ) return

        // 进程还活着，说明上一次启动请求已经被系统接受，隧道正在建。
        // 这时候再发一次启动，客户端会当成新连接把正在建的推倒重来——
        // 日志里「启动两次 → 7~11 秒才通、通了又掉」就是这么来的。
        if (EnginePolicy.waitForClientInit(
                alreadyStarted = externalAttempts > 0,
                sinceStartMs = now - lastStartAt,
                processAlive = isProcessAlive(ctx, cfg.vpnPackage),
                graceMs = EXTERNAL_INIT_GRACE_MS,
            )
        ) {
            if (!initWaitLogged) {
                initWaitLogged = true
                log(
                    ctx,
                    "external-only: 客户端还在初始化，最多再等 " +
                        "${EXTERNAL_INIT_GRACE_MS / 1000} 秒再重发启动",
                )
            }
            return
        }

        lastApplyAt = now
        lastStartAt = now
        externalAttempts++

        // 顺序很关键：先静默启动两次，静默确实起不来才考虑把界面拉到前台。
        //
        // 以前 externalMode == "activity" 排在最前面，于是被记成「要开界面」的客户端
        // 每一次恢复自动化（包括点快捷磁贴恢复）都会立刻弹一次界面。FlClash 就是
        // 这么中招的：它的 startVpnService 一启动就能连（03:28:40 → 03:28:44），
        // 界面根本不需要——用户看到的却是「点了下磁贴，FlClash 自己跳出来了」，
        // 界面还会停在前台，把正在用的应用挤到后台。
        // 这个客户端连着两轮都只能靠界面连上：静默那两次注定白等（每次 4 秒初始化宽限），
        // 直接开界面。关掉「允许短暂打开客户端界面」时仍归静默，这里不能替用户做决定。
        val skipSilent =
            cfg.allowVpnUi &&
                ExternalControl.silentFails(ctx, cfg.vpnPackage) >= ExternalControl.SILENT_FAIL_LIMIT
        if (externalMode == "service" || (!skipSilent && externalAttempts <= SILENT_START_ATTEMPTS)) {
            markPendingExternalMode("service")
            log(ctx, LogCat.START, "external-only: restart VPN service without UI (attempt $externalAttempts)")
            // 固定成 VpnService 方式时没有外部控制兜底，重试到第三次还在原地打转。
            // 这时该说的是「换个方式」，不是「再试一次」——issue #18 的 Clash Meta
            // 就是这么连试三轮、每轮都失败的
            if (externalMode == "service" &&
                externalAttempts > SILENT_START_ATTEMPTS &&
                !serviceModeHintLogged
            ) {
                serviceModeHintLogged = true
                val rounds = ExternalControl.notePinFailure(ctx, cfg.vpnPackage)
                if (rounds >= PIN_DEMOTE_ROUNDS) {
                    // 连着几轮都停在同一条路上，说明这个「固定方式」本身可能就是错的
                    // （客户端升级后换了入口、或者某些节点下只有界面能连）。先把它丢掉，
                    // 这一轮直接走完整兜底链，试出一条真能通的路，连上后会自动记住。
                    ExternalControl.unpin(ctx, cfg.vpnPackage)
                    ExternalControl.clearSilentFails(ctx, cfg.vpnPackage)
                    log(
                        ctx,
                        "pinned service failed $rounds rounds -> dropping the pin, " +
                            "trying the full fallback chain",
                    )
                    val scheme = if (cfg.allowVpnUi) {
                        ExternalControl.startModeWithUi(ctx, cfg.vpnPackage)
                    } else {
                        // 用户没允许弹界面，就只试外部控制入口和服务——START_CLASH
                        // 是客户端给自动化用的入口，不算「把界面拉到前台」
                        ExternalControl.startMode(ctx, cfg.vpnPackage)
                    }
                    if (scheme == null) {
                        log(ctx, LogCat.START, "fallback chain: no way into ${cfg.vpnPackage} without the user")
                        noteFailure(
                            ctx,
                            cfg,
                            hint = "连续 $rounds 轮没能建立 VPN：${cfg.vpnPackage} 的服务和外部控制入口" +
                                "都没把隧道拉起来。在客户端里手动连一次，确认它自己能连上",
                        )
                    } else {
                        markPendingExternalMode(if (scheme == "ui") "activity" else scheme)
                        if (scheme == "ui") uiShownAt = SystemClock.elapsedRealtime()
                        log(ctx, LogCat.START, "fallback chain: start via $scheme, will remember it once connected")
                    }
                } else {
                    log(
                        ctx,
                        // 这条记在第 3 次尝试之前，已经失败的是前两次
                        "external-only: VpnService 方式试了 ${externalAttempts - 1} 次都没连上。" +
                            "这个客户端可能只认外部控制，去首页「客户端适配」点一次「测试外部控制」",
                    )
                    // 走到这里就是「确实拉不起来」，得让状态报告知道。
                    // 以前这条路一次都不写 failure：报告只能捡到上一次关闭失败的记录，
                    // 于是 issue #18 那份写着「关闭 VPN 未成功 · 连续 3 次」，
                    // 而眼前真正失败的是拉起。每轮只记一次（同一个 flag 兜住），
                    // 所以 streak 的含义仍然是「连续几轮没拉起来」。
                    noteFailure(
                        ctx,
                        cfg,
                        hint = "已连续多次没能建立 VPN：${cfg.vpnPackage} 被固定成 VpnService 方式，" +
                            "模块只会直接启动它的服务。这个客户端可能只认外部控制，" +
                            "去首页「客户端适配」测一次，成功后会改用外部控制",
                    )
                }
            }
            // 换路成功时 pendingExternalMode 已经不是 service，别再排一次服务启动
            if (pendingExternalMode == "service") scheduleDelayedServiceStart(ctx, cfg)
        } else if (cfg.allowVpnUi) {
            // 两次静默都没连上，才按「外部控制入口 → 服务 → 界面」的顺序兜底。
            // 回来的值决定记什么：只有真的开了界面才记 activity，否则下一轮
            // 又会因为这条错误记录去弹界面。
            if (skipSilent) {
                log(
                    ctx,
                    "external-only: 连续 ${ExternalControl.SILENT_FAIL_LIMIT} 轮只能靠界面，" +
                        "跳过静默直接开界面",
                )
            }
            val scheme = ExternalControl.startModeWithUi(ctx, cfg.vpnPackage)
            if (scheme == null) {
                log(ctx, LogCat.START, "external-only: 无法在后台拉起 ${cfg.vpnPackage}，请在客户端里手动连接一次")
            } else {
                if (scheme == "ui") uiShownAt = SystemClock.elapsedRealtime()
                lastStartAt = now
                markPendingExternalMode(if (scheme == "ui") "activity" else scheme)
                log(ctx, LogCat.START, "external-only: start via $scheme (silent attempts used up)")
            }
        } else {
            log(
                ctx,
                "external-only: 无法在后台拉起 ${cfg.vpnPackage}，" +
                    "请在客户端里打开「自动连接」，或在「高级」里允许短暂打开客户端界面"
            )
        }
        return
    }

    val interval = EnginePolicy.reapplyInterval(
        reapplyCount = reapplyCount,
        maxFastReapply = MAX_FAST_REAPPLY,
        fastMs = REAPPLY_GUARD_MS,
        slowMs = REAPPLY_SLOW_MS,
        firstMs = REAPPLY_FIRST_MS,
    )
    if (!EnginePolicy.cooldownReady(now, lastApplyAt, interval)) return

    if (active && settingPointsToUs) {
        // 上一次关闭时如果强制停止过客户端，它会被系统标记成 stopped，
        // 之后 always-on 再怎么设置也不会 bind，先把这个标记清掉。
        // 不看「直接强制停止」那个开关：verify 链走到最后一步一样会强停。
        if (reapplyCount == 0) {
            if (Packages.unstop(cfg.vpnPackage)) {
                log(ctx, LogCat.START, "cleared force-stop state for ${cfg.vpnPackage}")
            }
        }
        // 设置生效但隧道起不来：先请客户端自己启动（Clash 系只有这条能通）
        if (tryExternalStart(ctx, cfg, now)) {
            lastApplyAt = now
            return
        }
        if (reapplyCount >= TILE_AFTER_REAPPLY && tryQuickTile(ctx, cfg, now)) {
            lastApplyAt = now
            return
        }
        log(ctx, LogCat.START, "vpn is down while setting points to us -> reapply")
        VpnSwitcher.reapply(ctx, cfg.vpnPackage, cfg.lockdown)
        lastApplyAt = now
        reapplyCount++
        noteFailure(ctx, cfg)
        return
    }

    // 全新接管前同样清一次 stopped 标记，否则可能写了设置也拉不起来
    Packages.unstop(cfg.vpnPackage)

    val ok = VpnSwitcher.enable(ctx, cfg.vpnPackage, cfg.lockdown)
    lastApplyAt = now
    reapplyCount = 0
    tileAttempts = 0
    externalAttempts = 0
    connectedNotified = false
    // 括号里那三个值是**写之前**采样到的，ok=true 只说明这次写入没抛异常。
    // 以前只打这一组，看到「ok=true, pointsToUs=false」会以为设置没生效；
    // 现在补一个 after：写完立刻再读一遍，才能真正判断有没有落盘。
    val after = VpnSwitcher.currentAlwaysOn(ctx) == cfg.vpnPackage
    log(
        ctx,
        "apply vpn ok=$ok (active=$active, pointsToUs=$settingPointsToUs, connected=$connected, " +
            "pointsToUsAfter=$after)",
    )
    // 之前确认过这个客户端不响应 always-on → 直接按记住的方式启动
    if (ok) {
        when (ExternalControl.modeOf(ctx, cfg.vpnPackage)) {
            // 记住的方式（START_CLASH 或直接启动服务）先试一遍，都不成才拉界面。
            // 这里以前直接 startWithUi：日志 03:12:23 明明只是服务启动成功的，
            // 却被记成 activity，于是每轮重连都去弹一次客户端界面。
            "activity" -> {
                val mode = ExternalControl.startMode(ctx, cfg.vpnPackage)
                if (mode != null) {
                    markPendingExternalMode(mode)
                    externalAttempts++
                    lastExternalAt = now
                    lastStartAt = now
                    log(ctx, LogCat.START, "known client: start via $mode")
                } else if (cfg.allowVpnUi && ExternalControl.openUi(ctx, cfg.vpnPackage)) {
                    uiShownAt = SystemClock.elapsedRealtime()
                    lastStartAt = now
                    markPendingExternalMode("activity")
                    externalAttempts++
                    lastExternalAt = now
                    log(ctx, LogCat.START, "known client: bring client UI forward")
                }
            }
            "service" -> {
                markPendingExternalMode("service")
                externalAttempts++
                lastExternalAt = now
                // 宽限期按「这次启动」算：不盖这个戳，下一拍进外部控制分支时
                // sinceStart 会拿 0 去减，宽限直接失效，900ms 后就再发一次启动，
                // 把刚开始建的隧道推倒（和 02:00:37→02:00:43 那轮是同一个病）
                lastStartAt = now
                log(ctx, LogCat.START, "known client: start VPN service (no ui)")
                scheduleDelayedServiceStart(ctx, cfg)
            }
        }
    }
    if (!ok) noteFailure(ctx, cfg)
}

/**
 * 让客户端自己启动 VPN（Clash 系导出的 `ACTION_START_CLASH` 入口）。
 * @return 是否已经发起（发起了就不再重复写 always-on 设置）
 */
internal fun Engine.tryExternalStart(ctx: Context, cfg: Config, now: Long): Boolean {
    if (cfg.vpnPackage.isEmpty()) return false
    if (externalAttempts >= MAX_EXTERNAL_ATTEMPTS) return false
    if (!EnginePolicy.cooldownReady(now, lastExternalAt, EXTERNAL_COOLDOWN_MS)) return false
    // 先给 always-on 一次机会，别一上来就拉 Activity
    if (reapplyCount < 1) return false

    // 记「实际走通的方式」而不是一律 activity：FlClash 没有 START_CLASH，
    // 这条路径实际只是启动了 VpnService（日志 03:12:23 → 03:12:28 就是这么连上的），
    // 记错之后下一轮会去弹它的界面。
    val mode = ExternalControl.startMode(ctx, cfg.vpnPackage)
    if (mode == null) {
        externalAttempts = MAX_EXTERNAL_ATTEMPTS
        return false
    }
    externalAttempts++
    lastExternalAt = now
    markPendingExternalMode(mode)
    log(ctx, LogCat.START, "always-on did not connect -> external control START (via $mode)")
    return true
}

/**
 * always-on 设置生效了但隧道起不来时，改为点 VPN 客户端自己的快捷磁贴。
 * @return 是否已经点了磁贴（点了就不再重复写设置）
 */
internal fun Engine.tryQuickTile(ctx: Context, cfg: Config, now: Long): Boolean {
    if (tileAttempts >= MAX_TILE_ATTEMPTS) return false
    if (!EnginePolicy.cooldownReady(now, lastTileClickAt, TILE_COOLDOWN_MS)) return false

    val tile = QuickTiles.find(ctx, cfg.vpnPackage)
    if (tile == null) {
        if (tileAttempts == 0) {
            log(ctx, LogCat.START, "${cfg.vpnPackage} has no QS tile, cannot auto start it")
        }
        tileAttempts = MAX_TILE_ATTEMPTS
        return false
    }

    lastTileClickAt = now
    tileAttempts++
    log(ctx, LogCat.START, "always-on did not connect, click QS tile (attempt $tileAttempts)")
    return QuickTiles.click(ctx, tile)
}

/**
 * 记一次「这一轮没能把 VPN 弄起来」。
 *
 * 除了计数，还要在第一次攒够次数时给出**归因**：系统拒绝、进程没留住、
 * 进程在但没隧道、还是这个客户端从没成功连过。以前只有一句「不响应系统常驻 VPN，
 * 也点不了快捷磁贴」，用户照那句去放开自启和电池优化，实际原因却可能是
 * 「从来没授权过」——方向完全错了。
 *
 * 归因查询（PackageManager + Settings）只在提示那一刻做一次，不进重试循环。
 */
internal fun Engine.noteFailure(ctx: Context, cfg: Config, hint: String? = null) {
    failureStreak++
    if (!failureLogged && failureStreak >= FAILURE_HINT_AT) {
        failureLogged = true
        val now = SystemClock.elapsedRealtime()
        val facts = Packages.factsOf(ctx, cfg.vpnPackage)
        val readiness = ReadinessPolicy.assess(facts)
        val outcome = freshStartOutcome(now)
        val everConnected = ExternalControl.everConnected(ctx, cfg.vpnPackage)
        val cause = FailureCausePolicy.classify(readiness, outcome, everConnected)
        val text = FailureCausePolicy.describe(
            cause,
            CauseContext(
                label = ClientRecipes.labelOf(cfg.vpnPackage),
                readiness = readiness,
                attempts = maxOf(externalAttempts, reapplyCount),
                clientMode = ExternalControl.modeOf(ctx, cfg.vpnPackage).orEmpty(),
                outcome = outcome,
                everConnected = everConnected,
            ),
        )
        RuntimeDiagnostics.publishFailure(
            ctx = ctx,
            stage = "enable",
            vpnPackage = cfg.vpnPackage,
            failureStreak = failureStreak,
            cause = cause.name,
            hint = hint ?: text,
        )
        log(ctx, LogCat.START, hint ?: "已连续 $failureStreak 次没能建立 VPN：$text")
    } else {
        // 每轮都要留一条记录：自检里「最近失败」的时间和次数靠它
        RuntimeDiagnostics.publishFailure(ctx, "enable", cfg.vpnPackage, failureStreak)
    }
}

