package com.vpnautoswitch.module.system

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import com.vpnautoswitch.module.ModuleContract

/**
 * 启动 VPN：优先直接启动它的 VpnService（system_server 有权限启动非 exported 组件，
 * 而且不会把前台应用顶到后台）；不行再退回它导出的外部控制 Activity。
 */
/** 只启动它的 VpnService（完全没有界面） */
internal fun ExternalControl.startVpnService(ctx: Context, pkg: String): Boolean {
    if (pkg.isEmpty()) return false
    // 先记下原样：下面的 unstop 会把 stopped 标记抹掉，等失败之后再查就永远
    // 显示「未停用」，恰好把最有价值的那条线索洗掉了
    val stateBefore = Packages.stateLabel(ctx, pkg)
    // 被强停过的包处于 stopped 状态，startForegroundService 会「成功」返回，
    // 但系统不会真的把它拉起来 —— 日志里就是「started VPN service」连着打三次、
    // 却一直没有隧道。以前清标记放在写 always-on 的那条路径里，比这里晚十秒，
    // 开机后第一次打开目标应用必然踩空。启动之前先清，代价只是一次反射。
    Packages.unstop(pkg)
    val now = SystemClock.elapsedRealtime()
    // 探测失败的结果只保留一分钟：PackageManager 在客户端升级 / 刚装完时会短暂
    // 查不到服务，缓存到进程死亡为止的话，之后就永远「启动」不起来了。
    val probedAt = noVpnService[pkg]
    if (probedAt != null && now - probedAt < SERVICE_PROBE_TTL_MS) return false
    noVpnService.remove(pkg)

    val service = findVpnService(ctx, pkg)
    if (service == null) {
        noVpnService[pkg] = now
        // 必须留一条：否则日志里只有一串「restart VPN service (attempt N)」，
        // 却没有任何 started，看不出启动请求根本没发出去
        ModuleLog.append(
            ctx,
            "no VpnService in $pkg -> ${SERVICE_PROBE_TTL_MS / 1000} 秒内不再启动它",
        )
        return false
    }
    return try {
        // startForegroundService 返回 null 表示系统拒绝了这次启动（最常见的是包仍是
        // stopped 状态，或者被后台限制拦住）。以前不看返回值，一律记「started」，
        // 日志里就会出现「启动了三次、每次都 started，却十几秒没隧道」的假象。
        val started = ctx.startForegroundService(Intent().setComponent(ComponentName(pkg, service)))
        if (started == null) {
            Engine.noteStartOutcome(OUTCOME_REJECTED)
            ModuleLog.append(
                ctx,
                "start VPN service rejected: $service（拉起前包状态：$stateBefore）",
            )
            false
        } else {
            Engine.noteStartOutcome(OUTCOME_ACCEPTED)
            ModuleLog.append(ctx, "started VPN service $service")
            scheduleServiceCheck(ctx, pkg, service)
            true
        }
    } catch (t: Throwable) {
        // 这里不写进 noVpnService：抛异常是这一次调用的问题（服务已在启动中、
        // 权限瞬时不可用），不代表这个包里没有 VpnService，下次照样要试
        ModuleLog.append(ctx, "start VPN service failed: $t")
        false
    }
}

/**
 * 两秒后回来看一眼，确认服务真的活了。
 *
 * `startForegroundService` 返回非 null 只说明系统收下了这次调用，客户端进程有
 * 没有留住服务是另一回事。以前两者在日志里长得一模一样：一行 started，然后什么
 * 都没有；用户和排查的人只能猜是「系统拦的」还是「客户端自己退的」。
 */
internal fun ExternalControl.scheduleServiceCheck(ctx: Context, pkg: String, service: String) {
    try {
        Engine.handler.postDelayed({
            val alive = Engine.isProcessAlive(ctx, pkg)
            Engine.noteStartOutcome(if (alive) OUTCOME_ALIVE else OUTCOME_GONE)
            ModuleLog.append(
                ctx,
                if (alive) {
                    "$service 启动 2s 后进程仍在，等隧道"
                } else {
                    "$service 启动 2s 后进程已退出（请求被接受、进程没留住，客户端自己退了）"
                },
            )
        }, SERVICE_CHECK_DELAY_MS)
    } catch (t: Throwable) {
        // 工作线程还没接上：跳过这次验证，不影响启动本身
    }
}

/** 停掉残留的 VpnService 实例（先把状态清干净，再启动才能建立新隧道） */
internal fun ExternalControl.stopVpnService(ctx: Context, pkg: String): Boolean {
    if (pkg.isEmpty()) return false
    val service = findVpnService(ctx, pkg) ?: return false
    return try {
        ctx.stopService(Intent().setComponent(ComponentName(pkg, service)))
        true
    } catch (t: Throwable) {
        false
    }
}

/**
 * 预热客户端进程：bind 一下它的 VpnService，把进程拉进内存，但不建立隧道。
 *
 * bindService 只会触发 onCreate / onBind，客户端不会 establish——那一步在
 * onStartCommand 或用户点「连接」时才发生，所以不会出现「想关却把它打开了」。
 * 拿到连接后立刻解绑，不留悬挂 binder；失败就当作没预热，下次照旧冷启动。
 */
internal fun ExternalControl.prewarm(ctx: Context, pkg: String, handler: Handler? = null): Boolean {
    if (pkg.isEmpty()) return false
    // bindService 同样会被 stopped 拒绝，预热等于白做
    Packages.unstop(pkg)
    val service = findVpnService(ctx, pkg)
    if (service == null) {
        ModuleLog.append(ctx, "prewarm: 没找到 $pkg 的 VpnService，跳过")
        return false
    }

    val released = java.util.concurrent.atomic.AtomicBoolean(false)
    val connected = java.util.concurrent.atomic.AtomicBoolean(false)
    var conn: ServiceConnection? = null
    // 回调走调用方的工作线程：system_server 的主线程经常被别的事占住，
    // 3 秒都排不上队的话会误判成「没连上」
    val main = handler ?: Handler(Looper.getMainLooper())
    val release = {
        val c = conn
        if (c != null && released.compareAndSet(false, true)) {
            try {
                ctx.unbindService(c)
            } catch (t: Throwable) {
                // 已经解绑或从未绑上，忽略
            }
        }
    }

    conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            connected.set(true)
            ModuleLog.append(ctx, "prewarm: $pkg 进程已就绪")
            main.post { release() }
        }

        override fun onServiceDisconnected(name: ComponentName?) {}
    }

    return try {
        val bound = ctx.bindService(
            Intent().setComponent(ComponentName(pkg, service)),
            conn,
            Context.BIND_AUTO_CREATE
        )
        if (!bound) {
            ModuleLog.append(ctx, "prewarm: bind 被系统拒绝（$pkg）")
            released.set(true)
            false
        } else {
            // 客户端可能是冷启动，6 秒还没连上就放弃（也顺便看出进程到底起来没有）
            main.postDelayed({
                if (!connected.get()) {
                    val alive = processAlive(ctx, pkg)
                    ModuleLog.append(
                        ctx,
                        "prewarm: 6 秒内没连上（客户端进程" +
                            (if (alive) "已启动，服务拒绝了绑定" else "没起来") +
                            "），放弃本次预热",
                    )
                }
                release()
            }, PREWARM_TIMEOUT_MS)
            true
        }
    } catch (t: Throwable) {
        released.set(true)
        ModuleLog.append(ctx, "prewarm failed: $t")
        false
    }
}

/** bind 卡住时用来判断「进程起来了但服务没让连」还是「进程根本没被拉起」 */
internal fun ExternalControl.processAlive(ctx: Context, pkg: String): Boolean = try {
    val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
    am.runningAppProcesses?.any {
        it.processName == pkg || it.processName.startsWith("$pkg:")
    } == true
} catch (t: Throwable) {
    false
}

/** 会短暂显示客户端界面：仅在用户明确允许时调用 */
internal fun ExternalControl.start(ctx: Context, pkg: String): Boolean {
    // 实测直接 startForegroundService 启动 TunService 时，服务起来了但隧道不建立
    // （拿不到应用自己的初始化上下文），所以优先走官方导出的外部控制入口。
    if (launch(ctx, pkg, startSuffixes(pkg), unsupportedStart)) return true
    return startVpnService(ctx, pkg)
}

/**
 * 把客户端界面拉到前台，让它自己连。
 *
 * 这是「允许短暂打开 VPN 客户端界面」真正的兜底。以前那条路径调的还是 [start]：
 * 没有 START_CLASH 入口的客户端（FlClash 改版这类）会被当成「再启动一次服务」，
 * 界面一次都没出来过，最后只留一句「无法在后台拉起」。日志看着像试过了，其实没有。
 */
internal fun ExternalControl.openUi(ctx: Context, pkg: String): Boolean {
    if (pkg.isEmpty()) return false
    // 重连是一轮一轮来的，每轮都把界面顶到最前面，用户会觉得这个应用被劫持了。
    // 刚拉过一次就认为「已经在这条路上」，直接返回成功，让上层别再退回去启动服务。
    val now = SystemClock.elapsedRealtime()
    val shownAt = uiShownAt[pkg] ?: 0L
    if (shownAt != 0L && now - shownAt < UI_REOPEN_GUARD_MS) return true
    val intent = try {
        ctx.packageManager.getLaunchIntentForPackage(pkg)
    } catch (t: Throwable) {
        null
    } ?: run {
        ModuleLog.append(ctx, "$pkg 没有可启动的界面")
        return false
    }
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    return try {
        ctx.startActivity(intent)
        uiShownAt[pkg] = now
        ModuleLog.append(ctx, "brought $pkg UI to front")
        true
    } catch (t: Throwable) {
        ModuleLog.append(ctx, "open $pkg UI failed: $t")
        false
    }
}

/**
 * 用「看得见」的方式拉起客户端：先试官方外部控制入口（不弹界面），
 * 再试直接启动 VpnService，都起不来才打开应用界面。
 * 只在用户允许短暂打开界面时才该走这条路。
 */
internal fun ExternalControl.startWithUi(ctx: Context, pkg: String): Boolean = startModeWithUi(ctx, pkg) != null

/**
 * 同 [startWithUi]，但回报**实际走通的那条路**。
 *
 * 以前这里是「START_CLASH 失败就开界面」，中间那一步 `startVpnService` 被跳过了。
 * FlClash 改版没有 START_CLASH，服务却一启动就能连上（日志 03:28:40 启动、
 * 03:28:44 隧道通），于是每次都被当成「只能靠界面」，把它的界面一次一次拉到前台。
 *
 * @return "activity"（外部控制入口）/ "service"（VpnService）/ "ui"（界面）/ null
 */
internal fun ExternalControl.startModeWithUi(ctx: Context, pkg: String): String? {
    if (prefersService(ctx, pkg)) {
        if (startVpnService(ctx, pkg)) return "service"
        if (launch(ctx, pkg, startSuffixes(pkg), unsupportedStart)) return "activity"
    } else {
        if (launch(ctx, pkg, startSuffixes(pkg), unsupportedStart)) return "activity"
        if (startVpnService(ctx, pkg)) return "service"
    }
    return if (openUi(ctx, pkg)) "ui" else null
}

/**
 * 这个客户端有没有能 resolve 到启动入口（只查，不发）。
 *
 * 用来判断「服务方式值不值得固定」：能查到入口的客户端，入口永远比
 * 「服务起来了但隧道不建」可靠，不该把服务固定下来挡住它。
 */
internal fun ExternalControl.hasExternalStart(ctx: Context, pkg: String): Boolean {
    if (pkg.isEmpty()) return false
    return startSuffixes(pkg).any { suffix ->
        try {
            ctx.packageManager.resolveActivity(
                Intent("$pkg.$suffix").setPackage(pkg).addCategory(Intent.CATEGORY_DEFAULT),
                PackageManager.MATCH_DEFAULT_ONLY,
            ) != null
        } catch (t: Throwable) {
            false
        }
    }
}

/**
 * 这条客户端该不该先试 VpnService。
 *
 * 用户固定过就听固定的；没固定过才看配方——v2rayNG 这类从来没有外部控制入口的客户端，
 * 以前每次冷启动都要先发一次注定失败的 `START_CLASH`，多一次跨进程查询、
 * 多一行「没有 action.START_CLASH 入口，改用备用方式」，把真正的原因埋掉。
 */
internal fun ExternalControl.prefersService(ctx: Context, pkg: String): Boolean {
    val pinned = pinnedMode(ctx, pkg)
    if (pinned != null) return pinned == ClientRecipes.MODE_SERVICE
    return ClientRecipes.of(pkg)?.preferredMode == ClientRecipes.MODE_SERVICE
}

/**
 * 同 [start]，但回报**实际走通的那条路**。
 *
 * 以前调用方一律把成功记成 "activity"，可 [start] 在 `START_CLASH` 失败后会退回
 * 直接启动 VpnService —— 那和界面没有任何关系。FlClash 就是这么被记错的：
 * 日志 03:12:23 只启动了服务、03:12:28 却写下 `external mode 'activity' works`，
 * 下一次进到 activity 分支就跑去弹它的界面。
 *
 * @return "activity"（客户端导出的外部控制入口）/ "service"（直接启动 VpnService）/ null
 */
internal fun ExternalControl.startMode(ctx: Context, pkg: String): String? {
    if (prefersService(ctx, pkg)) {
        if (startVpnService(ctx, pkg)) return "service"
        return if (launch(ctx, pkg, startSuffixes(pkg), unsupportedStart)) "activity" else null
    }
    if (launch(ctx, pkg, startSuffixes(pkg), unsupportedStart)) return "activity"
    return if (startVpnService(ctx, pkg)) "service" else null
}

/**
 * 这个客户端该试哪些启动入口。
 *
 * 认得出配方就按配方给的顺序（FlClash 只有 `action.START`，先试 `START_CLASH`
 * 等于每次白查一次）；认不出来仍按 Clash 系的老后缀试，行为和 1.9.20 之前一致。
 */
/**
 * 启动入口后缀的优先级：用户探测到的 > 内置配方 > 默认。
 *
 * 探测结果带时间戳，超过保鲜期不用（避免客户端升级后入口变了还用旧的）；
 * 包名对不上也不用。探测失败时退回原来的表，行为完全不变。
 */
internal fun ExternalControl.startSuffixes(pkg: String): List<String> {
    val probed = probeSuffix(pkg)
    if (probed != null) return listOf(probed) + (ClientRecipes.of(pkg)?.startSuffixes ?: DEFAULT_START_SUFFIXES)
    return ClientRecipes.of(pkg)?.startSuffixes ?: DEFAULT_START_SUFFIXES
}

internal fun ExternalControl.probeSuffix(pkg: String): String? = try {
    val ctx = Engine.context() ?: return null
    val raw = android.provider.Settings.Secure.getString(
        ctx.contentResolver, ModuleContract.PROBE_RESULT_KEY,
    )
    val record = LaunchProbeRecord.parse(raw) ?: return null
    if (record.packageName != pkg) return null
    if (System.currentTimeMillis() - record.at > LaunchProbeRecord.MAX_AGE_MS) return null
    LaunchProbeRecord.startSuffixOf(record)
} catch (t: Throwable) {
    null
}

internal fun ExternalControl.stopSuffixes(pkg: String): List<String> =
    ClientRecipes.of(pkg)?.stopSuffixes ?: DEFAULT_STOP_SUFFIXES

/** 找出包里声明了 BIND_VPN_SERVICE 的服务（VpnService 实现） */
internal fun ExternalControl.findVpnService(ctx: Context, pkg: String): String? = try {
    val info = ctx.packageManager.getPackageInfo(pkg, PackageManager.GET_SERVICES)
    info.services?.firstOrNull {
        it.permission == "android.permission.BIND_VPN_SERVICE"
    }?.name ?: info.services?.firstOrNull {
        it.name.contains("Tun", ignoreCase = true)
    }?.name
} catch (t: Throwable) {
    null
}

internal fun ExternalControl.stop(ctx: Context, pkg: String): Boolean =
    launch(ctx, pkg, stopSuffixes(pkg), unsupportedStop)

/**
 * 无 UI 的停止请求。Clash 系在进程内注册了 `\.intent.action.CLASH_REQUEST_STOP`
 * 的接收器，VPN 还连着就说明进程一定活着，所以这条广播能被收到。
 */
internal fun ExternalControl.requestStop(ctx: Context, pkg: String): Boolean = try {
    if (pkg.isEmpty()) {
        false
    } else {
        ctx.sendBroadcast(Intent("$pkg.intent.action.CLASH_REQUEST_STOP").setPackage(pkg))
        true
    }
} catch (t: Throwable) {
    false
}

/**
 * 按候选顺序找客户端导出的外部控制入口，命中就发出去。
 *
 * 以前只认 `action.START_CLASH` 一个后缀，FlClash 导出的 `action.START`
 * 永远匹配不上，两条路都断，表现就是「模块对它完全没反应」（#19）。
 *
 * @param suffixes 候选后缀，拼成 `<包名>.<后缀>`；全部落空返回 false
 */
internal fun ExternalControl.launch(
    ctx: Context,
    pkg: String,
    suffixes: List<String>,
    unsupported: MutableSet<String>
): Boolean {
    if (pkg.isEmpty() || suffixes.isEmpty()) return false

    var missing = 0
    var freshMiss = false

    for (suffix in suffixes) {
        val key = "$pkg|$suffix"
        if (key in unsupported) {
            missing++
            continue
        }

        val action = "$pkg.$suffix"
        val intent = Intent(action)
            .setPackage(pkg)
            .addCategory(Intent.CATEGORY_DEFAULT)

        val resolved = try {
            ctx.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
        } catch (t: Throwable) {
            null
        }
        if (resolved == null) {
            if (unsupported.add(key)) freshMiss = true
            missing++
            continue
        }

        return try {
            intent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
            ctx.startActivity(intent)
            ModuleLog.append(ctx, "external control: ${resolved.activityInfo.name} ($suffix)")
            true
        } catch (t: Throwable) {
            ModuleLog.append(ctx, "external control failed: $t")
            false
        }
    }

    // 只在第一次全部落空时写一行：轮询每秒都会走到这里，重复写会把日志刷满
    if (freshMiss && missing == suffixes.size) {
        ModuleLog.append(
            ctx,
            "$pkg 没有 ${suffixes.joinToString(" / ")} 入口，改用备用方式"
        )
    }
    return false
}
