package com.vpnautoswitch.module.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.LauncherIcon
import com.vpnautoswitch.module.RuleConflicts
import com.vpnautoswitch.module.StatusNotifyReceiver
import com.vpnautoswitch.module.system.LogPolicy
import com.vpnautoswitch.module.ui.hyper.SectionTitle
import com.vpnautoswitch.module.ui.hyper.SettingsAction
import com.vpnautoswitch.module.ui.hyper.SettingsActionWithArrow
import com.vpnautoswitch.module.ui.hyper.SettingsItemMargin
import com.vpnautoswitch.module.ui.hyper.SettingsSwitch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Album
import top.yukonga.miuix.kmp.icon.extended.Background
import top.yukonga.miuix.kmp.icon.extended.Blocklist
import top.yukonga.miuix.kmp.icon.extended.Carrier
import top.yukonga.miuix.kmp.icon.extended.Copy
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Download
import top.yukonga.miuix.kmp.icon.extended.GridView
import top.yukonga.miuix.kmp.icon.extended.Hide
import top.yukonga.miuix.kmp.icon.extended.Home
import top.yukonga.miuix.kmp.icon.extended.HorizontalSplit
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Layers
import top.yukonga.miuix.kmp.icon.extended.Link
import top.yukonga.miuix.kmp.icon.extended.Lock
import top.yukonga.miuix.kmp.icon.extended.Messages
import top.yukonga.miuix.kmp.icon.extended.Notes
import top.yukonga.miuix.kmp.icon.extended.Pin
import top.yukonga.miuix.kmp.icon.extended.Reset
import top.yukonga.miuix.kmp.icon.extended.Share
import top.yukonga.miuix.kmp.icon.extended.Show
import top.yukonga.miuix.kmp.icon.extended.Theme
import top.yukonga.miuix.kmp.icon.extended.UploadCloud
import top.yukonga.miuix.kmp.icon.extended.VolumeUp
import top.yukonga.miuix.kmp.theme.MiuixTheme

// 设置页：分组开关、SSID 规则、熄屏时长、运行日志
/** 设置页顶部的搜索框，输入即过滤分组 */
@Composable
private fun SettingsSearchField(query: String, onQueryChange: (String) -> Unit) {
    TextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth(),
        label = L("搜索设置"),
    )
}

/**
 * 可折叠的设置分组标题。
 *
 * 标题本身就是一行普通设置项，点一下展开 / 收起。搜索时传 `collapsible = false`：
 * 全部展开、也不显示「展开 / 收起」，否则搜到命中项却藏在折叠里。
 *
 * `content` 不带 receiver：分组内的开关直接铺在同一张卡片的 Column 里，
 * 不额外套一层 Column，卡片原有的分割线与圆角都不受影响。
 */
@Composable
private fun SettingsGroup(
    title: String,
    summary: String,
    expanded: Boolean,
    collapsible: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    BasicComponent(
        title = title,
        summary = summary,
        endActions = {
            if (collapsible) {
                Text(
                    text = if (expanded) L("收起") else L("展开"),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.primary,
                )
            }
        },
        insideMargin = SettingsItemMargin,
        onClick = { if (collapsible) onToggle() },
    )
    if (expanded) content()
}

internal fun LazyListScope.settingsItems(
    state: AppState,
    showLog: Boolean,
    /** 自增计数：变化即表示「从别处要求看日志」，日志区据此把自己滚进视野 */
    openLogSignal: Int,
    query: String,
    onQueryChange: (String) -> Unit,
    /** null 表示未搜索、显示全部；否则只显示集合内的分组 */
    visibleSections: Set<String>?,
    onToggleLog: () -> Unit,
    /** 无条件展开日志（自检弹窗的「看全部日志」） */
    onOpenLog: () -> Unit,
    onRefresh: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onEditSsid: (String) -> Unit,
    onEditSchedule: () -> Unit,
    onEditBattery: () -> Unit,
    onEditExternal: () -> Unit,
    onProbe: () -> Unit,
    context: Context,
) {
    fun visible(title: String): Boolean = visibleSections == null || title in visibleSections
    // 设置页要拿它写开关文案；这里是 LazyListScope 扩展函数，取不到 CompositionLocal，
    // 所以直接看配置
    val md3 = themeStyleOf(state.config.themeStyle) == ThemeStyle.Md3

    item {
        SettingsSearchField(query = query, onQueryChange = onQueryChange)
    }

    if (visibleSections != null && visibleSections.isEmpty()) {
        item {
            AppCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = Lf("没有找到「%s」相关的设置", query),
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 20.dp),
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }

    if (visible("网络条件")) item {
        SectionTitle(L("网络条件"))
        AppCard(modifier = Modifier.fillMaxWidth()) {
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
            SettingsActionWithArrow(
                title = L("指定 Wi-Fi 开 VPN"),
                icon = MiuixIcons.Share,
                summary = ssidSummary(state.config.wifiOn, L("连上这些 Wi-Fi 时始终开启 VPN")) +
                    if (state.config.wifiOnOnly && state.config.wifiOn.isNotEmpty()) L(" · 离开即断开") else "",
                onClick = { onEditSsid("on") },
            )
            SettingsActionWithArrow(
                title = L("指定 Wi-Fi 关 VPN"),
                icon = MiuixIcons.Blocklist,
                summary = ssidSummary(state.config.wifiOff, L("连上这些 Wi-Fi 时关闭 VPN 且不再自动开启")) +
                    if (state.config.wifiOffResume && state.config.wifiOff.isNotEmpty()) L(" · 离开即恢复") else "",
                onClick = { onEditSsid("off") },
            )
            SettingsActionWithArrow(
                title = L("按时段自动开关"),
                icon = MiuixIcons.Notes,
                summary = if (!state.config.scheduleEnabled) {
                    L("未启用 · 在设定时段内自动连接 VPN")
                } else {
                    val days = if (state.config.scheduleDays.isEmpty()) {
                        L("每天")
                    } else {
                        val names = mapOf(1 to L("日"), 2 to L("一"), 3 to L("二"), 4 to L("三"), 5 to L("四"), 6 to L("五"), 7 to L("六"))
                        state.config.scheduleDays.sorted().joinToString("") { names[it] ?: "?" }
                    }
                    "$days ${com.vpnautoswitch.module.system.SchedulePolicy.format(state.config.scheduleStart)}–" +
                        com.vpnautoswitch.module.system.SchedulePolicy.format(state.config.scheduleEnd) +
                        if (state.config.scheduleOffOutside) L(" · 离开即断开") else ""
                },
                onClick = onEditSchedule,
            )
            SettingsActionWithArrow(
                title = L("低电量自动断开"),
                icon = MiuixIcons.Lock,
                summary = if (!state.config.batteryLowEnabled) {
                    L("未启用 · 电量偏低且未充电时断开 VPN")
                } else {
                    Lf("电量 ≤ %s%% 且未充电时断开，回升或充电后恢复", state.config.batteryLowThreshold)
                },
                onClick = onEditBattery,
            )
            SettingsActionWithArrow(
                title = L("规则组"),
                icon = MiuixIcons.Layers,
                summary = if (state.config.rules.isEmpty()) {
                    L("按场景换用不同的 VPN 客户端；现在只有默认组")
                } else {
                    Lf("共 %s 组：默认组 + %s 个规则组", state.config.rules.size + 1, state.config.rules.size)
                },
                onClick = { state.openRuleGroups() },
            )
            if (!state.config.allowWifi && !state.config.allowMobile) {
                Text(
                    text = L("两个都关闭后，任何网络下都不会自动开关 VPN"),
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.error,
                )
            } else {
                Text(
                    text = L("上面两个是全局默认。单个应用要例外时，去「目标应用」点那一行单独设置。") +
                    L("目标应用一个都不选也可以，那就是只按 Wi-Fi 决定开关、不看应用。"),
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }

    if (visible("外观")) item {
        SectionTitle(L("外观"))
        AppCard(modifier = Modifier.fillMaxWidth()) {
            val systemDark = isSystemInDarkTheme()
            val dark = when (state.config.darkMode) {
                "dark" -> true
                "light" -> false
                else -> systemDark
            }
            SettingsSwitch(
                title = L("深色模式"),
                summary = when (state.config.darkMode) {
                    "system" -> Lf("当前跟随系统（%s），切换后固定", if (systemDark) L("深色") else L("浅色"))
                    "dark" -> L("已固定为深色，不再跟随系统")
                    else -> L("已固定为浅色，不再跟随系统")
                },
                icon = MiuixIcons.Background,
                checked = dark,
                onCheckedChange = { on ->
                    state.save(
                        state.config.copy(darkMode = if (on) "dark" else "light")
                    )
                },
            )
            SettingsSwitch(
                title = L("跟随系统深浅"),
                summary = L("打开后由系统的深色模式开关决定界面配色"),
                icon = MiuixIcons.Theme,
                checked = state.config.darkMode == "system",
                onCheckedChange = { on ->
                    state.save(
                        state.config.copy(
                            darkMode = if (on) "system" else if (dark) "dark" else "light"
                        )
                    )
                },
            )
            SettingsSwitch(
                title = L("Material 3 界面"),
                summary = if (md3) {
                    L("当前是 Material 3：可跟随壁纸取色，卡片与按钮换成 M3 圆角")
                } else {
                    L("打开后换成 Material 3 配色与扁平卡片；关闭为 HyperOS 风格")
                },
                icon = MiuixIcons.Album,
                checked = md3,
                onCheckedChange = { on ->
                    state.save(
                        state.config.copy(
                            themeStyle = if (on) Config.THEME_MD3 else Config.THEME_HYPER
                        )
                    )
                },
            )
            if (md3) {
                // 壁纸取色只有 Android 12 起才有，低版本把这个开关灰掉并说明原因，
                // 免得用户以为是坏了
                val paletteOk = Build.VERSION.SDK_INT >= WALLPAPER_PALETTE_MIN_SDK
                SettingsSwitch(
                    title = L("跟随壁纸取色"),
                    summary = when {
                        !paletteOk -> L("需要 Android 12 及以上，当前系统没有壁纸取色接口")
                        state.config.md3Wallpaper -> L("配色取自系统壁纸，换壁纸或主题色会一起变")
                        else -> L("已固定为紫调基线色，打开后跟随壁纸")
                    },
                    icon = MiuixIcons.Theme,
                    checked = state.config.md3Wallpaper && paletteOk,
                    enabled = paletteOk,
                    onCheckedChange = { on ->
                        state.save(state.config.copy(md3Wallpaper = on))
                    },
                )
            }
            // 桌面入口由 manifest 里独立的 activity-alias 承载，关掉它不影响
            // MainActivity 的 MODULE_SETTINGS 入口，所以隐藏后还能从 LSPosed 管理器回来恢复
            var iconHidden by remember { mutableStateOf(LauncherIcon.isHidden(context)) }
            // 也可能是在别处（adb / 管理器）改过状态，每次滚回本页重新以系统为准
            LaunchedEffect(Unit) { iconHidden = LauncherIcon.isHidden(context) }
            SettingsSwitch(
                title = L("隐藏桌面图标"),
                summary = if (iconHidden) {
                    L("图标已从桌面与应用抽屉移除；仍可从 LSPosed 管理器打开本页恢复")
                } else {
                    L("从桌面与应用抽屉中移除图标，隐藏后仍可从 LSPosed 管理器打开本页")
                },
                icon = if (iconHidden) MiuixIcons.Hide else MiuixIcons.Home,
                checked = iconHidden,
                onCheckedChange = { on ->
                    LauncherIcon.setHidden(context, on)
                    // 以系统回读为准：改组件状态的返回值靠不住（对不存在的组件也是静默成功），
                    // 回读不一致说明没生效，这时开关停在旧状态，提示也说失败
                    val hidden = LauncherIcon.isHidden(context)
                    iconHidden = hidden
                    Toast.makeText(
                        context,
                        when {
                            hidden != on -> L("修改桌面图标失败")
                            on -> L("桌面图标已隐藏")
                            else -> L("桌面图标已恢复")
                        },
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            )
            // 悬浮底栏归属当前风格：两套各记各的，切主题不会把另一边的选择改掉
            SettingsSwitch(
                title = L("悬浮导航栏"),
                summary = if (md3) {
                    L("只影响 Material 3 界面：开启后底栏变成液态玻璃悬浮胶囊，关闭则贴底")
                } else {
                    L("只影响 HyperOS 界面：开启时使用液态玻璃悬浮底栏，关闭后贴底")
                },
                icon = MiuixIcons.HorizontalSplit,
                checked = floatingBarOf(state.config, md3),
                onCheckedChange = { on ->
                    state.save(
                        if (md3) {
                            state.config.copy(md3FloatingBottomBar = on)
                        } else {
                            state.config.copy(floatingBottomBar = on)
                        }
                    )
                },
            )
        }
    }
    if (visible("界面与动画")) item {
        var showLanguage by remember { mutableStateOf(false) }
        SectionTitle(L("界面与动画"))
        AppCard(modifier = Modifier.fillMaxWidth()) {
            SettingsSwitch(
                title = L("切页滑动动画"),
                summary = L("左右划到别的页面时平滑过渡；关闭后瞬时切换"),
                icon = MiuixIcons.Layers,
                checked = state.config.pageAnimation,
                onCheckedChange = { state.save(state.config.copy(pageAnimation = it)) },
            )
            SettingsSwitch(
                title = L("手势滑动切页"),
                summary = L("在内容区左右滑动即可切换页面"),
                icon = MiuixIcons.HorizontalSplit,
                checked = state.config.swipePaging,
                onCheckedChange = { state.save(state.config.copy(swipePaging = it)) },
            )
            SettingsSwitch(
                title = L("震动反馈"),
                summary = L("点击底栏标签与关于页条目时轻微震动"),
                icon = MiuixIcons.VolumeUp,
                checked = state.config.hapticFeedback,
                onCheckedChange = { state.save(state.config.copy(hapticFeedback = it)) },
            )
            SettingsAction(
                title = L("语言"),
                summary = when (L10n.chosenLanguage()) {
                    L10n.LANG_ZH -> "简体中文"
                    L10n.LANG_EN -> "English"
                    else -> Lf("跟随系统（当前：%s）", if (L10n.usesEnglish()) "English" else "简体中文")
                },
                icon = MiuixIcons.Info,
                endIcon = MiuixIcons.Link,
            ) { showLanguage = true }
        }
        if (showLanguage) {
            LanguageDialog(
                current = L10n.chosenLanguage(),
                onPick = { value ->
                    showLanguage = false
                    // 语言同时写进配置，system_server 侧弹 Toast 时才能使用同一种语言；
                    // 切换后立刻按新语言重绘通知栏里的常驻状态通知
                    state.save(state.config.copy(language = value))
                    L10n.setLanguage(context, value)
                    StatusNotifyReceiver.replay(context, force = true)
                },
                onDismiss = { showLanguage = false },
            )
        }
    }

    if (visible("退出后自动断开")) item {
        SectionTitle(L("退出后自动断开"))
        AppCard(modifier = Modifier.fillMaxWidth()) {
            SettingsSwitch(
                title = L("退出后自动断开（实验性）"),
                summary = L("目标应用退到后台、进程还活着时，10 秒后自动断开 VPN；") +
                    L("期间切回来会取消。分屏、小窗、画中画仍算在用，带前台服务的应用也会继续算在场；") +
                    L("不同 ROM 对小窗的进程分级不一致时可能误断。默认关闭；开启后还要在下方选择一个或多个应用才会生效"),
                icon = MiuixIcons.Lock,
                checked = state.config.closeOnBackground,
                onCheckedChange = { on ->
                    state.save(state.config.copy(closeOnBackground = on))
                    // 打开总闸但名单为空时提醒一句，免得以为开关一开就全生效
                    if (on && state.config.closeOnBackgroundApps.isEmpty()) {
                        Toast.makeText(
                            context,
                            L("还需要在下方「生效应用」里勾选要生效的应用"),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                },
            )
            val picked = state.config.closeOnBackgroundApps.count { it in state.config.allTargets() }
            SettingsActionWithArrow(
                title = L("生效应用"),
                summary = when {
                    !state.config.closeOnBackground && picked > 0 ->
                        Lf("已选 %s 个 · 总开关未打开，暂不生效", picked)
                    !state.config.closeOnBackground ->
                        L("总开关未打开 · 打开后再勾选要生效的应用")
                    picked == 0 ->
                        L("尚未选择 · 未勾选的应用不会自动断开")
                    else ->
                        Lf("已选 %s 个 · 只有这些应用退出后会自动断开", picked)
                },
                icon = MiuixIcons.GridView,
                onClick = { state.openPicker(AppState.MODE_BG_APPS) },
            )
        }
    }

    if (visible("高级")) item {
        SectionTitle(L("高级"))
        // 十个开关挤在一张卡里，想找「保留客户端进程」得从头滑到尾。
        // 按用途分三组，默认只展开最常用的「关闭与断开」；搜索时全部展开，免得匹配到却看不见。
        val searching = visibleSections != null
        AppCard(modifier = Modifier.fillMaxWidth()) {
            SettingsGroup(
                title = L("关闭与断开"),
                summary = L("划掉任务怎么断、断开后客户端留不留"),
                expanded = searching || AppState.ADV_GROUP_CLOSE in state.advancedGroups,
                collapsible = !searching,
                onToggle = { state.toggleAdvancedGroup(AppState.ADV_GROUP_CLOSE) },
            ) {
                SettingsSwitch(
                    title = L("划掉任务即断开"),
                    summary = L("从最近任务划掉目标应用时，即使前台服务让进程还活着，也断开 VPN"),
                    icon = MiuixIcons.HorizontalSplit,
                    checked = state.config.disconnectOnTaskRemoved,
                    onCheckedChange = {
                        state.save(state.config.copy(disconnectOnTaskRemoved = it))
                    },
                )
                // 原来是「划掉任意目标即断开」一个开关，只有「任意」和「只认当前」两档，
                // 没法表达「全杀完才断」——issue 里抱怨划掉一个就断的，要的正是第三档。
                var showDismissPicker by remember { mutableStateOf(false) }
                SettingsActionWithArrow(
                    title = L("划掉后何时断开"),
                    summary = if (state.config.disconnectOnTaskRemoved) {
                        dismissModeLabel(state.config.dismissMode)
                    } else {
                        Lf("先打开上面的开关 · %s", dismissModeLabel(state.config.dismissMode))
                    },
                    icon = MiuixIcons.GridView,
                    onClick = {
                        if (state.config.disconnectOnTaskRemoved) showDismissPicker = true
                    },
                )
                if (showDismissPicker) {
                    DismissModeDialog(
                        current = state.config.dismissMode,
                        onPick = {
                            state.save(state.config.copy(dismissMode = it))
                            showDismissPicker = false
                        },
                        onDismiss = { showDismissPicker = false },
                    )
                }
                SettingsSwitch(
                    title = L("关闭后继续抑制"),
                    summary = L("外部控制模式下关闭 VPN 后观察 8 秒，客户端自己又把 VPN 拉起来时再关一次"),
                    icon = MiuixIcons.Lock,
                    checked = state.config.offGuard,
                    onCheckedChange = { state.save(state.config.copy(offGuard = it)) },
                )
                SettingsSwitch(
                    title = L("关闭 VPN 后保留客户端进程"),
                    summary = if (state.config.forceStopImmediately) {
                        L("已关闭：上面开了「直接强制停止」，进程会被杀掉，两者不能同时生效")
                    } else {
                        L("断开后让 VPN 客户端留在内存，下次打开目标应用无需冷启动，通常快 1 秒以上；") +
                            L("代价是客户端常驻后台，会多一些耗电。开了「关闭后继续抑制」时会等抑制窗口结束再预热；") +
                            L("若客户端一被唤醒就自己连上，会自动改为不再预热。")
                    },
                    icon = MiuixIcons.Pin,
                    checked = state.config.keepClientAlive && !state.config.forceStopImmediately,
                    enabled = !state.config.forceStopImmediately,
                    onCheckedChange = { state.save(state.config.copy(keepClientAlive = it)) },
                )
                SettingsSwitch(
                    title = L("关闭时恢复原有常驻 VPN 设置"),
                    summary = L("关闭后会自动还原你原本的「始终开启的 VPN」配置"),
                    icon = MiuixIcons.Reset,
                    checked = state.config.restoreOriginal,
                    onCheckedChange = { state.save(state.config.copy(restoreOriginal = it)) },
                )
                SettingsSwitch(
                    title = L("锁屏后断开 VPN"),
                    summary = L("手机锁屏超过设定时间后自动断开，省流量也省电；") +
                        L("解锁后目标应用还在运行就重新连上，默认关闭"),
                    icon = MiuixIcons.Lock,
                    checked = state.config.disconnectOnScreenOff,
                    onCheckedChange = {
                        state.save(state.config.copy(disconnectOnScreenOff = it))
                    },
                )
                var showScreenOffPicker by remember { mutableStateOf(false) }
                SettingsActionWithArrow(
                    title = L("锁屏断开等待时间"),
                    summary = if (state.config.disconnectOnScreenOff) {
                        Lf("%s 分钟后断开", state.config.screenOffMinutes)
                    } else {
                        Lf("先打开上面的开关 · %s 分钟", state.config.screenOffMinutes)
                    },
                    onClick = { if (state.config.disconnectOnScreenOff) showScreenOffPicker = true },
                )
                if (showScreenOffPicker) {
                    ScreenOffMinutesDialog(
                        current = state.config.screenOffMinutes,
                        onPick = {
                            state.save(state.config.copy(screenOffMinutes = it))
                            showScreenOffPicker = false
                        },
                        onDismiss = { showScreenOffPicker = false },
                    )
                }
            }

            SettingsGroup(
                title = L("兼容性"),
                summary = L("客户端拉不起来、关不掉时才需要动"),
                expanded = searching || AppState.ADV_GROUP_COMPAT in state.advancedGroups,
                collapsible = !searching,
                onToggle = { state.toggleAdvancedGroup(AppState.ADV_GROUP_COMPAT) },
            ) {
                SettingsSwitch(
                    title = L("锁定模式（Lockdown）"),
                    summary = L("VPN 断开时禁止一切网络访问，可能导致断网，通常无需开启"),
                    icon = MiuixIcons.Lock,
                    checked = state.config.lockdown,
                    onCheckedChange = { state.save(state.config.copy(lockdown = it)) },
                )
                SettingsSwitch(
                    title = L("允许短暂打开 VPN 客户端界面"),
                    summary = L("默认全程在后台启动；只有客户端不支持后台拉起时才需要打开这个开关"),
                    icon = MiuixIcons.Show,
                    checked = state.config.allowVpnUi,
                    onCheckedChange = { state.save(state.config.copy(allowVpnUi = it)) },
                )
                SettingsSwitch(
                    title = L("断不开时强制停止 VPN 应用"),
                    summary = L("清除设置后 VPN 仍连着（例如你手动连上的），直接结束 VPN 应用进程"),
                    icon = MiuixIcons.Delete,
                    checked = state.config.forceStopVpn,
                    onCheckedChange = { state.save(state.config.copy(forceStopVpn = it)) },
                )
                SettingsSwitch(
                    title = L("关闭时直接强制停止"),
                    summary = L("跳过停止广播和快捷磁贴，一步杀掉客户端进程；") +
                        L("最快，但客户端会完全退出，「保留客户端进程」随之失效"),
                    icon = MiuixIcons.Blocklist,
                    checked = state.config.forceStopImmediately,
                    enabled = state.config.forceStopVpn,
                    onCheckedChange = {
                        state.save(state.config.copy(forceStopImmediately = it))
                    },
                )
            }

            SettingsGroup(
                title = L("提示与通知"),
                summary = L("屏幕提示与系统那条常驻通知"),
                expanded = searching || AppState.ADV_GROUP_HINTS in state.advancedGroups,
                collapsible = !searching,
                onToggle = { state.toggleAdvancedGroup(AppState.ADV_GROUP_HINTS) },
            ) {
                SettingsSwitch(
                    title = L("常驻状态通知"),
                    summary = L("在通知栏显示 VPN 是否连接、命中了哪条规则"),
                    icon = MiuixIcons.Info,
                    checked = state.config.statusNotification,
                    onCheckedChange = { on ->
                        // 通知由本应用发，Android 13 起要先拿到运行时授权，
                        // 否则 notify 会被系统静默丢弃、开关看着开了却没东西
                        if (on) requestNotificationPermission(context)
                        state.save(state.config.copy(statusNotification = on))
                    },
                )
                SettingsSwitch(
                    title = L("显示开关提示（Toast）"),
                    summary = L("VPN 开启 / 关闭时在屏幕上弹出提示"),
                    icon = MiuixIcons.Messages,
                    checked = state.config.toastEnabled,
                    onCheckedChange = { state.save(state.config.copy(toastEnabled = it)) },
                )
                SettingsSwitch(
                    title = L("隐藏「始终开启的 VPN 已断开」通知"),
                    summary = L("VPN 关闭时不再显示系统那条提示；需要诊断时可临时关掉"),
                    icon = MiuixIcons.Blocklist,
                    checked = state.config.hideVpnNotification,
                    onCheckedChange = { state.save(state.config.copy(hideVpnNotification = it)) },
                )
            }

        }
    }

    if (visible("自动化接口")) item {
        SectionTitle(L("自动化接口"))
        AppCard(modifier = Modifier.fillMaxWidth()) {
            SettingsActionWithArrow(
                title = L("Tasker / MacroDroid 控制"),
                icon = MiuixIcons.Notes,
                summary = if (state.config.externalToken.isEmpty()) {
                    L("未启用 · 设口令后可用外部广播开关 VPN")
                } else {
                    L("已启用 · 外部广播需带匹配口令")
                },
                onClick = onEditExternal,
            )
            SettingsActionWithArrow(
                title = L("探测客户端启动方式"),
                icon = MiuixIcons.Share,
                summary = L("手动连一次客户端，让模块记住它用的启动入口"),
                onClick = onProbe,
            )
        }
    }

    if (visible("备份与恢复")) item {
        SectionTitle(L("备份与恢复"))
        AppCard(modifier = Modifier.fillMaxWidth()) {
            SettingsActionWithArrow(
                title = L("导出配置"),
                icon = MiuixIcons.UploadCloud,
                summary = L("保存为 JSON 文件，方便备份或换机（不含外部控制口令）"),
                onClick = onExport,
            )
            SettingsActionWithArrow(
                title = L("导入配置"),
                icon = MiuixIcons.Download,
                summary = L("从备份的 JSON 文件恢复"),
                onClick = onImport,
            )
        }
    }

    // 自检和日志挤在同一张卡里：先看结论，结论不够再往下翻原始日志。
    // 分成两个分组时用户会犹豫「发报告该点哪个」，合成一个就没有这个岔路。
    if (visible("诊断")) item {
        SectionTitle(L("诊断"))
        var showSelfCheck by remember { mutableStateOf(false) }
        // 自检里点「去客户端适配」时，先关掉自检再开这个弹窗：两个 Dialog 叠着，
        // 返回键只会关掉上面那个，用户会以为下面那份还开着
        var showClientAdapter by remember { mutableStateOf(false) }
        AppCard(modifier = Modifier.fillMaxWidth()) {
            // 三处「复制」拿到的东西不一样，标题里带行数：
            // 点之前就知道这份是不是全的，不用点完再猜
            val lines = state.diagnostics.log.lines().filter { it.isNotBlank() }
            // 一键拿走：结论、检查项、设备信息和全部日志都在这一份里，
            // 不用先开弹窗复制、再滚到日志区复制一次
            SettingsActionWithArrow(
                title = Lf("复制全部（报告 + %s 行日志）", lines.size),
                icon = MiuixIcons.Copy,
                summary = L("结论、检查项、设备信息和全部日志，一份贴进 issue"),
                onClick = {
                    state.refreshDiagnostics()
                    val logCount = state.diagnostics.log.lines().count { it.isNotBlank() }
                    val text = DiagnosticsReport.buildText(
                        state.diagnostics,
                        state.config,
                        fullLog = true,
                    )
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    // 剪贴板偶尔会被系统拒绝（个别 ROM 在后台限制），
                    // 失败时别让用户以为已经复制好了
                    val copied = try {
                        cm.setPrimaryClip(ClipData.newPlainText("VpnAutoSwitch", text))
                        true
                    } catch (t: Throwable) {
                        false
                    }
                    Toast.makeText(
                        context,
                        if (copied) {
                            Lf("已复制：报告 + 全部日志（%s 行）", logCount)
                        } else {
                            L("复制失败，可以改用日志区的导出")
                        },
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            )
            // 排在自检前面：用户最该点的是它，放下面还得先滚过去
            SettingsActionWithArrow(
                title = L("一键自检"),
                icon = MiuixIcons.Info,
                summary = L("检查模块、VPN 客户端、网络规则与最近失败"),
                onClick = {
                    state.refreshDiagnostics()
                    showSelfCheck = true
                },
            )
            SettingsActionWithArrow(
                title = if (showLog) L("收起运行日志") else L("展开运行日志"),
                icon = MiuixIcons.Notes,
                // 这个数字是日志总行数，不是界面上能看到的行数——写「最近」会被理解成
                // 「只显示这么多」，和「复制了全部」对不上
                summary = if (lines.isEmpty()) L("暂无记录") else Lf("共 %s 条", lines.size),
                onClick = onToggleLog,
            )
            // 日志和报告常常被贴进 issue，而 SSID 里带着姓名、房号、公司名。
            // 默认遮起来，需要自己看原文时再打开
            SettingsSwitch(
                title = L("显示完整 Wi-Fi 名称"),
                summary = if (state.config.fullSsid) {
                    L("日志和报告里写完整名称。贴到公开场合前留意一下")
                } else {
                    L("日志和报告里遮成 Ho***Fi(8)，避免贴出去时带上家庭或公司名称")
                },
                icon = MiuixIcons.Show,
                checked = state.config.fullSsid,
                onCheckedChange = { state.save(state.config.copy(fullSsid = it)) },
            )
            if (showLog) {
                // 从自检弹窗点「看全部日志」过来时，日志刚展开、还在屏幕外，
                // 这里把它顶进视野，不然用户会以为按钮没反应
                val bring = remember { BringIntoViewRequester() }
                LaunchedEffect(openLogSignal) {
                    if (openLogSignal > 0) {
                        try {
                            // 等一帧，让展开后的日志块先完成布局，不然没东西可顶
                            withFrameNanos { }
                            bring.bringIntoView()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // 顶不动就算了，用户往下滚一下也能看到
                        }
                    }
                }
                // 必须是 Column 不是 Box：LogBody 的根级元素有好几个，
                // 放进 Box 会全部叠在同一位置
                Column(modifier = Modifier.bringIntoViewRequester(bring)) {
                    LogBody(state = state, lines = lines, context = context, onRefresh = onRefresh)
                }
            }
        }
        if (showSelfCheck) {
            SelfCheckDialog(
                state = state,
                onDismiss = { showSelfCheck = false },
                onOpenLog = onOpenLog,
                onAction = { action ->
                    when (action) {
                        CheckAction.OpenLog -> {
                            showSelfCheck = false
                            onOpenLog()
                        }
                        CheckAction.OpenLsposed -> {
                            if (!state.openLsposed()) {
                                Toast.makeText(context, L("没有找到框架管理器（LSPosed / Vector）"), Toast.LENGTH_SHORT).show()
                            }
                        }
                        CheckAction.OpenClientAdapter -> {
                            showSelfCheck = false
                            showClientAdapter = true
                        }
                        CheckAction.OpenVpnSettings -> {
                            if (!state.openVpnSettings()) {
                                Toast.makeText(context, L("打不开系统 VPN 设置"), Toast.LENGTH_SHORT).show()
                            }
                        }
                        is CheckAction.OpenAppDetails -> {
                            if (!state.openAppDetails(action.pkg)) {
                                Toast.makeText(context, L("打不开应用信息"), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                },
            )
        }
        if (showClientAdapter) {
            ClientAdapterDialog(state) { showClientAdapter = false }
        }
    }
}

internal fun vpnSummary(state: AppState): String {
    val pkg = state.config.vpnPackage
    if (pkg.isEmpty()) return L("未选择")
    val info = state.apps.firstOrNull { it.packageName == pkg }
    val warn = if (info != null && !info.hasVpnService) {
        L("\n未声明 VpnService，可能无法作为 VPN 使用")
    } else {
        ""
    }
    return "${state.labelOf(pkg)}\n$pkg$warn"
}
