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

internal enum class CheckStatus { OK, WARN, FAIL, UNKNOWN }

/**
 * 一条检查项后面能点的动作。
 *
 * 诊断以前只会「说」，用户读完还得自己找设置在哪。能点一步到位的，就不要写成
 * 「请到设置里……」——这类文案在这个 App 里已经堆得太多了。
 */
internal sealed class CheckAction {
    /** 跳到系统「设置 → VPN」 */
    data object OpenVpnSettings : CheckAction()

    /** 打开客户端的系统应用详情页（自启动、电池优化都在里面） */
    data class OpenAppDetails(val pkg: String) : CheckAction()

    /** 打开本机的 LSPosed 管理器 */
    data object OpenLsposed : CheckAction()

    /** 打开「客户端适配」，测一次启动方式 */
    data object OpenClientAdapter : CheckAction()

    /** 滚到下面的运行日志 */
    data object OpenLog : CheckAction()
}

internal data class CheckItem(
    val title: String,
    val status: CheckStatus,
    val detail: String,
    val action: CheckAction? = null,
)

internal object DiagnosticsReport {

    /** 开启超过这么久就认为偏慢，在诊断里标黄 */
    private const val SLOW_ON_MS = 5_000L

    /** 通知内容超过这么久没更新，就认为链路可能断了 */
    private const val NOTIFY_STALE_MS = 30 * 60_000L

    fun buildChecks(diagnostics: Diagnostics, config: Config): List<CheckItem> {
        val now = System.currentTimeMillis()
        val checks = mutableListOf<CheckItem>()

        checks += when (diagnostics.moduleState) {
            DiagnosticsPolicy.ModuleState.CURRENT -> CheckItem(
                L("模块运行"),
                CheckStatus.OK,
                Lf(
                    "心跳 %s，模块版本 v%s 与 App 一致",
                    ago(diagnostics.heartbeat, now),
                    diagnostics.moduleVersion,
                ),
            )
            DiagnosticsPolicy.ModuleState.OLD_CODE -> CheckItem(
                L("模块运行"),
                CheckStatus.WARN,
                Lf(
                    "App 是 v%s，system_server 仍加载 v%s。重启手机后新代码才会生效",
                    BuildConfig.VERSION_CODE,
                    diagnostics.moduleVersion,
                ),
                CheckAction.OpenLsposed,
            )
            DiagnosticsPolicy.ModuleState.STALE -> CheckItem(
                L("模块运行"),
                CheckStatus.FAIL,
                Lf(
                    "上次心跳在 %s，超过 90 秒没有新心跳。检查 LSPosed 是否启用模块、作用域是否只有「系统框架」",
                    ago(diagnostics.heartbeat, now),
                ),
                CheckAction.OpenLsposed,
            )
            DiagnosticsPolicy.ModuleState.NEVER -> CheckItem(
                L("模块运行"),
                CheckStatus.FAIL,
                L("从未收到心跳。请在 LSPosed 中启用模块，作用域只勾「系统框架」，然后重启手机"),
                CheckAction.OpenLsposed,
            )
        }

        checks += CheckItem(
            L("LSPosed 作用域"),
            if (diagnostics.moduleState == DiagnosticsPolicy.ModuleState.CURRENT) {
                CheckStatus.OK
            } else {
                CheckStatus.UNKNOWN
            },
            L("只能通过系统框架心跳推断；请在 LSPosed 里确认本模块只勾选了「系统框架」"),
            CheckAction.OpenLsposed,
        )

        checks += vpnClientCheck(diagnostics)

        checks += CheckItem(
            L("当前网络与规则"),
            when {
                diagnostics.activeRule.isEmpty() -> CheckStatus.UNKNOWN
                diagnostics.ruleUpdatedAt > 0 &&
                    now - diagnostics.ruleUpdatedAt > DiagnosticsPolicy.HEARTBEAT_FRESH_MS ->
                    CheckStatus.WARN
                else -> CheckStatus.OK
            },
            buildString {
                append(diagnostics.network)
                append(" · ").append(ssidLabel(diagnostics, config))
                if (diagnostics.ssidState == "masked") {
                    append("\n").append(L("读到的是占位值：系统对 SSID 做了脱敏，「指定 Wi-Fi」规则可能匹配不上"))
                }
                if (diagnostics.ruleDetail.isNotEmpty()) {
                    append("\n").append(
                        Lf(
                            "当前：%s，%s",
                            ruleLabel(diagnostics.activeRule),
                            diagText(diagnostics.ruleDetail),
                        )
                    )
                } else {
                    append("\n").append(L("模块还没有上报当前规则"))
                }
            },
        )

        checks += vpnTunnelCheck(diagnostics)
        checks += timingCheck(diagnostics, now)

        val needsAlwaysOn = diagnostics.activeRule == "target" || diagnostics.activeRule == "wifiOn"
        val alwaysOnAbsent = diagnostics.alwaysOnApp.isNullOrEmpty()
        // 空着不等于坏事：外部控制方式不写这项，隧道已经连着时也用不上
        val alwaysOnExcused = alwaysOnAbsent && DiagnosticsPolicy.alwaysOnNotNeeded(
            clientMode = diagnostics.clientMode,
            vpnConnected = diagnostics.vpnConnected,
            activeRule = diagnostics.activeRule,
            takenByModule = diagnostics.takenByModule,
            needsAlwaysOn = needsAlwaysOn,
        )
        checks += CheckItem(
            L("始终开启的 VPN"),
            when {
                alwaysOnExcused -> CheckStatus.OK
                // 规则还没上报（空）时仍留 UNKNOWN，不能替模块许诺
                alwaysOnAbsent -> CheckStatus.UNKNOWN
                needsAlwaysOn && diagnostics.alwaysOnApp != config.vpnPackage -> CheckStatus.WARN
                else -> CheckStatus.OK
            },
            buildString {
                append(Lf("系统当前指向：%s", diagnostics.alwaysOnApp?.takeIf { it.isNotEmpty() } ?: L("未设置")))
                if (alwaysOnAbsent) {
                    when {
                        diagnostics.clientMode == "activity" ->
                            append("\n").append(L("启动方式是外部控制，模块不写系统常驻设置，属于正常状态"))
                        diagnostics.vpnConnected && needsAlwaysOn ->
                            append("\n").append(L("隧道已经建立，常驻设置没写入不影响当前连接"))
                        diagnostics.activeRule.isNotEmpty() &&
                            !diagnostics.takenByModule && !needsAlwaysOn ->
                            append("\n").append(L("模块未接管，当前规则也不需要常驻 VPN，属于正常状态"))
                    }
                }
                if (needsAlwaysOn && diagnostics.alwaysOnApp != config.vpnPackage && !alwaysOnExcused) {
                    append("\n").append(
                        Lf("规则要求开启 VPN，但设置尚未指向 %s，可能正在切换", config.vpnPackage)
                    )
                }
            },
            // 设置没指向客户端时，下一步就是去系统设置里改它
            if (needsAlwaysOn && !alwaysOnAbsent && diagnostics.alwaysOnApp != config.vpnPackage) {
                CheckAction.OpenVpnSettings
            } else {
                null
            },
        )

        checks += hookCheck(diagnostics)
        checks += configSourceCheck(diagnostics, now)
        checks += failureCheck(diagnostics, now)
        checks += notificationCheck(config, diagnostics, now)
        checks += configCheck(config)

        return checks
    }

    /**
     * 生成可粘贴的纯文本报告。
     *
     * [fullLog] 为 true 时带全部日志（日志本身最多 500 行），用于「一键复制」；
     * 自检弹窗里的复制仍然只带最近 60 行，够说明问题又不至于太长。
     */
    fun buildText(
        diagnostics: Diagnostics,
        config: Config,
        fullLog: Boolean = false,
    ): String {
        val now = System.currentTimeMillis()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
        // 拿不到快照、或者快照是升级前的旧数据时，宁可不判 hook，也不给错的结论
        val hookHealth = diagnostics.hooks
            ?.takeIf {
                DiagnosticsPolicy.hookSnapshotUsable(
                    diagnostics.hookSnapshotVersion,
                    BuildConfig.VERSION_CODE,
                )
            }
            ?.let { hookReport(it).health }
        return buildString {
            appendLine(L("VpnAutoSwitch 状态报告"))
            appendLine(Lf("生成：%s", fmt.format(Date(now))))
            appendLine(
                Lf(
                    "结论：%s",
                    DiagnosticsPolicy.conclusion(
                        DiagnosticsPolicy.VerdictInput(
                            moduleState = diagnostics.moduleState,
                            hookHealth = hookHealth,
                            vpnInstalled = diagnostics.vpnInstalled,
                            vpnHasService = diagnostics.vpnHasService,
                            vpnConnected = diagnostics.vpnConnected,
                            alwaysOnApp = diagnostics.alwaysOnApp,
                            vpnPackage = config.vpnPackage,
                            failureStreak = diagnostics.lastFailureStreak,
                            paused = diagnostics.paused,
                            failureStage = diagnostics.lastFailureStage,
                            failureAgeMs = if (diagnostics.lastFailureAt > 0L) {
                                (now - diagnostics.lastFailureAt).coerceAtLeast(0L)
                            } else {
                                Long.MAX_VALUE
                            },
                            // 规则要求断开时，「没连上」本来就是对的，不能算异常；
                            // 规则空闲时单独给「当前不需要连」的结论，别说是规则要求开启
                            expectsOn = DiagnosticsPolicy.expectedVpn(diagnostics.activeRule) !=
                                DiagnosticsPolicy.ExpectedVpn.OFF,
                            ruleIdle = DiagnosticsPolicy.expectedVpn(diagnostics.activeRule) ==
                                DiagnosticsPolicy.ExpectedVpn.UNKNOWN,
                            clientMode = diagnostics.clientMode,
                        )
                    )
                )
            )
            appendLine(
                Lf(
                    "设备：%s %s · Android %s (API %s)",
                    Build.MANUFACTURER,
                    Build.MODEL,
                    Build.VERSION.RELEASE,
                    Build.VERSION.SDK_INT,
                )
            )
            appendLine(
                Lf(
                    "ROM：%s",
                    Build.DISPLAY + DeviceInfo.romVendor()?.let { " · $it" }.orEmpty(),
                )
            )
            appendLine(Lf("App：%s (%s)", BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
            appendLine(
                Lf(
                    "模块：v%s · %s",
                    diagnostics.moduleVersion,
                    moduleStateLabel(diagnostics.moduleState),
                )
            )
            appendLine(
                Lf(
                    "心跳：%s",
                    if (diagnostics.heartbeat > 0L) {
                        Lf(
                            "%s（%s）",
                            fmt.format(Date(diagnostics.heartbeat)),
                            ago(diagnostics.heartbeat, now),
                        )
                    } else {
                        L("从未")
                    },
                )
            )
            appendLine(Lf("网络：%s · SSID=%s", diagnostics.network, ssidLabel(diagnostics, config)))
            appendLine(Lf("VPN 包：%s", config.vpnPackage.ifEmpty { L("未选择") }))
            // 固定写一行：排查「拉不起来」时第一个要看的就是它，
            // 以前只能从 external-only: restart VPN service 这类日志反推
            appendLine(
                Lf(
                    "启动方式：%s",
                    when (diagnostics.clientMode) {
                        "activity" -> L("外部控制（activity）")
                        "service" -> L("VpnService（service）")
                        else -> L("未记忆，按顺序尝试")
                    }
                )
            )
            appendLine(
                Lf(
                    "安装：%s · 启用：%s · VpnService：%s",
                    yesNo(diagnostics.vpnInstalled),
                    yesNo(diagnostics.vpnEnabled),
                    yesNo(diagnostics.vpnHasService),
                )
            )
            if (diagnostics.readiness.isNotEmpty() && diagnostics.readiness != "READY") {
                appendLine(Lf("客户端状态：%s", readinessLabel(diagnostics.readiness)))
            }
            appendLine(Lf("隧道：%s", if (diagnostics.vpnConnected) L("已连接") else L("未连接")))
            appendLine(
                Lf(
                    "always-on：%s · 接管：%s",
                    diagnostics.alwaysOnApp ?: L("未设置"),
                    if (diagnostics.takenByModule) L("是") else L("否"),
                )
            )
            appendLine(
                Lf(
                    "当前规则：%s · %s",
                    ruleLabel(diagnostics.activeRule),
                    diagText(diagnostics.ruleDetail),
                )
            )
            // 「该开却没开」时先排除「被别的规则挡住」这一种可能，比逐项检查快得多
            if (diagnostics.ruleTrace.isNotEmpty()) {
                appendLine(Lf("判定链：%s", diagText(diagnostics.ruleTrace)))
            }
            // 规则命中却没连上时，这一行比后面十几项检查都先被看到
            if (diagnostics.blocked.isNotBlank()) {
                appendLine(Lf("卡在：%s", diagText(diagnostics.blocked)))
            }
            appendLine(
                Lf(
                    "规则更新时间：%s",
                    if (diagnostics.ruleUpdatedAt > 0) {
                        fmt.format(Date(diagnostics.ruleUpdatedAt))
                    } else {
                        L("未上报")
                    }
                )
            )
            appendLine(Lf("最近失败：%s", failureLabel(diagnostics)))
            appendLine(
                Lf(
                    "最近耗时：开启 %s · 关闭 %s",
                    if (diagnostics.lastOnMs > 0L) formatMs(diagnostics.lastOnMs) else L("未记录"),
                    if (diagnostics.lastOffMs > 0L) formatMs(diagnostics.lastOffMs) else L("未记录"),
                )
            )
            appendLine(
                Lf(
                    "上次关闭：%s",
                    if (diagnostics.lastOffReason.isNotBlank()) {
                        DiagnosticsPolicy.offReasonLabel(diagnostics.lastOffReason)
                    } else {
                        L("未记录")
                    }
                )
            )
            appendLine(
                Lf(
                    "状态通知：%s",
                    when {
                        !config.statusNotification -> L("未启用")
                        !diagnostics.notifyPermission -> L("无通知权限")
                        diagnostics.notifyAt > 0L -> Lf("最近更新 %s", ago(diagnostics.notifyAt, now))
                        else -> L("模块尚未上报")
                    }
                )
            )
            appendLine(
                Lf(
                    "目标应用：%s · 打开即关闭：%s · Wi-Fi 开/关：%s/%s",
                    config.targets.size,
                    config.offTargets.size,
                    config.wifiOn.size,
                    config.wifiOff.size,
                ) +
                    (if (config.wifiOnOnly && config.wifiOn.isNotEmpty()) L(" · 离开即断开") else "") +
                    (if (config.wifiOffResume && config.wifiOff.isNotEmpty()) L(" · 离开即恢复") else ""),
            )
            if (config.rules.isNotEmpty()) {
                // 多组时上面那行只是默认组。用户报「切错了」时，报告里得能看出每个组
                // 各配了哪个客户端、几个应用，不然只能让他自己截图
                config.rules.forEach { rule ->
                    val wifi = if (rule.wifiOn.isEmpty()) "" else Lf(" · Wi-Fi %s 个", rule.wifiOn.size)
                    val off = if (rule.enabled) "" else L(" · 已停用")
                    appendLine(
                        Lf(
                            "规则组「%s」：%s · %s 个应用%s%s",
                            rule.displayName(),
                            rule.vpnPackage,
                            rule.targets.size,
                            wifi,
                            off,
                        )
                    )
                }
            }
            appendLine(
                Lf(
                    "配置来源：%s",
                    when {
                        diagnostics.configSource.isEmpty() -> L("未上报")
                        diagnostics.configSource == "provider" -> L("实时（provider）")
                        diagnostics.configSource == "mirror" ->
                            Lf("镜像（写于 %s）", ago(diagnostics.configMirrorAt, now))
                        else -> diagnostics.configSource
                    }
                )
            )
            appendLine(
                Lf(
                    "Hook：%s",
                    if (diagnostics.hooks == null) {
                        L("未上报")
                    } else {
                        diagnostics.hooks.asMap().entries.joinToString(" ") { "${it.key}=${it.value}" } +
                            Lf("（快照 v%s）", diagnostics.hookSnapshotVersion)
                    }
                )
            )
            appendLine()
            appendLine(L("检查结果："))
            buildChecks(diagnostics, config).forEach {
                appendLine(
                    Lf(
                        "[%s] %s：%s",
                        it.status.name,
                        it.title,
                        it.detail.replace("\n", " / "),
                    )
                )
            }
            appendLine()
            val logLines = diagnostics.log.lines().filter { it.isNotBlank() }
            // 两种模式都走 tailWithHeader：设备指纹始终留在第一行，
            // 否则贴出去的日志看不出是哪个机器
            if (fullLog) {
                appendLine(Lf("完整日志（%s 行，最新在最后）：", logLines.size))
                append(
                    LogPolicy
                        .tailWithHeader(logLines, logLines.size)
                        .joinToString("\n")
                )
            } else {
                appendLine(L("最近日志："))
                append(
                    LogPolicy
                        .tailWithHeader(logLines, 60)
                        .joinToString("\n")
                )
            }
        }
    }

    /**
     * 状态通知这条链路是否通。
     *
     * 模块写内容、App 渲染，任何一环断了通知都不会出现，而且失败时是静默的——
     * 三条判据（权限、有没有上报过、多久没更新）刚好能把三种断点分开。
     */
    private fun notificationCheck(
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

    private fun vpnClientCheck(diagnostics: Diagnostics): CheckItem {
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

    private fun readinessLabel(name: String): String = when (name) {
        "NOT_INSTALLED" -> L("未安装")
        "DISABLED" -> L("被系统禁用")
        "NO_VPN_SERVICE" -> L("没有声明 VpnService")
        "STOPPED" -> L("被强停过（模块会在启动前自动清掉）")
        "SUSPENDED" -> L("被系统冻结")
        "UNKNOWN" -> L("状态未知")
        else -> name
    }

    private fun vpnTunnelCheck(diagnostics: Diagnostics): CheckItem {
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
    private fun timingCheck(diagnostics: Diagnostics, now: Long): CheckItem {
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

    private fun formatMs(ms: Long): String =
        if (ms < 1_000L) Lf("%s 毫秒", ms) else Lf("%.1f 秒", ms / 1000.0)

    private fun failureCheck(diagnostics: Diagnostics, now: Long): CheckItem {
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
    private val SELF_START_CAUSES = setOf("REJECTED", "PROCESS_GONE", "NOT_READY")

    private fun configCheck(config: Config): CheckItem {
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
    private fun hookCheck(diagnostics: Diagnostics): CheckItem {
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

    private fun cosmeticHint(cosmetic: List<String>): String =
        if (cosmetic.isEmpty()) ""
        else Lf(" 可选：%s未挂载，不影响自动开关。", cosmetic.map { L(it) }.joinToString(L("、")))

    /**
     * 模块现在用的配置是从哪来的。
     *
     * 开机早期 App 进程起不来、只能读上次的镜像是正常的；但如果一直退不回
     * provider，用户刚改的设置就没同步到 system_server，得提示他打开一次本应用。
     */
    private fun configSourceCheck(diagnostics: Diagnostics, now: Long): CheckItem {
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

    private fun failureLabel(diagnostics: Diagnostics): String {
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

    private fun moduleStateLabel(state: DiagnosticsPolicy.ModuleState): String = when (state) {
        DiagnosticsPolicy.ModuleState.CURRENT -> L("当前版本运行中")
        DiagnosticsPolicy.ModuleState.OLD_CODE -> L("system_server 仍是旧代码")
        DiagnosticsPolicy.ModuleState.STALE -> L("心跳已过期")
        DiagnosticsPolicy.ModuleState.NEVER -> L("从未注入")
    }

    private fun ruleLabel(rule: String): String = when (rule) {
        "disabled" -> L("模块未生效")
        "paused" -> L("磁贴已暂停")
        "wifiOff" -> L("Wi-Fi 关闭规则")
        "wifiOn" -> L("Wi-Fi 开启规则")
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
    private fun ssidLabel(d: Diagnostics, config: Config): String = when {
        d.currentSsid.isNotEmpty() ->
            com.vpnautoswitch.module.system.SsidMask.of(d.currentSsid, config.fullSsid)
        d.ssidState == "masked" -> L("读取失败（系统可能已脱敏）")
        d.ssidState == "off" -> L("未连接 Wi-Fi")
        else -> L("未上报")
    }

    private fun yesNo(value: Boolean?): String = when (value) {
        true -> L("是")
        false -> L("否")
        null -> L("未知")
    }

    private fun ago(at: Long, now: Long): String {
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
}
