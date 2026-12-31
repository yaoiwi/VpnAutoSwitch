package com.vpnautoswitch.module.ui

import android.os.Build
import com.vpnautoswitch.module.BuildConfig
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.system.DeviceInfo
import com.vpnautoswitch.module.system.HookHealth
import com.vpnautoswitch.module.system.LogPolicy
import com.vpnautoswitch.module.system.hookReport
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** 开启超过这么久就认为偏慢，在诊断里标黄 */
private const val SLOW_ON_MS = 5_000L

/** 通知内容超过这么久没更新，就认为链路可能断了 */
private const val NOTIFY_STALE_MS = 30 * 60_000L

/**
 * 状态通知这条链路是否通。
 *
 * 模块写内容、App 渲染，任何一环断了通知都不会出现，而且失败时是静默的——
 * 三条判据（权限、有没有上报过、多久没更新）刚好能把三种断点分开。
 */
/** 被手动强停后多久内值得提醒：强停会让本应用后台同步彻底停摆 */
private const val FORCE_STOP_FRESH_MS = 60 * 60_000L

/**
 * 本应用在后台能不能活下来。
 *
 * 模块跑在 system_server 里，但配置镜像、状态通知和自检数据都依赖本应用进程。
 * 电池优化白名单、受限后台、通知权限、最近是否被强停，这些开关散落在系统设置
 * 各处，这里合成一页给出结论和直达入口。
 */
internal fun appAliveCheck(
    diagnostics: Diagnostics,
    config: Config,
    now: Long,
): CheckItem {
    val batteryOk = diagnostics.ignoringBatteryOptimizations
    val restricted = diagnostics.backgroundRestricted
    val noNotify = config.statusNotification && !diagnostics.notifyPermission
    val recentStop = diagnostics.lastExitReason == "user_stopped" &&
        diagnostics.lastExitAt > 0L &&
        now - diagnostics.lastExitAt <= FORCE_STOP_FRESH_MS
    val warn = !batteryOk || restricted || noNotify || recentStop
    return CheckItem(
        L("本应用后台存活"),
        if (warn) CheckStatus.WARN else CheckStatus.OK,
        buildString {
            append(
                if (batteryOk) {
                    L("电池优化：已忽略，不受系统省电限制")
                } else {
                    L("电池优化：未加入白名单，长时间在后台可能被系统限制")
                }
            )
            append("\n")
            append(
                if (restricted) {
                    L("受限后台：系统已限制本应用的后台活动")
                } else {
                    L("受限后台：否")
                }
            )
            append("\n")
            append(
                if (diagnostics.notifyPermission) {
                    L("通知权限：已授权")
                } else if (config.statusNotification) {
                    L("通知权限：未授权，状态通知不会显示")
                } else {
                    L("通知权限：未授权（状态通知未启用，不影响自动开关）")
                }
            )
            if (diagnostics.lastExitAt > 0L && diagnostics.lastExitReason.isNotEmpty()) {
                append("\n")
                append(
                    Lf(
                        "最近退出：%s（%s）",
                        appExitLabel(diagnostics.lastExitReason),
                        ago(diagnostics.lastExitAt, now),
                    )
                )
            }
            append("\n")
            append(L("如被手动强行停止或系统禁止自启动，后台同步会暂停；重新打开本应用即可恢复。可在应用信息里放开自启动并关闭省电限制"))
        },
        when {
            !batteryOk -> CheckAction.OpenBatteryOptimization
            restricted -> CheckAction.OpenAppDetails(BuildConfig.APPLICATION_ID)
            noNotify -> CheckAction.OpenNotificationSettings(BuildConfig.APPLICATION_ID)
            else -> null
        },
    )
}

internal fun appExitLabel(reason: String): String = when (reason) {
    "user_stopped" -> L("被手动强行停止")
    "low_memory" -> L("内存不足被回收")
    "crash" -> L("异常崩溃")
    "anr" -> L("无响应被结束")
    "killed" -> L("被系统结束")
    else -> reason
}

internal fun notificationCheck(
    config: Config,
    diagnostics: Diagnostics,
    now: Long,
): CheckItem {
    if (!config.statusNotification) {
        return CheckItem(
            L("状态通知"),
            CheckStatus.OK,
            L("未启用（默认关闭，不影响自动开关）"),
        )
    }
    if (!diagnostics.notifyPermission) {
        return CheckItem(
            L("状态通知"),
            CheckStatus.FAIL,
            L("已启用，但本应用没有通知权限，通知不会出现。打开应用时会请求授权，也可以去系统设置里手动打开"),
        )
    }
    return when {
        diagnostics.notifyAt <= 0L -> CheckItem(
            L("状态通知"),
            CheckStatus.WARN,
            L("已启用，但模块还没有上报过通知内容。切一次前台应用再看"),
        )
        now - diagnostics.notifyAt > NOTIFY_STALE_MS -> CheckItem(
            L("状态通知"),
            CheckStatus.WARN,
            Lf(
                "最后一次更新在 %s，超过 30 分钟没变化。如果刚用过目标应用，说明广播没有送达 App",
                ago(diagnostics.notifyAt, now),
            ),
        )
        !diagnostics.notifyOn -> CheckItem(
            L("状态通知"),
            CheckStatus.OK,
            L("模块已撤掉通知（当前不满足显示条件）"),
        )
        else -> CheckItem(
            L("状态通知"),
            CheckStatus.OK,
            Lf(
                "最近一次更新在 %s · %s",
                ago(diagnostics.notifyAt, now),
                diagText(diagnostics.notifyText.ifEmpty { L("（无内容）") }),
            ),
        )
    }
}

internal fun vpnClientCheck(diagnostics: Diagnostics): CheckItem {
    val pkg = diagnostics.vpnPackage
    if (pkg.isEmpty()) {
        return CheckItem(L("VPN 客户端"), CheckStatus.FAIL, L("还没有选择 VPN 客户端"))
    }
    // 模块报的就绪状态比 App 自己查的两三个布尔更全（多一项「被冻结 / 被强停过」），
    // 而且它是在真正动手前后观察的，和失败记录对得上
    val readiness = diagnostics.readiness
    if (readiness.isNotEmpty() && readiness != "READY") {
        val advice = DiagnosticsPolicy.readinessAdvice(readiness)
        return CheckItem(
            L("VPN 客户端"),
            when (readiness) {
                "NOT_INSTALLED", "NO_VPN_SERVICE" -> CheckStatus.FAIL
                // 被强停是模块自己会清的，不算问题，只是解释一下
                "STOPPED" -> CheckStatus.OK
                else -> CheckStatus.WARN
            },
            buildString {
                append(pkg).append(" · ").append(readinessLabel(readiness))
                if (advice.isNotEmpty()) append("\n").append(advice)
            },
            when (readiness) {
                "DISABLED", "SUSPENDED" -> CheckAction.OpenAppDetails(pkg)
                "NO_VPN_SERVICE" -> CheckAction.OpenClientAdapter
                else -> null
            },
        )
    }
    return when {
        diagnostics.vpnInstalled != true -> CheckItem(
            L("VPN 客户端"),
            CheckStatus.FAIL,
            Lf("%s 未安装，或无法查询。重新选择客户端后重试", pkg),
        )
        diagnostics.vpnEnabled == false -> CheckItem(
            L("VPN 客户端"),
            CheckStatus.WARN,
            Lf("%s 已被系统禁用，请在应用信息里启用", pkg),
            CheckAction.OpenAppDetails(pkg),
        )
        diagnostics.vpnHasService == false -> CheckItem(
            L("VPN 客户端"),
            CheckStatus.WARN,
            Lf("%s 没有声明 VpnService，系统无法用它建立隧道", pkg),
            CheckAction.OpenClientAdapter,
        )
        else -> CheckItem(
            L("VPN 客户端"),
            CheckStatus.OK,
            Lf("%s 已安装、启用并声明了 VpnService", pkg),
        )
    }
}

internal fun readinessLabel(name: String): String = when (name) {
    "NOT_INSTALLED" -> L("未安装")
    "DISABLED" -> L("被系统禁用")
    "NO_VPN_SERVICE" -> L("没有声明 VpnService")
    "STOPPED" -> L("被强停过（模块会在启动前自动清掉）")
    "SUSPENDED" -> L("被系统冻结")
    "UNKNOWN" -> L("状态未知")
    else -> name
}

internal fun vpnTunnelCheck(diagnostics: Diagnostics): CheckItem {
    val actual = if (diagnostics.vpnConnected) L("已连接") else L("未连接")
    if (diagnostics.activeRule.isEmpty()) {
        return CheckItem(L("隧道状态"), CheckStatus.UNKNOWN, Lf("模块还没有上报规则；系统当前 %s", actual))
    }
    return when (DiagnosticsPolicy.expectedVpn(diagnostics.activeRule)) {
        DiagnosticsPolicy.ExpectedVpn.ON -> CheckItem(
            L("隧道状态"),
            if (diagnostics.vpnConnected) CheckStatus.OK else CheckStatus.WARN,
            buildString {
                if (diagnostics.vpnConnected) {
                    append(L("规则要求开启，系统 VPN transport 已存在"))
                } else {
                    append(L("规则要求开启，但系统没有 VPN transport。可能仍在连接，或客户端没有建立隧道"))
                    // 模块报的卡点比这句更具体：是在冷却、在等客户端，还是要用户动手
                    if (diagnostics.blocked.isNotBlank()) {
                        append("\n").append(Lf("卡在：%s", diagText(diagnostics.blocked)))
                    }
                }
            },
            // 没连上时最有用的下一步是去适配页确认启动方式
            if (diagnostics.vpnConnected) null else CheckAction.OpenClientAdapter,
        )
        DiagnosticsPolicy.ExpectedVpn.OFF -> CheckItem(
            L("隧道状态"),
            if (diagnostics.vpnConnected) CheckStatus.WARN else CheckStatus.OK,
            if (diagnostics.vpnConnected) {
                L("规则要求断开，但系统仍有 VPN transport。可能是其他 VPN，或关闭尚未完成")
            } else {
                L("规则要求断开，系统当前没有 VPN transport")
            },
        )
        DiagnosticsPolicy.ExpectedVpn.UNKNOWN -> CheckItem(
            L("隧道状态"),
            if (diagnostics.vpnConnected) CheckStatus.OK else CheckStatus.UNKNOWN,
            Lf("系统当前 %s；当前规则不强制开启或关闭", actual),
        )
    }
}

/**
 * 最近一次开启 / 关闭的耗时。
 *
 * 「打开应用要等半天才有网」只能靠体感，看不出慢在客户端建隧道还是模块在重试；
 * 模块每完成一次开关都会把耗时写进设置，这里直接摊开给用户看。
 */
internal fun timingCheck(diagnostics: Diagnostics, now: Long): CheckItem {
    if (diagnostics.lastOnMs <= 0L && diagnostics.lastOffMs <= 0L) {
        return CheckItem(L("开关耗时"), CheckStatus.UNKNOWN, L("还没有记录到完整的开关过程"))
    }
    val slow = diagnostics.lastOnMs >= SLOW_ON_MS
    return CheckItem(
        L("开关耗时"),
        if (slow) CheckStatus.WARN else CheckStatus.OK,
        buildString {
            append(L("上次开启 ")).append(
                if (diagnostics.lastOnMs <= 0L) {
                    L("未记录")
                } else {
                    Lf(
                        "%s（%s）",
                        formatMs(diagnostics.lastOnMs),
                        ago(diagnostics.lastOnAt, now),
                    )
                }
            )
            append(L(" · 上次关闭 ")).append(
                if (diagnostics.lastOffMs <= 0L) {
                    L("未记录")
                } else {
                    Lf(
                        "%s（%s）",
                        formatMs(diagnostics.lastOffMs),
                        ago(diagnostics.lastOffAt, now),
                    )
                }
            )
            if (slow) {
                append("\n").append(L("开启偏慢：看运行日志里是客户端建隧道慢，还是模块在反复重试"))
            }
            if (diagnostics.lastOffReason.isNotBlank()) {
                append("\n").append(L("上次关闭原因：")).append(
                    DiagnosticsPolicy.offReasonLabel(diagnostics.lastOffReason)
                )
            }
        },
    )
}

internal fun formatMs(ms: Long): String =
    if (ms < 1_000L) Lf("%s 毫秒", ms) else Lf("%.1f 秒", ms / 1000.0)

internal fun failureCheck(diagnostics: Diagnostics, now: Long): CheckItem {
    if (diagnostics.lastFailureAt <= 0L) {
        return CheckItem(L("最近失败"), CheckStatus.OK, L("没有记录到失败"))
    }
    val age = (now - diagnostics.lastFailureAt).coerceAtLeast(0L)
    // 失败记录跨天保留，太旧的只能当参考——否则「六小时前关 VPN 没成功」
    // 会被当成现在拉不起客户端，用户照着去改自启和电池优化，白折腾
    val recent = DiagnosticsPolicy.failureIsRecent(age)
    val base = Lf(
        "%s（%s）",
        failureLabel(diagnostics),
        ago(diagnostics.lastFailureAt, now),
    )
    val hints = mutableListOf<String>()
    // 模块算出来的归因优先：它能看到 startForegroundService 的返回值、两秒后进程还在不在，
    // 以及这个客户端有没有成功连上过。App 只能从「阶段 + 次数」猜，猜出来必然更粗
    val moduleHint = diagnostics.lastFailureHint.takeIf { recent && it.isNotBlank() }
    if (moduleHint != null) {
        hints += diagText(moduleHint)
    } else if (recent && DiagnosticsPolicy.shouldSuggestExternalControl(
            stage = diagnostics.lastFailureStage,
            streak = diagnostics.lastFailureStreak,
            clientMode = diagnostics.clientMode,
        )
    ) {
        hints += if (diagnostics.lastFailureStage == "stop") {
            L("这个客户端被固定成 VpnService 方式，模块只能用系统设置去关，关不掉时不会改走外部控制。到首页的「客户端适配」点一次「测试外部控制」，成功后会自动改用这种方式")
        } else {
            L("这个客户端被固定成 VpnService 方式，模块不会改走外部控制。到首页的「客户端适配」点一次「测试外部控制」，成功后会自动改用这种方式")
        }
    }
    // 上一条已经说过「换方式」就不再重复；这里只在还没提过时补一句，
    // 说明为什么「设置写了/没写」都连不上
    if (hints.isEmpty() && recent && DiagnosticsPolicy.serviceCannotTunnel(
            clientMode = diagnostics.clientMode,
            vpnPackage = diagnostics.vpnPackage,
            alwaysOnApp = diagnostics.alwaysOnApp,
            vpnConnected = diagnostics.vpnConnected,
            vpnHasService = diagnostics.vpnHasService,
            // 规则要求断开或空闲时「没连上」都不算故障；外层 recent 已保证近期确有失败
            expectsOn = DiagnosticsPolicy.expectedVpn(diagnostics.activeRule) ==
                DiagnosticsPolicy.ExpectedVpn.ON,
            recentFailure = true,
        )
    ) {
        hints += if (diagnostics.alwaysOnApp.isNullOrEmpty()) {
            // 被记过启动方式时模块不写常驻设置，所以这里不能说「常驻 VPN 已指向客户端」
            L("这个客户端被记成 VpnService 方式，模块只会直接启动它的服务（不写常驻设置），隧道一直没建立。到「客户端适配」测一次外部控制，成功后会自动改用这种方式")
        } else {
            L("系统常驻 VPN 已经指向客户端，隧道却一直没建立。这个客户端可能只认自己的启动广播，到「客户端适配」测一次外部控制")
        }
    }
    return CheckItem(
        L("最近失败"),
        if (recent) CheckStatus.WARN else CheckStatus.OK,
        buildString {
            append(base)
            if (!recent) append(L("，是较早前的记录，仅供参考"))
            hints.forEach { append("\n").append(it) }
        },
        when {
            // 归因里说了「换启动方式」，按钮就把它送到那儿
            recent && diagnostics.lastFailureCause == "NO_TUNNEL" &&
                diagnostics.clientMode == "service" -> CheckAction.OpenClientAdapter
            // 被系统挡住的，下一步是去应用信息放开自启动 / 后台限制
            recent && diagnostics.lastFailureCause in SELF_START_CAUSES ->
                CheckAction.OpenAppDetails(diagnostics.lastFailurePackage)
            recent && hints.isNotEmpty() -> CheckAction.OpenClientAdapter
            recent -> CheckAction.OpenLog
            else -> null
        },
    )
}

/** 这两类失败的解法和「自启动 / 后台活动」有关，按钮直接送到应用信息页 */
internal val SELF_START_CAUSES = setOf("REJECTED", "PROCESS_GONE", "NOT_READY")

internal fun configCheck(config: Config): CheckItem {
    val empty = config.targets.isEmpty() &&
        config.offTargets.isEmpty() &&
        config.wifiOn.isEmpty() &&
        config.wifiOff.isEmpty()
    return if (empty) {
        CheckItem(L("触发条件"), CheckStatus.WARN, L("还没有配置任何目标应用或 Wi-Fi 规则"))
    } else {
        CheckItem(
            L("触发条件"),
            CheckStatus.OK,
            Lf(
                "目标 %s 个 · 打开即关闭 %s 个 · Wi-Fi 开 %s 个 / 关 %s 个",
                config.targets.size,
                config.offTargets.size,
                config.wifiOn.size,
                config.wifiOff.size,
            ),
        )
    }
}

/**
 * system_server 里各类 hook 有没有真的挂上。
 *
 * 「模块已激活」只代表 LSPosed 加载了模块，某些 ROM 上关键方法找不到时，
 * 模块会静默失效——自动开关完全不工作，但心跳和版本都正常。以前只能翻日志里
 * 那一行汇总，现在按重要性分级直接摆在自检里。
 */
internal fun hookCheck(diagnostics: Diagnostics): CheckItem {
    val title = L("Hook 挂载")
    if (diagnostics.hooks == null) {
        return CheckItem(
            title,
            CheckStatus.UNKNOWN,
            L("模块还没上报 hook 挂载结果。升级过版本的话，重启手机后才有新数据"),
            CheckAction.OpenLog,
        )
    }
    if (!DiagnosticsPolicy.hookSnapshotUsable(
            diagnostics.hookSnapshotVersion,
            BuildConfig.VERSION_CODE,
        )
    ) {
        return CheckItem(
            title,
            CheckStatus.UNKNOWN,
            Lf(
                "这份 hook 快照来自旧版本模块（v%s），App 是 v%s。重启手机后重新检测",
                diagnostics.hookSnapshotVersion,
                BuildConfig.VERSION_CODE,
            ),
            CheckAction.OpenLog,
        )
    }
    val report = hookReport(diagnostics.hooks)
    val sep = L("、")
    val missing = report.missingCritical.map { L(it) }.joinToString(sep)
    val degraded = report.degraded.map { L(it) }.joinToString(sep)
    return when (report.health) {
        HookHealth.BROKEN -> CheckItem(
            title,
            CheckStatus.FAIL,
            Lf(
                "关键 hook 一个都没挂上：%s。模块收不到应用切换或进程退出，自动开关不会工作。确认 LSPosed 作用域只勾「系统框架」，并重启手机",
                missing,
            ),
            CheckAction.OpenLsposed,
        )
        HookHealth.DEGRADED -> CheckItem(
            title,
            CheckStatus.WARN,
            Lf(
                "%s没挂上。这个功能会降级：比如划掉任务后要等进程被系统回收才断开 VPN。%s",
                degraded,
                cosmeticHint(report.cosmetic),
            ),
            CheckAction.OpenLog,
        )
        HookHealth.OK -> CheckItem(
            title,
            CheckStatus.OK,
            Lf(
                "前台检测、进程死亡、划掉任务等核心 hook 均已挂载。%s",
                cosmeticHint(report.cosmetic),
            ),
        )
        HookHealth.UNKNOWN -> CheckItem(
            title,
            CheckStatus.UNKNOWN,
            L("没有可用的 hook 挂载数据，重启手机后重新检测"),
            CheckAction.OpenLog,
        )
    }
}

internal fun cosmeticHint(cosmetic: List<String>): String =
    if (cosmetic.isEmpty()) ""
    else Lf(" 可选：%s未挂载，不影响自动开关。", cosmetic.map { L(it) }.joinToString(L("、")))

/**
 * 模块现在用的配置是从哪来的。
 *
 * 开机早期 App 进程起不来、只能读上次的镜像是正常的；但如果一直退不回
 * provider，用户刚改的设置就没同步到 system_server，得提示他打开一次本应用。
 */
internal fun configSourceCheck(diagnostics: Diagnostics, now: Long): CheckItem {
    val title = L("配置来源")
    return when (
        DiagnosticsPolicy.configSourceStatus(
            diagnostics.configSource,
            diagnostics.configMirrorAt,
            now,
        )
    ) {
        DiagnosticsPolicy.ConfigSourceState.FRESH -> CheckItem(
            title,
            CheckStatus.OK,
            L("实时读取模块 App 的配置，改动立即生效"),
        )
        DiagnosticsPolicy.ConfigSourceState.MIRROR_RECENT -> CheckItem(
            title,
            CheckStatus.OK,
            Lf(
                "模块 App 进程暂时没起来，正在用 %s写下的配置镜像。开机初期属正常，打开一次本应用即可切回实时读取",
                ago(diagnostics.configMirrorAt, now),
            ),
        )
        DiagnosticsPolicy.ConfigSourceState.MIRROR_STALE -> CheckItem(
            title,
            CheckStatus.WARN,
            Lf(
                "已经连续使用 %s写下的配置镜像，模块 App 进程一直起不来，这期间改的设置可能没生效。打开一次本应用，或检查它的自启动 / 后台运行限制",
                ago(diagnostics.configMirrorAt, now),
            ),
        )
        DiagnosticsPolicy.ConfigSourceState.MISSING -> CheckItem(
            title,
            CheckStatus.FAIL,
            L("模块读不到配置（连镜像也没有），自动开关不会工作。打开一次本应用"),
        )
        DiagnosticsPolicy.ConfigSourceState.UNKNOWN -> CheckItem(
            title,
            CheckStatus.UNKNOWN,
            L("模块还没上报配置来源；升级过版本的话，重启手机后生效"),
        )
    }
}

internal fun failureLabel(diagnostics: Diagnostics): String {
    if (diagnostics.lastFailureAt <= 0L) return L("无")
    val stage = when (diagnostics.lastFailureStage) {
        "enable" -> L("拉起 VPN 失败")
        "stop" -> L("关闭 VPN 未成功")
        "forceStop" -> L("强制停止失败")
        else -> diagnostics.lastFailureStage.ifEmpty { L("未知阶段") }
    }
    val pkg = diagnostics.lastFailurePackage
    val streak = if (diagnostics.lastFailureStreak > 0) {
        Lf(" · 连续 %s 次", diagnostics.lastFailureStreak)
    } else {
        ""
    }
    return if (pkg.isNotEmpty()) "$stage · $pkg$streak" else "$stage$streak"
}

internal fun moduleStateLabel(state: DiagnosticsPolicy.ModuleState): String = when (state) {
    DiagnosticsPolicy.ModuleState.CURRENT -> L("当前版本运行中")
    DiagnosticsPolicy.ModuleState.OLD_CODE -> L("system_server 仍是旧代码")
    DiagnosticsPolicy.ModuleState.STALE -> L("心跳已过期")
    DiagnosticsPolicy.ModuleState.NEVER -> L("从未注入")
}

internal fun ruleLabel(rule: String): String = when (rule) {
    "disabled" -> L("模块未生效")
    "paused" -> L("自动联动已暂停")
    "wifiOff" -> L("Wi-Fi 关闭规则")
    "wifiOn" -> L("Wi-Fi 开启规则")
    "scheduleOn" -> L("全局时段开启窗口")
    "scheduleOff" -> L("不在全局时段窗口")
    "batteryLow" -> L("低电量保护")
    "chargeOnly" -> L("未在充电")
    "groupSchedule" -> L("规则组时段")
    "offTarget" -> L("打开即关闭")
    "networkDisabled" -> L("网络类型已禁用")
    "userOff" -> L("手动关闭后等待重开")
    "target" -> L("目标应用在前台")
    "idle" -> L("空闲")
    else -> L("未上报")
}

/**
 * SSID 的三种状态分开写，否则「没连 Wi-Fi」和「读不到名字」看起来一模一样。
 *
 * 名字默认遮成 `Ho***Fi(8)`：这份报告的主要用途是贴进 issue，而 SSID 常常带着
 * 姓名、房号、公司名。设置里可以改成显示完整名称。
 */
internal fun ssidLabel(d: Diagnostics, config: Config): String = when {
    d.currentSsid.isNotEmpty() ->
        com.vpnautoswitch.module.system.SsidMask.of(d.currentSsid, config.fullSsid)
    d.ssidState == "masked" -> L("读取失败（系统可能已脱敏）")
    d.ssidState == "off" -> L("未连接 Wi-Fi")
    else -> L("未上报")
}

internal fun yesNo(value: Boolean?): String = when (value) {
    true -> L("是")
    false -> L("否")
    null -> L("未知")
}

internal fun ago(at: Long, now: Long): String {
    if (at <= 0L) return L("从未")
    val delta = (now - at).coerceAtLeast(0L)
    val minutes = TimeUnit.MILLISECONDS.toMinutes(delta)
    val hours = TimeUnit.MINUTES.toHours(minutes)
    val days = TimeUnit.HOURS.toDays(hours)
    return when {
        delta < 60_000L -> Lf("%s 秒前", delta / 1000)
        minutes < 60 -> Lf("%s 分钟前", minutes)
        hours < 24 -> Lf("%s 小时前", hours)
        else -> Lf("%s 天前", days)
    }
}
