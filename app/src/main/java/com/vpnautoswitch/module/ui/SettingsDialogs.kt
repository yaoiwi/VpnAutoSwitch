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
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.LauncherIcon
import com.vpnautoswitch.module.RuleConflicts
import com.vpnautoswitch.module.system.LogPolicy
import com.vpnautoswitch.module.ui.hyper.SectionTitle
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

internal fun ssidSummary(list: Set<String>, empty: String): String =
    if (list.isEmpty()) Lf("未设置 · %s", empty) else list.joinToString("、")

@Composable
internal fun SsidRuleDialog(mode: String, state: AppState, onDismiss: () -> Unit) {
    val isOn = mode == "on"
    val colors = MiuixTheme.colorScheme
    val context = LocalContext.current
    var input by remember { mutableStateOf("") }
    val list = if (isOn) state.config.wifiOn else state.config.wifiOff
    val current = state.diagnostics.currentSsid

    fun update(next: Set<String>) {
        // 同一个 SSID 不能既算「始终开」又算「始终关」，保存时按关闭优先去重
        val (cfg, dropped) = if (isOn) {
            RuleConflicts.keepWifiOn(state.config, next)
        } else {
            RuleConflicts.keepWifiOff(state.config, next)
        }
        state.save(cfg)
        if (dropped > 0) {
            Toast.makeText(
                context,
                Lf("已从另一侧名单移除 %s 个同名 Wi-Fi", dropped),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 580.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(colors.surface)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(
                text = if (isOn) L("指定 Wi-Fi 开 VPN") else L("指定 Wi-Fi 关 VPN"),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (isOn) {
                    L("连上列表里的 Wi-Fi 时立即开启 VPN，不看当前打开了哪个应用。") +
                        L("目标应用一个都不选也能用，这样就是纯粹按 Wi-Fi 开关。")
                } else {
                    L("连上列表里的 Wi-Fi 时立即关闭 VPN。离开后要不要自动恢复，由下面的开关决定。")
                },
                fontSize = 12.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = if (isOn) L("离开时断开") else L("离开后自动开"), fontSize = 14.sp)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (isOn) {
                            L("只在这些 Wi-Fi 下保持连接。断开后即使目标应用还开着，也把 VPN 关掉")
                        } else {
                            L("从这些 Wi-Fi 断开后自动把 VPN 开回来；你手动关过的那次不算")
                        },
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariantSummary,
                    )
                }
                Switch(
                    checked = if (isOn) state.config.wifiOnOnly else state.config.wifiOffResume,
                    onCheckedChange = {
                        state.save(
                            if (isOn) {
                                state.config.copy(wifiOnOnly = it)
                            } else {
                                state.config.copy(wifiOffResume = it)
                            },
                        )
                    },
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = Lf("当前 Wi-Fi：%s", current.ifEmpty { L("未连接") }),
                fontSize = 13.sp,
            )
            if (current.isNotEmpty() && !list.contains(current)) {
                AppButton(
                    text = Lf("加入「%s」", current),
                    onClick = { update(list + current) },
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            TextField(
                value = input,
                onValueChange = { input = it },
                label = L("Wi-Fi 名称，或 名称|BSSID（区分大小写）"),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = L("同名 Wi-Fi 有多个路由器时，写成 名称|BSSID 可只认指定路由器；BSSID 是路由器 MAC 地址。"),
                fontSize = 11.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                AppButton(
                    text = L("添加"),
                    onClick = {
                        val v = input.trim()
                        if (v.isNotEmpty()) {
                            update(list + v)
                            input = ""
                        }
                    },
                )
            }
            if (list.isEmpty()) {
                Text(
                    text = L("还没有添加 Wi-Fi"),
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariantSummary,
                    modifier = Modifier.padding(vertical = 10.dp),
                )
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 220.dp)) {
                    items(count = list.size) { index ->
                        val ssid = list.elementAt(index)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(text = ssid, fontSize = 14.sp)
                            AppButton(text = L("删除"), onClick = { update(list - ssid) })
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                AppButton(text = L("关闭"), onClick = onDismiss)
            }
        }
    }
}

/** 三档断开口径的显示名，设置页和对话框共用一份，免得两处措辞漂移 */
internal fun dismissModeLabel(mode: String): String = when (mode) {
    Config.DISMISS_CURRENT -> L("只断正在用的那个")
    Config.DISMISS_ALL -> L("所有目标都退出后才断")
    else -> L("划掉任意目标就断")
}

/**
 * 划掉任务后什么时候断开。
 *
 * 三档摆在一起选，比原来两个互相依赖的开关清楚：之前那个「划掉任意目标即断开」
 * 要依赖上面「划掉任务即断开」才有意义，关掉后又只剩一种行为，用户很难判断
 * 「还剩一个目标时会不会断」。
 */
@Composable
internal fun DismissModeDialog(
    current: String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val options = listOf(
        Config.DISMISS_CURRENT to L("后台挂着的目标不理会，只有划掉当前正在用的那个才断开"),
        Config.DISMISS_ANY to L("目标都在后台时，划掉其中任何一个都断开"),
        Config.DISMISS_ALL to L("少一个目标不断，直到一个目标都不剩"),
    )
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .clip(RoundedCornerShape(24.dp))
                .background(colors.surface)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(L("划掉后何时断开"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = L("同时选了多个目标时才有区别。单个目标这三种选法都一样。"),
                fontSize = 12.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(12.dp))
            options.forEach { (mode, desc) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .selectable(
                            selected = mode == current,
                            role = Role.RadioButton,
                        ) { onPick(mode) }
                        .padding(horizontal = 6.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = dismissModeLabel(mode), fontSize = 15.sp)
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = desc,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = colors.onSurfaceVariantSummary,
                        )
                    }
                    if (mode == current) {
                        Text(L("当前"), fontSize = 12.sp, color = colors.primary)
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                AppButton(text = L("取消"), onClick = onDismiss)
            }
        }
    }
}

/**
 * 锁屏断开等待时间。
 *
 * 常用档位直接列出来，省得为了一个分钟数再做个数字输入框；
 * 「亮屏重新计时」这点写在说明里，免得用户以为亮一下屏幕断开就失效了。
 */
@Composable
internal fun ScreenOffMinutesDialog(
    current: Int,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val options = listOf(5, 10, 15, 30, 60, 120)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .clip(RoundedCornerShape(24.dp))
                .background(colors.surface)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(L("锁屏后多久断开"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = L("锁屏后开始计时，到点才断开；中途亮屏会重新计时。") +
                    L("解锁后目标应用还在运行就自动连回来。"),
                fontSize = 12.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(12.dp))
            options.forEach { minutes ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .selectable(
                            selected = minutes == current,
                            role = Role.RadioButton,
                        ) { onPick(minutes) }
                        .padding(horizontal = 6.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (minutes >= 60) Lf("%s 小时", minutes / 60) else Lf("%s 分钟", minutes),
                        fontSize = 15.sp,
                    )
                    if (minutes == current) {
                        Text(L("当前"), fontSize = 12.sp, color = colors.primary)
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                AppButton(text = L("取消"), onClick = onDismiss)
            }
        }
    }
}

/**
 * 界面语言选择：默认跟随系统，也可以手动固定简体中文 / English。
 * 切换后写入本机偏好并重建 Activity，立刻以新语言显示。
 */
@Composable
internal fun LanguageDialog(
    current: String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val options = listOf(
        L10n.LANG_SYSTEM to L("跟随系统"),
        L10n.LANG_ZH to "简体中文",
        L10n.LANG_EN to "English",
    )
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .clip(RoundedCornerShape(24.dp))
                .background(colors.surface)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(L("语言"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = L("界面显示语言，默认跟随系统"),
                fontSize = 12.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(12.dp))
            options.forEach { (value, label) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .selectable(
                            selected = value == current,
                            role = Role.RadioButton,
                        ) { onPick(value) }
                        .padding(horizontal = 6.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(text = label, fontSize = 15.sp)
                    if (value == current) {
                        Text(L("当前"), fontSize = 12.sp, color = colors.primary)
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                AppButton(text = L("取消"), onClick = onDismiss)
            }
        }
    }
}

/**
 * 「退出后自动断开」的等待时间选择。
 *
 * 退到后台后要连续离开屏幕这么久才断开，期间回到前台会清零重计。
 * 选项按常用档位给出，不做自由输入——这个值太短会在分屏/小窗场景误断。
 */
@Composable
internal fun CloseDelayDialog(
    current: Int,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val options = listOf(3, 5, 10, 15, 30, 60)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .clip(RoundedCornerShape(24.dp))
                .background(colors.surface)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(L("断开等待时间"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = L("目标应用退到后台后等待多久才断开；期间切回应用会取消本次计时。分屏、小窗、画中画仍算在用。"),
                fontSize = 12.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(10.dp))
            options.forEach { sec ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .selectable(
                            selected = sec == current,
                            role = Role.RadioButton,
                        ) { onPick(sec) }
                        .padding(horizontal = 6.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(text = Lf("%s 秒", sec), fontSize = 15.sp)
                    if (sec == current) {
                        Text(L("当前"), fontSize = 12.sp, color = colors.primary)
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                AppButton(text = L("取消"), onClick = onDismiss)
            }
        }
    }
}
