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
internal fun SettingsGroup(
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

/**
 * 设置页各分组的共享参数。
 *
 * 设置项拆成几个文件放，免得 MainScreenSettings.kt 越堆越长；
 * 这里把 LazyListScope 扩展函数需要的状态与回调集中传下去。
 */
internal class SettingsSectionParams(
    val state: AppState,
    val showLog: Boolean,
    val openLogSignal: Int,
    val query: String,
    val onQueryChange: (String) -> Unit,
    val visibleSections: Set<String>?,
    val onToggleLog: () -> Unit,
    val onOpenLog: () -> Unit,
    val onRefresh: () -> Unit,
    val onExport: () -> Unit,
    val onImport: () -> Unit,
    val onEditSsid: (String) -> Unit,
    val onEditSchedule: () -> Unit,
    val onEditBattery: () -> Unit,
    val onEditExternal: () -> Unit,
    val onProbe: () -> Unit,
    val context: Context,
    val requestNotifyPermission: () -> Unit,
) {
    fun visible(title: String): Boolean = visibleSections == null || title in visibleSections
    val md3: Boolean get() = themeStyleOf(state.config.themeStyle) == ThemeStyle.Md3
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
    requestNotifyPermission: () -> Unit,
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
                        val names = mapOf(1 to L("周日"), 2 to L("周一"), 3 to L("周二"), 4 to L("周三"), 5 to L("周四"), 6 to L("周五"), 7 to L("周六"))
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
            SettingsSwitch(
                title = L("仅在充电时自动连接"),
                summary = if (!state.config.chargeOnly) {
                    L("未启用 · 未插电时不会自动连接 VPN")
                } else {
                    L("已启用 · 未插电时保持断开，插上充电器后恢复")
                },
                icon = MiuixIcons.Reset,
                checked = state.config.chargeOnly,
                onCheckedChange = { state.save(state.config.copy(chargeOnly = it)) },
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
    settingsInterfaceAndAdvancedSections(SettingsSectionParams(
        state, showLog, openLogSignal, query, onQueryChange, visibleSections,
        onToggleLog, onOpenLog, onRefresh, onExport, onImport, onEditSsid,
        onEditSchedule, onEditBattery, onEditExternal, onProbe, context,
        requestNotifyPermission,
    ))
    settingsToolsSections(SettingsSectionParams(
        state, showLog, openLogSignal, query, onQueryChange, visibleSections,
        onToggleLog, onOpenLog, onRefresh, onExport, onImport, onEditSsid,
        onEditSchedule, onEditBattery, onEditExternal, onProbe, context,
        requestNotifyPermission,
    ))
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
