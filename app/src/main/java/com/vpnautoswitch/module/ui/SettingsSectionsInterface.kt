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
import com.vpnautoswitch.module.VpnTileService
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

internal fun LazyListScope.settingsInterfaceAndAdvancedSections(p: SettingsSectionParams) {
    if (p.visible("界面与动画")) item {
        var showLanguage by remember { mutableStateOf(false) }
        SectionTitle(L("界面与动画"))
        AppCard(modifier = Modifier.fillMaxWidth()) {
            SettingsSwitch(
                title = L("切页滑动动画"),
                summary = L("左右划到别的页面时平滑过渡；关闭后瞬时切换"),
                icon = MiuixIcons.Layers,
                checked = p.state.config.pageAnimation,
                onCheckedChange = { p.state.save(p.state.config.copy(pageAnimation = it)) },
            )
            SettingsSwitch(
                title = L("手势滑动切页"),
                summary = L("在内容区左右滑动即可切换页面"),
                icon = MiuixIcons.HorizontalSplit,
                checked = p.state.config.swipePaging,
                onCheckedChange = { p.state.save(p.state.config.copy(swipePaging = it)) },
            )
            SettingsSwitch(
                title = L("震动反馈"),
                summary = L("点击底栏标签与关于页条目时轻微震动"),
                icon = MiuixIcons.VolumeUp,
                checked = p.state.config.hapticFeedback,
                onCheckedChange = { p.state.save(p.state.config.copy(hapticFeedback = it)) },
            )
            SettingsActionWithArrow(
                title = L("语言"),
                summary = when (L10n.chosenLanguage()) {
                    L10n.LANG_ZH -> "简体中文"
                    L10n.LANG_EN -> "English"
                    else -> Lf("跟随系统（当前：%s）", if (L10n.usesEnglish()) "English" else "简体中文")
                },
                icon = MiuixIcons.Info,
                onClick = { showLanguage = true },
            )
        }
        if (showLanguage) {
            LanguageDialog(
                current = L10n.chosenLanguage(),
                onPick = { value ->
                    showLanguage = false
                    // 语言同时写进配置，system_server 侧弹 Toast 时才能使用同一种语言；
                    // 切换后立刻按新语言重绘通知栏里的常驻状态通知
                    p.state.save(p.state.config.copy(language = value))
                    L10n.setLanguage(p.context, value)
                    StatusNotifyReceiver.replay(p.context, force = true)
                    VpnTileService.refresh(p.context)
                },
                onDismiss = { showLanguage = false },
            )
        }
    }

    if (p.visible("退出后自动断开")) item {
        SectionTitle(L("退出后自动断开"))
        AppCard(modifier = Modifier.fillMaxWidth()) {
            SettingsSwitch(
                title = L("退出后自动断开（实验性）"),
                summary = L("目标应用退到后台、进程还活着时，10 秒后自动断开 VPN；") +
                    L("期间切回来会取消。分屏、小窗、画中画仍算在用，带前台服务的应用也会继续算在场；") +
                    L("不同 ROM 对小窗的进程分级不一致时可能误断。默认关闭；开启后还要在下方选择一个或多个应用才会生效"),
                icon = MiuixIcons.Lock,
                checked = p.state.config.closeOnBackground,
                onCheckedChange = { on ->
                    p.state.save(p.state.config.copy(closeOnBackground = on))
                    // 打开总闸但名单为空时提醒一句，免得以为开关一开就全生效
                    if (on && p.state.config.closeOnBackgroundApps.isEmpty()) {
                        Toast.makeText(
                            p.context,
                            L("还需要在下方「生效应用」里勾选要生效的应用"),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                },
            )
            val picked = p.state.config.closeOnBackgroundApps.count { it in p.state.config.allTargets() }
            var showCloseDelay by remember { mutableStateOf(false) }
            SettingsActionWithArrow(
                title = L("生效应用"),
                summary = when {
                    !p.state.config.closeOnBackground && picked > 0 ->
                        Lf("已选 %s 个 · 总开关未打开，暂不生效", picked)
                    !p.state.config.closeOnBackground ->
                        L("总开关未打开 · 打开后再勾选要生效的应用")
                    picked == 0 ->
                        L("尚未选择 · 未勾选的应用不会自动断开")
                    else ->
                        Lf("已选 %s 个 · 只有这些应用退出后会自动断开", picked)
                },
                icon = MiuixIcons.GridView,
                onClick = { p.state.openPicker(AppState.MODE_BG_APPS) },
            )
            SettingsActionWithArrow(
                title = L("断开等待时间"),
                summary = Lf(
                    "退到后台后等待 %s 秒再断开；期间回到前台会取消",
                    p.state.config.closeOnBgDelaySec,
                ),
                icon = MiuixIcons.Lock,
                onClick = { showCloseDelay = true },
            )
            if (showCloseDelay) {
                CloseDelayDialog(
                    current = p.state.config.closeOnBgDelaySec,
                    onPick = {
                        p.state.save(p.state.config.copy(closeOnBgDelaySec = it))
                        showCloseDelay = false
                    },
                    onDismiss = { showCloseDelay = false },
                )
            }
        }
    }

    if (p.visible("高级")) item {
        SectionTitle(L("高级"))
        // 十个开关挤在一张卡里，想找「保留客户端进程」得从头滑到尾。
        // 按用途分三组，默认只展开最常用的「关闭与断开」；搜索时全部展开，免得匹配到却看不见。
        val searching = p.visibleSections != null
        AppCard(modifier = Modifier.fillMaxWidth()) {
            SettingsGroup(
                title = L("关闭与断开"),
                summary = L("划掉任务怎么断、断开后客户端留不留"),
                expanded = searching || AppState.ADV_GROUP_CLOSE in p.state.advancedGroups,
                collapsible = !searching,
                onToggle = { p.state.toggleAdvancedGroup(AppState.ADV_GROUP_CLOSE) },
            ) {
                SettingsSwitch(
                    title = L("划掉任务即断开"),
                    summary = L("从最近任务划掉目标应用时，即使前台服务让进程还活着，也断开 VPN"),
                    icon = MiuixIcons.HorizontalSplit,
                    checked = p.state.config.disconnectOnTaskRemoved,
                    onCheckedChange = {
                        p.state.save(p.state.config.copy(disconnectOnTaskRemoved = it))
                    },
                )
                // 原来是「划掉任意目标即断开」一个开关，只有「任意」和「只认当前」两档，
                // 没法表达「全杀完才断」——issue 里抱怨划掉一个就断的，要的正是第三档。
                var showDismissPicker by remember { mutableStateOf(false) }
                SettingsActionWithArrow(
                    title = L("划掉后何时断开"),
                    summary = if (p.state.config.disconnectOnTaskRemoved) {
                        dismissModeLabel(p.state.config.dismissMode)
                    } else {
                        Lf("先打开上面的开关 · %s", dismissModeLabel(p.state.config.dismissMode))
                    },
                    icon = MiuixIcons.GridView,
                    onClick = {
                        if (p.state.config.disconnectOnTaskRemoved) showDismissPicker = true
                    },
                )
                if (showDismissPicker) {
                    DismissModeDialog(
                        current = p.state.config.dismissMode,
                        onPick = {
                            p.state.save(p.state.config.copy(dismissMode = it))
                            showDismissPicker = false
                        },
                        onDismiss = { showDismissPicker = false },
                    )
                }
                SettingsSwitch(
                    title = L("关闭后继续抑制"),
                    summary = L("外部控制模式下关闭 VPN 后观察 8 秒，客户端自己又把 VPN 拉起来时再关一次"),
                    icon = MiuixIcons.Lock,
                    checked = p.state.config.offGuard,
                    onCheckedChange = { p.state.save(p.state.config.copy(offGuard = it)) },
                )
                SettingsSwitch(
                    title = L("关闭 VPN 后保留客户端进程"),
                    summary = if (p.state.config.forceStopImmediately) {
                        L("已关闭：上面开了「直接强制停止」，进程会被杀掉，两者不能同时生效")
                    } else {
                        L("断开后让 VPN 客户端留在内存，下次打开目标应用无需冷启动，通常快 1 秒以上；") +
                            L("代价是客户端常驻后台，会多一些耗电。开了「关闭后继续抑制」时会等抑制窗口结束再预热；") +
                            L("若客户端一被唤醒就自己连上，会自动改为不再预热。")
                    },
                    icon = MiuixIcons.Pin,
                    checked = p.state.config.keepClientAlive && !p.state.config.forceStopImmediately,
                    enabled = !p.state.config.forceStopImmediately,
                    onCheckedChange = { p.state.save(p.state.config.copy(keepClientAlive = it)) },
                )
                SettingsSwitch(
                    title = L("关闭时恢复原有常驻 VPN 设置"),
                    summary = L("关闭后会自动还原你原本的「始终开启的 VPN」配置"),
                    icon = MiuixIcons.Reset,
                    checked = p.state.config.restoreOriginal,
                    onCheckedChange = { p.state.save(p.state.config.copy(restoreOriginal = it)) },
                )
                SettingsSwitch(
                    title = L("锁屏后断开 VPN"),
                    summary = L("手机锁屏超过设定时间后自动断开，省流量也省电；") +
                        L("解锁后目标应用还在运行就重新连上，默认关闭"),
                    icon = MiuixIcons.Lock,
                    checked = p.state.config.disconnectOnScreenOff,
                    onCheckedChange = {
                        p.state.save(p.state.config.copy(disconnectOnScreenOff = it))
                    },
                )
                var showScreenOffPicker by remember { mutableStateOf(false) }
                SettingsActionWithArrow(
                    title = L("锁屏断开等待时间"),
                    summary = if (p.state.config.disconnectOnScreenOff) {
                        Lf("%s 分钟后断开", p.state.config.screenOffMinutes)
                    } else {
                        Lf("先打开上面的开关 · %s 分钟", p.state.config.screenOffMinutes)
                    },
                    onClick = { if (p.state.config.disconnectOnScreenOff) showScreenOffPicker = true },
                )
                if (showScreenOffPicker) {
                    ScreenOffMinutesDialog(
                        current = p.state.config.screenOffMinutes,
                        onPick = {
                            p.state.save(p.state.config.copy(screenOffMinutes = it))
                            showScreenOffPicker = false
                        },
                        onDismiss = { showScreenOffPicker = false },
                    )
                }
            }

            SettingsGroup(
                title = L("兼容性"),
                summary = L("客户端拉不起来、关不掉时才需要动"),
                expanded = searching || AppState.ADV_GROUP_COMPAT in p.state.advancedGroups,
                collapsible = !searching,
                onToggle = { p.state.toggleAdvancedGroup(AppState.ADV_GROUP_COMPAT) },
            ) {
                SettingsSwitch(
                    title = L("锁定模式（Lockdown）"),
                    summary = L("VPN 断开时禁止一切网络访问，可能导致断网，通常无需开启"),
                    icon = MiuixIcons.Lock,
                    checked = p.state.config.lockdown,
                    onCheckedChange = { p.state.save(p.state.config.copy(lockdown = it)) },
                )
                SettingsSwitch(
                    title = L("允许短暂打开 VPN 客户端界面"),
                    summary = L("默认全程在后台启动；只有客户端不支持后台拉起时才需要打开这个开关"),
                    icon = MiuixIcons.Show,
                    checked = p.state.config.allowVpnUi,
                    onCheckedChange = { p.state.save(p.state.config.copy(allowVpnUi = it)) },
                )
                SettingsSwitch(
                    title = L("断不开时强制停止 VPN 应用"),
                    summary = L("清除设置后 VPN 仍连着（例如你手动连上的），直接结束 VPN 应用进程"),
                    icon = MiuixIcons.Delete,
                    checked = p.state.config.forceStopVpn,
                    onCheckedChange = { p.state.save(p.state.config.copy(forceStopVpn = it)) },
                )
                SettingsSwitch(
                    title = L("关闭时直接强制停止"),
                    summary = L("跳过停止广播和快捷磁贴，一步杀掉客户端进程；") +
                        L("最快，但客户端会完全退出，「保留客户端进程」随之失效"),
                    icon = MiuixIcons.Blocklist,
                    checked = p.state.config.forceStopImmediately,
                    enabled = p.state.config.forceStopVpn,
                    onCheckedChange = {
                        p.state.save(p.state.config.copy(forceStopImmediately = it))
                    },
                )
            }

            SettingsGroup(
                title = L("提示与通知"),
                summary = L("屏幕提示与系统那条常驻通知"),
                expanded = searching || AppState.ADV_GROUP_HINTS in p.state.advancedGroups,
                collapsible = !searching,
                onToggle = { p.state.toggleAdvancedGroup(AppState.ADV_GROUP_HINTS) },
            ) {
                SettingsSwitch(
                    title = L("常驻状态通知"),
                    summary = L("在通知栏显示 VPN 是否连接、命中了哪条规则"),
                    icon = MiuixIcons.Info,
                    checked = p.state.config.statusNotification,
                    onCheckedChange = { on ->
                        // 通知由本应用发，Android 13 起要先拿到运行时授权，
                        // 否则 notify 会被系统静默丢弃、开关看着开了却没东西
                        if (on) p.requestNotifyPermission()
                        p.state.save(p.state.config.copy(statusNotification = on))
                    },
                )
                SettingsSwitch(
                    title = L("显示开关提示（Toast）"),
                    summary = L("VPN 开启 / 关闭时在屏幕上弹出提示"),
                    icon = MiuixIcons.Messages,
                    checked = p.state.config.toastEnabled,
                    onCheckedChange = { p.state.save(p.state.config.copy(toastEnabled = it)) },
                )
                SettingsSwitch(
                    title = L("隐藏「始终开启的 VPN 已断开」通知"),
                    summary = L("VPN 关闭时不再显示系统那条提示；需要诊断时可临时关掉"),
                    icon = MiuixIcons.Blocklist,
                    checked = p.state.config.hideVpnNotification,
                    onCheckedChange = { p.state.save(p.state.config.copy(hideVpnNotification = it)) },
                )
            }

        }
    }

}
