package com.vpnautoswitch.module.ui

import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vpnautoswitch.module.BuildConfig
import com.vpnautoswitch.module.ui.hyper.BarBackdropContent
import com.vpnautoswitch.module.ui.hyper.BarBlurHost
import com.vpnautoswitch.module.ui.hyper.IslandTopBar
import com.vpnautoswitch.module.ui.hyper.LiquidGlassNavigationBar
import com.vpnautoswitch.module.ui.hyper.LiquidGlassNavigationItem
import com.vpnautoswitch.module.ui.hyper.Md3TopBar
import com.vpnautoswitch.module.ui.hyper.PageList
import com.vpnautoswitch.module.ui.hyper.SectionTitle
import com.vpnautoswitch.module.ui.hyper.SettingsActionWithArrow
import com.vpnautoswitch.module.ui.hyper.SettingsSwitch
import com.vpnautoswitch.module.ui.hyper.StandardNavigationBar
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Carrier
import top.yukonga.miuix.kmp.icon.extended.GridView
import top.yukonga.miuix.kmp.icon.extended.Hide
import top.yukonga.miuix.kmp.icon.extended.Home
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Link
import top.yukonga.miuix.kmp.icon.extended.Pin
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.icon.extended.Share
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.theme.MiuixTheme

// 页面骨架与首页：分页容器、顶栏、首页概览卡片
private const val PAGE_COUNT = 4

private val PAGE_TITLES = listOf(L("首页"), L("应用"), L("设置"), L("关于"))

@Composable
fun MainScreen(state: AppState) {
    val context = LocalContext.current
    val requestNotifyPermission = rememberNotificationPermissionRequester(context)
    val view = LocalView.current
    // Material 3 风格：配色由 App 换成 M3 调色板，这里负责把「玻璃」关掉、
    // 顶栏底栏换成扁平样式，两套风格的差别才看得出来
    val md3 = isMd3()
    val haptic = {
        if (state.config.hapticFeedback) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }
    var showLog by remember { mutableStateOf(false) }
    /** 每次自检弹窗点「看全部日志」就加一，日志区靠它决定要不要滚进视野 */
    var openLogSignal by remember { mutableIntStateOf(0) }
    var showClientAdapter by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var settingsQuery by remember { mutableStateOf("") }
    var appQuery by remember { mutableStateOf("") }
    /** 批量选择：null 表示未进入选择模式，否则是当前勾中的包名 */
    var targetSelection by remember { mutableStateOf<Set<String>?>(null) }
    var offSelection by remember { mutableStateOf<Set<String>?>(null) }
    val settingsMatches = remember(settingsQuery) { SettingsSearch.matchedTitles(settingsQuery) }
    /** null=未打开；"on"=编辑「开 VPN」列表；"off"=编辑「关 VPN」列表 */
    var ssidMode by remember { mutableStateOf<String?>(null) }
    var showSchedule by remember { mutableStateOf(false) }
    var showBattery by remember { mutableStateOf(false) }
    var showExternal by remember { mutableStateOf(false) }
    var showProbe by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { state.loadApps() }
    LaunchedEffect(refreshing) {
        if (refreshing) {
            delay(650)
            state.refreshDiagnostics()
            refreshing = false
        }
    }

    val initialMainPage = remember { state.takeMainPage() }
    val pagerState = rememberPagerState(initialPage = initialMainPage, pageCount = { PAGE_COUNT })
    val scope = rememberCoroutineScope()
    val listStates = remember { List(PAGE_COUNT) { LazyListState() } }

    val goTo: (Int) -> Unit = { page ->
        scope.launch {
            if (state.config.pageAnimation) {
                pagerState.animateScrollToPage(page)
            } else {
                pagerState.scrollToPage(page)
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val ok = state.exportConfig(uri)
            Toast.makeText(context, if (ok) L("配置已导出") else L("导出失败"), Toast.LENGTH_SHORT).show()
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val ok = state.importConfig(uri)
            Toast.makeText(
                context,
                if (ok) L("配置已导入") else L("导入失败：不是有效的配置文件"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val scrollBehavior = MiuixScrollBehavior()
    val navItems = listOf(
        LiquidGlassNavigationItem(MiuixIcons.Home, L("首页")),
        LiquidGlassNavigationItem(MiuixIcons.GridView, L("应用")),
        LiquidGlassNavigationItem(MiuixIcons.Settings, L("设置")),
        LiquidGlassNavigationItem(MiuixIcons.Info, L("关于")),
    )

    // 悬浮底栏由当前风格自己的开关决定：M3 也能开。开了就需要模糊与液态玻璃，
    // 贴底时则把这两样关掉，省下每帧的截屏开销。
    val floatingBar = floatingBarOf(state.config, md3)
    val needGlass = !md3 || floatingBar

    BarBlurHost(
        enabled = needGlass,
        captureForEffects = needGlass,
        liquidGlassEnabled = needGlass,
    ) {
        Scaffold(
            containerColor = MiuixTheme.colorScheme.surface,
            topBar = {
                // 关于页在 HyperOS 下是整屏渐变 hero，不显示大标题栏；
                // M3 没有光晕，就是一页普通内容，跟着其它页一起带顶栏
                if (md3 || pagerState.currentPage != 3) {
                    if (md3) {
                        // M3 的小标题栏：贴顶、纯色，不再是一颗悬浮胶囊
                        Md3TopBar(
                            title = PAGE_TITLES[pagerState.currentPage],
                            scrollBehavior = scrollBehavior,
                        )
                    } else {
                        IslandTopBar(
                            title = PAGE_TITLES[pagerState.currentPage],
                            scrollBehavior = scrollBehavior,
                        )
                    }
                }
            },
            bottomBar = {
                // 两种风格共用同一套判断：开悬浮就用玻璃底栏，关掉就贴底。
                // M3 的默认值在配置里是「关」，所以刚切过去仍是贴底，不会突然浮起来。
                if (floatingBar) {
                    LiquidGlassNavigationBar(
                        selectedTabIndex = { pagerState.currentPage },
                        onTabSelected = {
                            haptic()
                            goTo(it)
                        },
                        items = navItems,
                    )
                } else {
                    StandardNavigationBar(
                        selectedTabIndex = { pagerState.currentPage },
                        onTabSelected = {
                            haptic()
                            goTo(it)
                        },
                        items = navItems,
                    )
                }
            },
        ) { outer ->
            BarBackdropContent(modifier = Modifier.fillMaxSize()) {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                    userScrollEnabled = state.config.swipePaging,
                    key = { it },
                ) { page ->
                    val bottomInset = outer.calculateBottomPadding()
                    when (page) {
                        0 -> PageList(
                            scrollBehavior = scrollBehavior,
                            padding = outer,
                            bottomInset = bottomInset,
                            isRefreshing = refreshing,
                            onRefresh = { refreshing = true },
                        ) {
                            overviewItems(
                                state = state,
                                onOpenApps = { goTo(1) },
                                onOpenClientAdapter = { showClientAdapter = true },
                                onOpenLsposed = {
                                    if (!state.openLsposed()) {
                                        Toast.makeText(
                                            context,
                                            L("打不开框架管理器（LSPosed / Vector），可能没安装或已被冻结"),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                            )
                        }

                        1 -> PageList(
                            scrollBehavior = scrollBehavior,
                            padding = outer,
                            bottomInset = bottomInset,
                        ) {
                            appsItems(
                                state = state,
                                query = appQuery,
                                onQueryChange = { appQuery = it },
                                targetSelection = targetSelection,
                                onTargetSelectionChange = { targetSelection = it },
                                offSelection = offSelection,
                                onOffSelectionChange = { offSelection = it },
                            )
                        }

                        2 -> PageList(
                            scrollBehavior = scrollBehavior,
                            padding = outer,
                            bottomInset = bottomInset,
                        ) {
                            settingsItems(
                                state = state,
                                showLog = showLog,
                                openLogSignal = openLogSignal,
                                query = settingsQuery,
                                onQueryChange = { settingsQuery = it },
                                visibleSections = settingsMatches,
                                onToggleLog = {
                                    showLog = !showLog
                                    if (showLog) state.refreshDiagnostics()
                                },
                                onOpenLog = {
                                    showLog = true
                                    state.refreshDiagnostics()
                                    // 已经在展开状态时也要让它滚过去，所以用计数而不是布尔
                                    openLogSignal++
                                },
                                onRefresh = { state.refreshDiagnostics() },
                                onExport = { exportLauncher.launch("vpnautoswitch-config.json") },
                                onImport = {
                                    importLauncher.launch(
                                        arrayOf("application/json", "text/plain", "*/*")
                                    )
                                },
                                onEditSsid = { ssidMode = it },
                                onEditSchedule = { showSchedule = true },
                                onEditBattery = { showBattery = true },
                                onEditExternal = { showExternal = true },
                                onProbe = { showProbe = true },
                                context = context,
                                requestNotifyPermission = requestNotifyPermission,
                            )
                        }

                        else -> AboutPage(
                            state = state,
                            bottomInset = bottomInset,
                            topInset = outer.calculateTopPadding(),
                            haptic = haptic,
                        )
                    }
                }
            }
        }
    }

    ssidMode?.let { mode ->
        SsidRuleDialog(mode = mode, state = state, onDismiss = { ssidMode = null })
    }
    if (showSchedule) {
        ScheduleDialog(state) { showSchedule = false }
    }
    if (showBattery) {
        BatteryDialog(state) { showBattery = false }
    }
    if (showExternal) {
        ExternalControlDialog(state) { showExternal = false }
    }
    if (showProbe) {
        ProbeDialog(state) { showProbe = false }
    }
    if (showClientAdapter) {
        ClientAdapterDialog(state) { showClientAdapter = false }
    }
}

// ---------------------------------------------------------------- 设置

private fun LazyListScope.overviewItems(
    state: AppState,
    onOpenApps: () -> Unit,
    onOpenClientAdapter: () -> Unit,
    onOpenLsposed: () -> Unit,
) {
    item { HeroStatusCard(state) }

    // 装完到第一次连上之间有四道坎：重启、选客户端、给触发条件、手动授权一次。
    // 这四件事以前散在四处提示里，用户得自己拼；现在合成一张清单，做完就消失。
    // 只配了规则组、没配默认组也是配好了，所以这几项要把组算进去，否则清单永远差一步
    val anyClient = state.config.vpnPackage.ifEmpty {
        state.config.rules.firstOrNull { it.enabled && it.vpnPackage.isNotEmpty() }
            ?.vpnPackage.orEmpty()
    }
    val guide = FirstRunGuide.steps(
        moduleState = state.diagnostics.moduleState,
        vpnPackage = anyClient,
        targets = state.config.targets.size + state.config.rules.sumOf { it.targets.size },
        wifiRules = state.config.wifiOn.size + state.config.wifiOff.size +
            state.config.rules.count { it.wifiOn.isNotEmpty() },
        everConnected = state.diagnostics.everConnected,
    )
    if (!FirstRunGuide.isComplete(guide)) {
        item {
            FirstRunCard(
                steps = guide,
                onOpenLsposed = onOpenLsposed,
                onOpenApps = onOpenApps,
            )
        }
    }

    item {
        SectionTitle(L("快捷开关"))
        AppCard(modifier = Modifier.fillMaxWidth()) {
            SettingsSwitch(
                title = L("启用模块"),
                summary = L("关闭后不再自动操作 VPN"),
                icon = MiuixIcons.Tune,
                checked = state.config.enabled,
                onCheckedChange = { state.save(state.config.copy(enabled = it)) },
            )
            SettingsSwitch(
                title = L("Wi-Fi 网络下生效"),
                summary = L("连接 Wi-Fi 时才自动开关 VPN"),
                icon = MiuixIcons.Share,
                checked = state.config.allowWifi,
                onCheckedChange = { state.save(state.config.copy(allowWifi = it)) },
            )
            SettingsSwitch(
                title = L("移动数据网络下生效"),
                summary = L("使用移动数据时才自动开关 VPN"),
                icon = MiuixIcons.Carrier,
                checked = state.config.allowMobile,
                onCheckedChange = { state.save(state.config.copy(allowMobile = it)) },
            )
        }
    }

    item {
        SectionTitle(L("联动"))
        AppCard(modifier = Modifier.fillMaxWidth()) {
            SettingsActionWithArrow(
                title = L("目标应用"),
                icon = MiuixIcons.GridView,
                summary = if (state.config.targets.isEmpty()) {
                    L("未选择 · 打开这些应用时自动连接 VPN")
                } else {
                    Lf("已选 %s 个 · %s", state.config.targets.size, state.config.targets.take(3).map { state.labelOf(it) }.joinToString("、")) +
                        if (state.config.targets.size > 3) L(" 等") else ""
                },
                onClick = onOpenApps,
            )
            SettingsActionWithArrow(
                title = L("打开时关闭 VPN"),
                icon = MiuixIcons.Hide,
                summary = if (state.config.offTargets.isEmpty()) {
                    L("未选择 · 打开这些应用时自动断开 VPN")
                } else {
                    Lf("已选 %s 个 · %s", state.config.offTargets.size, state.config.offTargets.take(3).map { state.labelOf(it) }.joinToString("、")) +
                        if (state.config.offTargets.size > 3) L(" 等") else ""
                },
                onClick = onOpenApps,
            )
            SettingsActionWithArrow(
                title = L("默认 VPN"),
                icon = MiuixIcons.Pin,
                summary = vpnSummary(state),
                onClick = onOpenApps,
            )
            SettingsActionWithArrow(
                title = L("客户端适配"),
                icon = MiuixIcons.Link,
                summary = if (state.config.vpnPackage.isEmpty() &&
                    state.config.rules.none { it.enabled && it.vpnPackage.isNotEmpty() }
                ) {
                    L("先选择默认 VPN 客户端，再检测启动方式")
                } else {
                    L("检测 VpnService / 外部控制，可按组测试并记住可用方式")
                },
                onClick = onOpenClientAdapter,
            )
        }
    }
}

@Composable
private fun HeroStatusCard(state: AppState) {
    val colors = MiuixTheme.colorScheme
    val context = LocalContext.current
    val now = System.currentTimeMillis()
    val summary = DiagnosticsPolicy.summarize(
        heartbeat = state.diagnostics.heartbeat,
        moduleVersion = state.diagnostics.moduleVersion,
        appVersion = BuildConfig.VERSION_CODE,
        paused = state.diagnostics.paused,
        activeRule = state.diagnostics.activeRule,
        ruleDetail = state.diagnostics.ruleDetail,
        foreground = state.diagnostics.foreground,
        vpnConnected = state.diagnostics.vpnConnected,
        network = state.diagnostics.network,
        log = state.diagnostics.log,
        now = now,
        blocked = state.diagnostics.blocked,
        readiness = state.diagnostics.readiness,
        blockNeedsUser = state.diagnostics.blockNeedsUser,
    )

    AppCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Text(
                text = summary.headline,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = summary.subtitle,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(14.dp))
            StatusRow(label = L("前台应用"), value = summary.foreground)
            StatusRow(label = L("命中规则"), value = summary.rule)
            StatusRow(label = L("实际状态"), value = summary.actual, tone = summary.actualTone)
            // 规则命中但没连上时，最容易困惑的就是「为什么」。这一行只说卡点，
            // 有就显示、没有就不占位置
            if (summary.blocked.isNotEmpty()) {
                StatusRow(label = L("卡在"), value = summary.blocked, tone = summary.blockedTone)
            }
            StatusRow(label = L("上次动作"), value = summary.lastAction, tone = DiagnosticsPolicy.Tone.MUTED)
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = Lf("目标应用 %s · ", state.config.targets.size) +
                    Lf("打开即关闭 %s · ", state.config.offTargets.size) +
                    if (state.diagnostics.takenByModule) L("常驻 VPN 已接管") else L("常驻 VPN 未接管"),
                fontSize = 11.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(8.dp))
            // 三个按钮挤在一行时，「打开 LSPosed」比其它按钮宽出一截，Row 又没占满宽度，
            // 结果最后两个直接叠在一起（截图里「刷新」压在了「打开 LSPosed」上）。
            // 改成两行等宽：打开 LSPosed / 刷新 一行，「恢复联动」单独一行。
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppButton(
                    text = L("打开 LSPosed"),
                    onClick = {
                        // 以前这里不处理返回值：管理器被冻结时按钮毫无反应，
                        // 用户只能怀疑是自己点错了
                        if (!state.openLsposed()) {
                            Toast.makeText(
                                context,
                                L("打不开框架管理器（LSPosed / Vector），可能没安装或已被冻结"),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                AppButton(
                    text = L("刷新"),
                    onClick = { state.refreshDiagnostics() },
                    modifier = Modifier.weight(1f),
                )
            }
            if (state.diagnostics.paused) {
                Spacer(modifier = Modifier.height(8.dp))
                val until = state.diagnostics.pausedUntil
                if (until > System.currentTimeMillis()) {
                    val clock = remember(until) {
                        java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                            .format(java.util.Date(until))
                    }
                    Text(
                        text = Lf("已暂停，%s 自动恢复", clock),
                        fontSize = 12.sp,
                        color = colors.onSurfaceVariantSummary,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AppButton(
                        text = L("恢复联动"),
                        onClick = { state.togglePause() },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/**
 * 首次使用的清单卡。
 *
 * 只列事实（还差几步、差哪一步、点了去哪），不说「欢迎使用」这类话——用户要的是
 * 尽快让它动起来，不是读说明。
 */
@Composable
private fun FirstRunCard(
    steps: List<FirstRunGuide.Step>,
    onOpenLsposed: () -> Unit,
    onOpenApps: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val left = FirstRunGuide.remaining(steps)
    AppCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Text(
                text = Lf("还差 %s 步就能自动开关 VPN", left),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = L("按顺序做完，首页就会显示真实的连接状态"),
                fontSize = 11.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(8.dp))
            steps.forEach { step ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { role = Role.Button }
                        .clickable {
                            if (step.id == FirstRunGuide.ID_MODULE) onOpenLsposed() else onOpenApps()
                        }
                        .padding(vertical = 6.dp),
                ) {
                    Text(
                        text = if (step.done) "✓" else "○",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (step.done) colors.onSurfaceVariantSummary else colors.onSurface,
                        modifier = Modifier.width(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = step.title,
                            fontSize = 13.sp,
                            fontWeight = if (step.done) FontWeight.Normal else FontWeight.Medium,
                            color = if (step.done) colors.onSurfaceVariantSummary else colors.onSurface,
                        )
                        Text(
                            text = step.detail,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = colors.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
    }
}

/** 状态卡的一行：左侧固定标签，右侧值按 tone 取色 */@Composable
private fun StatusRow(
    label: String,
    value: String,
    tone: DiagnosticsPolicy.Tone = DiagnosticsPolicy.Tone.NORMAL,
) {
    val colors = MiuixTheme.colorScheme
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = colors.onSurfaceVariantSummary,
            modifier = Modifier.width(64.dp),
        )
        Text(
            text = value,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = when (tone) {
                DiagnosticsPolicy.Tone.WARN -> colors.error
                DiagnosticsPolicy.Tone.MUTED -> colors.onSurfaceVariantSummary
                DiagnosticsPolicy.Tone.NORMAL -> colors.onSurface
            },
            modifier = Modifier.weight(1f),
        )
    }
}
