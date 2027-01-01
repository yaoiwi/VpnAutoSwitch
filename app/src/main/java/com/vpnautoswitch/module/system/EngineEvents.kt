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

// ---------------------------------------------------------------- 事件

internal fun Engine.handleForeground(pkg: String) {
    val ctx = context() ?: return
    beat(ctx)
    val raw = ConfigRepo.getOrNull(ctx)
    if (raw == null) {
        // 「读不到配置」和「用户没配置」是两件事。这里绝不能往下走：
        // 下面的 `vpnPackage.isEmpty()` 分支会把正在用的 VPN 当成「模块已停用」直接关掉。
        noteConfigMissing(ctx, pkg)
        return
    }
    // 这个应用属于哪个组：决定用哪份 targets 判它是不是目标应用，以及拉起哪个客户端。
    // 不属于任何组就是默认组，行为和以前一样。手动指定的规则组优先（forced 覆盖自动匹配），
    // 否则打开别的组的应用会把强制组切走，看门狗又切回来，来回互踢。
    val forced = if (forcedRuleId == null) null else forcedRuleOrNull(raw)
    val owner = forced ?: raw.ruleOwningTarget(pkg)
    val cfg = if (owner == null) raw else raw.forClient(owner.vpnPackage, owner.id)
    // 事件入口也重算一次时段窗口与边界定时：休眠期间错过的边界、或配置刚改过，
    // 不能等看门狗下一拍（甚至看门狗根本没跑）才补
    refreshSchedule(ctx, raw)
    // 上一次前台不是它 => 这次是「重新打开」，而不是应用内部换页 / 弹窗后 resume。
    // 从 VPN 客户端本身退回来也不算：用户多半是刚在里面点了断开，别立刻给他连回去。
    val freshOpen = isFreshOpen(lastForeground, pkg, cfg.vpnPackage)
    lastForeground = pkg
    // 强制组生效时，任意启用组的目标应用都算目标（要清掉 offAppForeground、加入存活），
    // 但后续拉起的客户端按强制组走
    val foregroundKind = if (forced != null) {
        when {
            pkg in raw.offTargets -> ForegroundKind.OFF_TARGET
            isTargetPackage(raw, pkg) -> ForegroundKind.TARGET
            else -> ForegroundKind.IGNORE
        }
    } else {
        foregroundKind(pkg, cfg.targets, raw.offTargets)
    }

    if (!raw.enabled || !raw.hasAnyClient()) {
        offAppForeground = null
        startToken++
        if (VpnSwitcher.isActive(ctx.contentResolver)) {
            aliveTargets.clear()
            turnOff("module disabled")
        }
        return
    }

    // 定时暂停到期了就先清掉状态（本次前台事件就是最新现场，直接按它继续处理）
    if (automationPaused && !expirePauseIfDue(ctx)) return

    // 打开「关闭 VPN」列表里的应用：VPN 只要还连着就断开，
    // 并且在它退出之前一直压制自动开启（避免看门狗 5 秒后又把 VPN 拉起来）。
    if (foregroundKind == ForegroundKind.OFF_TARGET) {
        val first = offAppForeground != pkg
        offAppForeground = pkg
        offToken++
        // 即使 VPN 当前没连上，也要让 600ms 后准备启动的服务失效
        startToken++
        if (first) log(ctx, LogCat.DIAG, "$pkg -> foreground (off trigger)")
        if (VpnSwitcher.isActive(ctx.contentResolver) || hasVpnTransport(ctx)) {
            turnOff("opened $pkg")
        } else {
            stopWatchdog()
            if (first) log(ctx, LogCat.DIAG, "vpn already off, keep off while $pkg is open")
        }
        return
    }

    if (foregroundKind != ForegroundKind.TARGET) return

    // 同 prewarm：回调没来时按当下网络重算一次，别用上一次留下的结论
    probeNetwork(ctx)
    refreshWifiSuppression(ctx, cfg)

    // 目标应用已经回到前台，「打开即关闭」的压制到此解除。这一步必须在
    // wifiSuppressed 之前做：否则在关闭 Wi-Fi 上打开目标应用时，旧标记会一直挂着，
    // 之后离开这条 Wi-Fi 看门狗仍以为有个关闭应用在前台，怎么都不肯连
    if (offAppForeground != null) {
        offAppForeground = null
        log(ctx, LogCat.DIAG, "back to $pkg, auto enable resumed")
    }

    // 目标又回到前台，取消上一次「进程结束」排队的关闭，并记入存活集合。
    // 同样要在 wifiSuppressed 之前：当前 Wi-Fi 在关闭名单里只是「先不连」，
    // 应用本身仍是活着的目标；否则离开这条 Wi-Fi 后网络回调/看门狗看到的存活集合是空的，
    // 得等用户重新打开一次应用才会连
    offToken++
    aliveTargets.add(pkg)
    // 回到屏幕就撤销实验性「退出后自动断开」的计时
    if (backgroundSince != 0L) {
        backgroundSince = 0L
        log(ctx, LogCat.DIAG, "target back on screen -> cancel background close")
    }
    // 前台确立后给同一包续一段稳定期：X 这类冷启动会在 foreground 后几秒重建任务栈，
    // 触发的 task removed 不该当成用户划掉（#30）；切到别的目标则旧宽限作废
    if (launchGracePkg == pkg) {
        launchGraceUntil = SystemClock.elapsedRealtime() + LAUNCH_STABLE_MS
    } else {
        launchGracePkg = null
    }
    lastForegroundTarget = pkg
    // 必须和 lastForegroundTarget 一起更新：切到桌面再回来时 lastForeground 会变成桌面，
    // 若用它的时间戳，会把「用了很久后真的退出」误判成刚打开
    lastForegroundSeenAt = SystemClock.elapsedRealtime()

    // 当前 Wi-Fi 在「关闭 VPN」列表里：不自动开启（存活目标已经记下了，等切出网络再连）
    if (wifiSuppressed) {
        log(ctx, LogCat.DIAG, "$pkg -> foreground, but wifi rule keeps vpn off")
        return
    }

    if (userOff) {
        val blocked = userOffRule
        // 手动关闭压的是别的组：这次打开的是另一组的目标，照常连
        val sameGroup = blocked == null || blocked == owner?.id.orEmpty()
        if (sameGroup && !shouldResumeAfterUserOff(freshOpen)) {
            // 应用内部的页面切换 / 从系统面板返回，不算「重新打开」，继续让 VPN 保持关闭
            return
        }
        userOff = false
        userOffRule = null
        // 新一轮「用户主动打开」，抖动重试次数重新开始
        flapRetries = 0
        log(ctx, LogCat.DIAG, "$pkg reopened -> auto enable resumed")
    }
    // 是「重新打开」就当作一次全新的连接请求，别被上一轮的掉线状态挡住
    if (freshOpen) wasConnected = false

    logForeground(ctx, pkg, freshOpen)

    // 打开的是另一组的应用，而隧道还挂在上一组：立刻切，不等看门狗那一拍。
    // 切换是串行的（先关、确认断开、再开），这里只要把请求发出去，
    // 后半段由 noteVpnDown 接力
    when (maybeSwitch(ctx, owner ?: raw.defaultRule(), isVpnOn(ctx), raw)) {
        SwitchDecision.STARTED -> {
            startWatchdog()
            return
        }
        SwitchDecision.DEFERRED -> {
            log(ctx, LogCat.DIAG, "switch to ${cfg.vpnPackage} postponed by cooldown")
            // 冷却里也不能就这么走了：关闭链可能已经把看门狗停了，
            // 不排下一次就没人再判，用户会卡在旧客户端上一路用下去
            startWatchdog()
            return
        }
        // 隧道开着但认不出归谁：别 adopt，否则后面会把旧客户端的隧道记成新组的
        SwitchDecision.UNKNOWN -> {
            startWatchdog()
            return
        }
        // 不切：隧道本来就该是这一组，往下照常走
        SwitchDecision.NONE -> Unit
    }

    // 后台/锁屏之后，新一轮规则窗口也可能被「只在这个时段用」压着：此时别把 VPN 拉起来
    val scheduleBlocked = scheduleBlocksAutoStart(cfg)
    if (scheduleBlocked) {
        log(ctx, LogCat.DIAG, "$pkg -> foreground, but outside schedule window keeps vpn off")
    } else if (isNetworkAllowed(cfg, pkg)) {
        ensureVpn(ctx, cfg, pkg, owner)
    } else {
        log(ctx, LogCat.DIAG, "network type disabled, skip enabling")
    }
    startWatchdog()
}

/**
 * 「xxx -> foreground」只在有信息量时记一条。
 *
 * 应用内部换页、弹窗、从通知栏返回都会各来一次 activityResumed，
 * 每来一次记一条，60 行的缓冲区很快就被刷满，真正有用的失败信息反而被挤掉。
 */
internal fun Engine.logForeground(ctx: Context, pkg: String, freshOpen: Boolean) {
    val now = SystemClock.elapsedRealtime()
    val repeated = pkg == lastLoggedForegroundPkg && now - lastForegroundLogAt < FOREGROUND_LOG_MS
    // 不是「重新打开」、VPN 也还连着：这一条没有信息量，跳过
    if (repeated || (!freshOpen && hasVpnTransport(ctx))) return
    lastLoggedForegroundPkg = pkg
    lastForegroundLogAt = now
    log(ctx, LogCat.DIAG, "$pkg -> foreground")
}

internal fun Engine.handleProcessDied(pkg: String, detail: String? = null) {
    // 暂停期间不处理事件，但「打开即关闭」的标记即使死在暂停期间也要清掉，否则恢复后
    // 它一直压在 offAppForeground 上，看门狗会以为它还在前台而永远不恢复自动连接
    if (automationPaused) {
        if (pkg == offAppForeground) {
            offAppForeground = null
            log(context(), "$pkg (off trigger) exited")
        }
        return
    }
    // 刚回到前台的进程不可能已经退出。AMS 清理上一轮残留 ProcessRecord 时也会回调
    // 这个入口，包名完全正确，只是死的是上一次的进程；Chrome 这类多进程应用每次
    // 从被杀状态拉起都会走一遍，日志里就是 launching 和 process died 挤在同一秒。
    // 以前直接把这种事件当成「用户退了」，VPN 刚连上就被关掉。
    val ctx0 = context()
    val now = SystemClock.elapsedRealtime()
    if (isStaleProcessDeath(
            pkg = pkg,
            lastForeground = lastForegroundTarget,
            lastForegroundAtMs = lastForegroundSeenAt,
            now = now,
            windowMs = DEATH_STALE_WINDOW_MS,
        )
    ) {
        val since = (now - lastForegroundSeenAt).coerceAtLeast(0)
        val extra = detail?.let { " / $it" } ?: ""
        // 同一次前台切换里，同一个包会被连着回调好几次（多进程、上一轮残留记录各来一遍），
        // 这些行只差 pid。一秒内留第一条即可，否则一次切应用刷十几行，
        // 把紧随其后的 reconcile 结论全埋掉。
        val lastLog = staleDeathLogAt[pkg] ?: 0L
        if (shouldLogStaleDeath(now, lastLog, STALE_DEATH_LOG_MS)) {
            staleDeathLogAt[pkg] = now
            log(ctx0, "$pkg -> process died ignored（${since}ms 前刚回到前台，判定为残留记录$extra）")
        }
        // 不把它当成退出：进程还在，存活集合也不能动
        return
    }
    val offExited = pkg == offAppForeground
    if (offExited) {
        offAppForeground = null
        log(ctx0, "$pkg (off trigger) exited")
    }
    val wasForeground = lastForegroundTarget == pkg
    // 别的目标还停在前台时不能收会话，否则正在用的那个会被一起断掉
    val anotherInFront = anotherTargetInForeground(lastForeground, pkg, aliveTargets)
    // 进程已经结束，前台记录不能继续指着它（哪怕它不在 aliveTargets 里）
    if (lastForeground == pkg) lastForeground = null
    if (wasForeground) lastForegroundTarget = null
    val removed = aliveTargets.remove(pkg)
    // 关闭类应用退出后重新对账：进入它时看门狗被停掉了，有 Wi-Fi / 时段这类
    // 「没有目标也该开」的触发条件时，不重新拉起看门狗就会一直停在断开状态
    if (offExited) resumeAfterOffSuppressor(ctx0)
    if (!removed) return
    val ctx = context()
    log(ctx, LogCat.DIAG, "$pkg -> process died${detail?.let { " ($it)" } ?: ""}")
    // 按用户选的口径判断要不要收会话（只断当前 / 任意一个 / 全部退出）。
    // 如果它只是被系统回收后重启，下面的 1.5 秒防抖里会重新回到前台并取消这次关闭。
    val dismissMode = ctx?.let { ConfigRepo.get(it).dismissMode } ?: Config.DISMISS_CURRENT
    if (shouldEndSessionOnLeave(
            removedWasForeground = wasForeground,
            remainingTargets = aliveTargets.size,
            dismissMode = dismissMode,
            anotherTargetInForeground = anotherInFront,
        )
    ) {
        aliveTargets.clear()
        log(
            ctx,
            if (wasForeground) "other targets only in background -> end session"
            else "a background target left -> end session",
        )
    } else if (dismissMode == Config.DISMISS_ALL && aliveTargets.isNotEmpty()) {
        // 「全部退出才断」最难理解的地方就是「为什么没断」，这一行替用户回答
        log(ctx, LogCat.DIAG, "session kept: ${aliveTargets.size} target(s) still alive（全部退出才断）")
    }
    if (!shouldScheduleOffAfterDeath(true, aliveTargets.size)) return
    // 应用有时只是进程重启（被系统回收后立刻恢复），等一下再决定要不要关，
    // 否则会出现「刚连上就被关、关了又重连」的抖动。
    scheduleOff(ctx, "$pkg died", OFF_SLOW_MS)
}

/**
 * 用户从最近任务划掉应用。和进程死亡不同，这时进程可能还活着（例如有前台服务）。
 * 只有在开关开启、目标确实在存活集合里时才接管，避免任务恢复 / 分屏误判。
 */
internal fun Engine.handleTaskRemoved(pkg: String) {
    val ctx = context() ?: return
    val cfg = ConfigRepo.get(ctx)
    // 「打开即关闭」的应用被划掉：它可能还有前台服务、进程不马上死，不能只等进程死亡
    // 才解除压制。先延后 2 秒复查，确认它不在前台了再清标记并重新对账。
    if (pkg == offAppForeground) {
        log(ctx, LogCat.DIAG, "$pkg (off trigger) task removed -> recheck")
        scheduleOffAppRecheck(ctx, pkg)
        return
    }
    // 默认组和规则组的目标共用一份口径（复查路径也一样）
    val isTarget = isTargetPackage(cfg, pkg)
    val verdict = taskRemovalVerdict(
        enabled = cfg.enabled,
        featureEnabled = cfg.disconnectOnTaskRemoved,
        paused = automationPaused,
        offAppForeground = offAppForeground != null,
        wifiSuppressed = wifiSuppressed,
        target = isTarget,
        aliveTarget = aliveTargets.contains(pkg),
    )
    if (verdict != TaskRemovalVerdict.HANDLE) {
        logTaskRemovalSkip(ctx, pkg, verdict)
        return
    }

    // 任务刚被移除，可引擎里它还是前台应用 —— 移除的只能是同一应用的**另一条**任务记录：
    // 浏览器每开一个窗口都会新建 task，旧的那条被系统清掉时同样回调 removeTask，
    // 包名完全正确。照单全收的结果就是日志里那种「打开 → 两秒后 task removed → 关 VPN」
    // 的循环，用户正在浏览，VPN 却一次次掉。
    //
    // 真划掉时桌面的 resume 事件一般紧跟着这个回调，所以这里先挂一笔，两秒后再看：
    // 那时它已经不在前台，就按正常退出处理，整体只是晚了 2 秒。
    if (isStaleTaskRemoval(pkg, lastForeground)) {
        log(ctx, LogCat.DIAG, "$pkg -> task removed ignored（仍是前台应用，判定为残留任务记录）")
        scheduleTaskRecheck(ctx, pkg)
        return
    }
    // 刚把客户端界面拉到前台：目标应用是被我们挤下去的，不是用户离开。
    // 这里不复查——界面会停在前面几秒，复查只会得到「它确实不在前台」而照样关掉。
    if (isUiInducedTaskRemoval(
            now = SystemClock.elapsedRealtime(),
            uiShownAt = uiShownAt,
            windowMs = UI_TASK_REMOVAL_GUARD_MS,
        )
    ) {
        log(ctx, LogCat.DIAG, "$pkg -> task removed ignored（刚打开客户端界面，判定为被挤到后台）")
        return
    }
    // 进程还在前台：#21 里 bard 明明在用，task 回调却先到——Android 16 上
    // activityResumed 挂不上，lastForeground 只能靠 startActivity 更新，容易被
    // toast、系统界面盖掉。于是 VPN 连上两秒就被关，用户看到的是「闪一下」。
    // 真被划掉的应用会掉出前台（SERVICE / CACHED），这里不会把用户的操作放过。
    if (isProcessForeground(ctx, pkg)) {
        log(
            ctx,
            LogCat.DIAG,
            "$pkg -> task removed ignored（进程仍在前台，判定为系统收走任务记录）",
        )
        return
    }
    // 冷启动尚未稳定：X 在 foreground 后几秒重建任务栈时，lastForeground 可能被系统界面
    // 盖掉、进程 importance 也暂时不是 FOREGROUND。宽限期且进程还在就按残留任务复查，
    // 别把「正在打开」当成「用户划掉」（#30）。
    if (inLaunchGrace(
            now = SystemClock.elapsedRealtime(),
            gracePkg = launchGracePkg,
            graceUntil = launchGraceUntil,
            pkg = pkg,
            processAlive = isProcessAlive(ctx, pkg),
            windowMs = LAUNCH_GRACE_MS,
        )
    ) {
        log(ctx, LogCat.DIAG, "$pkg -> task removed ignored（目标应用仍在启动宽限内）")
        scheduleTaskRecheck(ctx, pkg)
        return
    }
    log(ctx, LogCat.DIAG, "$pkg -> task removed")
    applyTaskRemoval(ctx, cfg, pkg)
}

/** 同一包同一原因多久内不重复记：用户反复上滑会连着触发回调，不节流会被刷满 */
private const val TASK_SKIP_LOG_MS = 60_000L

/**
 * 划掉任务被跳过时，把原因写出来。
 *
 * 以前这里是一串 `&&` 直接 return，日志里什么都没有；用户以为「模块没反应」，
 * 其实是「划掉任务即断开」没开、或者这个包不在目标列表——都是自己改一下就好。
 */
internal fun Engine.logTaskRemovalSkip(
    ctx: Context,
    pkg: String,
    verdict: TaskRemovalVerdict,
) {
    val now = SystemClock.elapsedRealtime()
    val key = "$pkg/${verdict.name}"
    val last = taskSkipLoggedAt[key]
    if (last != null && now - last < TASK_SKIP_LOG_MS) return
    taskSkipLoggedAt[key] = now
    log(ctx, LogCat.DIAG, "$pkg -> task removed ignored（${taskRemovalSkipReason(verdict)}）")
}

/** 给某个包分配新的复查 token，旧 token 的复查自动作废；不同包互不影响 */
private fun Engine.nextTaskRecheckToken(pkg: String): Int {
    val token = ++taskRecheckToken
    taskRecheckTokens[pkg] = token
    return token
}

/** 残留任务记录的复查：两秒后该包仍不在前台，才按划掉处理 */
internal fun Engine.scheduleTaskRecheck(ctx: Context, pkg: String) {
    val token = nextTaskRecheckToken(pkg)
    fun recheck() {
        if (taskRecheckTokens[pkg] != token) return
        // 两秒过去它还在前台：确实是同一应用的另一条任务记录被清掉，什么都不做
        if (lastForeground == pkg) return
        // 复查时仍在冷启动宽限内、进程也还在：等宽限结束后再确认一次，
        // 既不误关正在打开的 X，也不会放掉宽限后真的划掉（#30）
        if (inLaunchGrace(
                now = SystemClock.elapsedRealtime(),
                gracePkg = launchGracePkg,
                graceUntil = launchGraceUntil,
                pkg = pkg,
                processAlive = isProcessAlive(ctx, pkg),
                windowMs = LAUNCH_GRACE_MS,
            )
        ) {
            log(ctx, LogCat.DIAG, "$pkg -> task removed（复查仍在启动宽限内，稍后再确认）")
            val wait = (launchGraceUntil - SystemClock.elapsedRealtime()).coerceAtLeast(500L)
            handler.postDelayed({ recheck() }, wait)
            return
        }
        // 这两秒里配置可能被改过（模块停用、关掉「划掉即断开」、把这个包移出目标）：
        // 必须按复查这一刻的配置判断，不能拿两秒前的旧快照继续关 VPN
        val fresh = ConfigRepo.getOrNull(ctx)
        if (fresh == null) {
            noteConfigMissing(ctx, "task recheck")
            return
        }
        val verdict = taskRemovalVerdict(
            enabled = fresh.enabled,
            featureEnabled = fresh.disconnectOnTaskRemoved,
            paused = automationPaused,
            offAppForeground = offAppForeground != null,
            wifiSuppressed = wifiSuppressed,
            target = isTargetPackage(fresh, pkg),
            aliveTarget = aliveTargets.contains(pkg),
        )
        if (verdict != TaskRemovalVerdict.HANDLE) {
            logTaskRemovalSkip(ctx, pkg, verdict)
            return
        }
        log(ctx, LogCat.DIAG, "$pkg -> task removed（复查确认已离开前台）")
        applyTaskRemoval(ctx, fresh, pkg)
    }
    handler.postDelayed({ recheck() }, TASK_RECHECK_MS)
}

/** 「打开即关闭」应用被划掉后的延迟复查：确认它已不在前台再清压制 */
internal fun Engine.scheduleOffAppRecheck(ctx: Context, pkg: String) {
    val token = nextTaskRecheckToken(pkg)
    handler.postDelayed({
        if (taskRecheckTokens[pkg] != token) return@postDelayed
        if (offAppForeground != pkg) return@postDelayed
        // 还在前台：清掉的只是同一应用的另一条任务记录，压制继续压着
        if (lastForeground == pkg) return@postDelayed
        offAppForeground = null
        log(ctx, LogCat.DIAG, "$pkg (off trigger) task removed（复查确认已离开前台）")
        resumeAfterOffSuppressor(ctx)
    }, TASK_RECHECK_MS)
}

/**
 * 关闭类应用退出后重新对账。
 *
 * 进入它的那一刻看门狗被停掉了；如果不重新拉起，Wi-Fi 开启规则 / 时段窗口这类
 * 不依赖目标应用的触发条件就再也没人评估。这里走一次完整的网络 + 重排，和
 * 解锁 / 暂停恢复同一套入口。
 */
internal fun Engine.resumeAfterOffSuppressor(ctx: Context?) {
    val c = ctx ?: return
    val raw = ConfigRepo.getOrNull(c) ?: return
    if (!shouldResumeAfterOffSuppressor(
            enabled = raw.enabled,
            hasAnyClient = raw.hasAnyClient(),
            paused = automationPaused,
            screenOff = screenOffActive,
        )
    ) return
    handleNetworkChanged()
    startWatchdog()
    publishRuntime(c)
}

internal fun Engine.applyTaskRemoval(ctx: Context, cfg: Config, pkg: String) {
    val wasForeground = lastForegroundTarget == pkg
    // 另一目标正停在前台时保留会话，避免把用户还在用的那个一起断掉
    val anotherInFront = anotherTargetInForeground(lastForeground, pkg, aliveTargets)
    aliveTargets.remove(pkg)
    if (lastForeground == pkg) lastForeground = null
    if (wasForeground) lastForegroundTarget = null
    // 划掉的正好是刚在用的那个，或者开着「划掉任意目标即断开」：其它目标只是挂在后台的进程，
    // 算这次会话结束。否则它们的存活会让 VPN 一直被拽住，划掉当前应用也不断开。
    if (shouldEndSessionOnLeave(
            removedWasForeground = wasForeground,
            remainingTargets = aliveTargets.size,
            dismissMode = cfg.dismissMode,
            anotherTargetInForeground = anotherInFront,
        )
    ) {
        aliveTargets.clear()
        log(
            ctx,
            if (wasForeground) "other targets only in background -> end session"
            else "a background target was dismissed -> end session",
        )
    } else if (cfg.dismissMode == Config.DISMISS_ALL && aliveTargets.isNotEmpty()) {
        log(ctx, LogCat.DIAG, "session kept: ${aliveTargets.size} target(s) still alive（全部退出才断）")
    }
    if (shouldScheduleOffAfterDeath(true, aliveTargets.size)) {
        scheduleOff(ctx, "$pkg task removed")
    }
}

internal fun Engine.scheduleOff(ctx: Context?, reason: String, debounceMs: Long = OFF_FAST_MS) {
    val context = ctx ?: return
    val token = ++offToken
    handler.postDelayed({
        if (token != offToken) return@postDelayed
        val cfg = ConfigRepo.get(context)
        // 时段窗口、强制组、Wi-Fi 开启规则都算「没有目标也该保持连接」的触发条件；
        // 以前这里只认 wifiOnActive，时段窗口里退出目标应用会把 VPN 关掉且不再恢复
        refreshSchedule(context, cfg)
        val keepActive = cfg.enabled && !wifiSuppressed &&
            !scheduleBlocksAutoStart(cfg) && hasIdleTrigger(cfg)
        if (!shouldRunDelayedOff(
                token,
                offToken,
                aliveTargets.isNotEmpty(),
                keepActive,
            )
        ) return@postDelayed
        turnOff(reason)
    }, debounceMs)
}

/**
 * 停止并稍后重启客户端的 VpnService。
 *
 * 600ms 窗口里可能又打开了「关闭 VPN」应用、切了网络、改了 VPN 包或进入手动关闭状态，
 * 所以执行前必须重新读取配置并逐项确认，不能只看启动序号。
 */
internal fun Engine.scheduleDelayedServiceStart(ctx: Context, cfg: Config) {
    if (cfg.vpnPackage.isEmpty()) return
    val scheduledPackage = cfg.vpnPackage
    // 记下这一组是谁：多组时顶层 cfg.vpnPackage 只是默认组的客户端，
    // 排完队再读顶层配置会把「另一组固定的客户端」误判成「用户换了客户端」而取消启动
    val scheduledRuleId = activeRuleId
    // 「这次是服务方式发起的」要等到**真的发出去**那一刻才记。排队之后经常被
    // 取消（下面 allowed=false 那条），提前写下的 "service" 会留在引擎里，
    // 把之后任何一次连上都记成 service：日志 21:31:58 / 21:32:53 两次
    // 「delayed service start cancelled」，21:33:35 就写下了
    // `external mode 'service' works`——而那一秒隧道其实是「测试外部控制」拉起来的，
    // 同一秒上一行刚写着 `client test success: ... / activity (pinned)`。
    // 只有本轮第一次启动才先停掉残留实例：这时客户端可能还挂着上一次的会话，
    // 停一下再起才能干净地建新隧道。重试时绝不能再停——第二次 stopService 会把
    // 第一次刚刚开始建立的隧道推倒，日志 17:52:53→17:53:10 的 17 秒就是这么来的
    // （三次「restart VPN service」，每次都先 stop 再 start）。
    if (externalAttempts <= 1) {
        ExternalControl.stopVpnService(ctx, scheduledPackage)
    }
    val token = ++startToken
    handler.postDelayed({
        val raw = ConfigRepo.get(ctx)
        // 排队期间配置可能改过：客户端还配在原来的组里才算数（默认组看顶层，规则组按 id 找启用组）
        val stillConfigured = if (scheduledRuleId.isEmpty()) {
            raw.vpnPackage == scheduledPackage
        } else {
            raw.rules.any {
                it.enabled && it.id == scheduledRuleId && it.vpnPackage == scheduledPackage
            }
        }
        val current = if (stillConfigured) {
            raw.forClient(scheduledPackage, scheduledRuleId)
        } else {
            raw
        }
        // 这 250ms 里也可能刚进入暂停/锁屏断开/时段窗口外/低电量/未插电，
        // 任何一条都要求不能再把客户端服务拉起来
        val envOpen = !automationPaused && !screenOffActive &&
            !scheduleBlocksAutoStart(current) && !isBatteryLowActive(current) &&
                !isChargeOnlyActive(current)
        val wifiOnActive = current.enabled && envOpen && isWifiOnActive(current)
        // 排队的这 250ms 里隧道可能已经通了（客户端自己恢复连接、或上一次启动终于生效）。
        // 这时再发一次启动，v2rayNG 会把刚建好的核心推倒重建，表现就是「连上五秒又掉」。
        val tunnelUp = hasVpnTransport(ctx)
        val allowed = shouldRunDelayedStart(
            token = token,
            currentToken = startToken,
            scheduledVpnPackage = scheduledPackage,
            enabled = current.enabled && envOpen,
            currentVpnPackage = current.vpnPackage,
            offAppForeground = offAppForeground != null,
            userOff = userOff,
            wifiSuppressed = wifiSuppressed,
            networkAllowed = isNetworkAllowed(current),
            hasAliveTarget = aliveTargets.any { it in current.targets },
            wifiOnActive = wifiOnActive,
            hasTunnel = tunnelUp,
            // 「目标刚启动」这一段里 aliveTargets 还是空的：只要它已经是当前前台，
            // 就说明用户确实要用它，不该因为拿不到进程而取消这次启动
            scheduledInFront = lastForeground == scheduledPackage ||
                lastForegroundTarget == scheduledPackage,
        )
        if (!allowed) {
            // 这次启动没发出去，就不能再拿它解释接下来的连接
            markPendingExternalMode(null)
            log(
                ctx,
                if (tunnelUp) {
                    "delayed service start skipped: tunnel is already up"
                } else {
                    "delayed service start cancelled (state changed)"
                },
            )
            return@postDelayed
        }
        markPendingExternalMode("service")
        ExternalControl.startVpnService(ctx, scheduledPackage)
        // 原来等 600ms 是为了让 stopService 先落地；250ms 足够，用户感知上是半秒差距
    }, 250L)
}

