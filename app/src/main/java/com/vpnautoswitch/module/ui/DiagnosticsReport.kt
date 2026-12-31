package com.vpnautoswitch.module.ui

import android.os.Build
import com.vpnautoswitch.module.BuildConfig
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.system.DeviceInfo
import com.vpnautoswitch.module.system.HookHealth
import com.vpnautoswitch.module.system.LogPolicy
import com.vpnautoswitch.module.system.SchedulePolicy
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

    /** 打开系统的电池优化白名单列表 */
    data object OpenBatteryOptimization : CheckAction()

    /** 打开某个应用的通知设置页 */
    data class OpenNotificationSettings(val pkg: String) : CheckAction()
}

internal data class CheckItem(
    val title: String,
    val status: CheckStatus,
    val detail: String,
    val action: CheckAction? = null,
)

internal object DiagnosticsReport {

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
        checks += appAliveCheck(diagnostics, config, now)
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
            if (diagnostics.paused) {
                val resumeAt = diagnostics.pausedUntil
                if (resumeAt > now) {
                    appendLine(
                        Lf(
                            "自动联动已暂停（%s 恢复）",
                            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(resumeAt)),
                        )
                    )
                } else {
                    appendLine(L("自动联动已暂停"))
                }
            }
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
                    val sched = if (!rule.scheduleEnabled) {
                        ""
                    } else {
                        Lf(
                            " · 时段 %s–%s（%s）",
                            SchedulePolicy.format(rule.scheduleStart),
                            SchedulePolicy.format(rule.scheduleEnd),
                            scheduleDaysText(rule.scheduleDays),
                        )
                    }
                    appendLine(
                        Lf(
                            "规则组「%s」：%s · %s 个应用%s%s%s",
                            rule.displayName(),
                            rule.vpnPackage,
                            rule.targets.size,
                            wifi,
                            off,
                            sched,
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
     * 完整诊断包：全量日志报告 + 脱敏配置。
     *
     * 贴 issue 时用户往往只贴报告，维护者还得再要一次配置。这里把两份并进一个文本，
     * 配置走 [Config.redactedForMirror]（去掉外部口令摘要与通知密钥），可以整体分享。
     */
    fun buildBundle(
        diagnostics: Diagnostics,
        config: Config,
    ): String = buildString {
        append(buildText(diagnostics, config, fullLog = true))
        appendLine()
        appendLine()
        appendLine(L("脱敏配置（Wi-Fi 名称已遮罩，不含外部口令摘要与通知密钥）："))
        append(config.redactedForShare().toJson())
    }
}
