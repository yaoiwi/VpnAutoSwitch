package com.vpnautoswitch.module.ui

import android.content.ClipboardManager
import android.content.Context

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vpnautoswitch.module.VpnRule
import com.vpnautoswitch.module.system.SchedulePolicy
import java.util.Calendar
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

// 规则组相关的弹窗：应用清单、改名输入框、Wi-Fi 条件

/** 规则组的目标应用列表：点一个应用进入它的网络条件设置 */
@Composable
internal fun RuleAppListDialog(
    state: AppState,
    rule: VpnRule,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val apps = rule.targets.sortedBy { state.labelOf(it) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 600.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(colors.surface)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(
                text = Lf("%s · 应用设置", rule.displayName()),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = L("点开应用可以单独设置网络条件，或恢复跟随全局。"),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (apps.isEmpty()) {
                Text(
                    text = L("这一组还没有选择目标应用。"),
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariantSummary,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                ) {
                    apps.forEach { pkg ->
                        val icon = rememberAppIcon(pkg)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .semantics { role = Role.Button }
                                .clickable { onPick(pkg) }
                                .padding(horizontal = 4.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (icon != null) {
                                Image(
                                    bitmap = icon,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(9.dp)),
                                )
                                Spacer(modifier = Modifier.size(10.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = state.labelOf(pkg), fontSize = 14.sp)
                                Text(
                                    text = pkg,
                                    fontSize = 11.sp,
                                    color = colors.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            AppButton(text = L("关闭"), onClick = onDismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun TextInputDialog(
    title: String,
    label: String,
    initial: String,
    hint: String = "",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    var value by remember { mutableStateOf(initial) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .clip(RoundedCornerShape(24.dp))
                .background(colors.surface)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(text = title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            if (hint.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(text = hint, fontSize = 12.sp, color = colors.onSurfaceVariantSummary)
            }
            Spacer(modifier = Modifier.height(12.dp))
            TextField(
                value = value,
                onValueChange = { value = it },
                label = label,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                AppButton(text = L("取消"), onClick = onDismiss)
                Spacer(modifier = Modifier.size(8.dp))
                AppButton(text = L("保存"), onClick = { onConfirm(value.trim()) })
            }
        }
    }
}

/**
 * 组的 Wi-Fi 条件。
 *
 * 只做「连上这些 Wi-Fi 时才用这一组」，不提供扫描列表：普通 App 没有定位权限，
 * 读不到周围的 SSID，能拿到的只有模块写到 Settings 里的当前那一个。
 */
@Composable
internal fun RuleWifiDialog(
    state: AppState,
    rule: VpnRule,
    onDismiss: () -> Unit,
    onSave: (Set<String>) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    var list by remember(rule.id) { mutableStateOf(rule.wifiOn) }
    var input by remember { mutableStateOf("") }
    val current = state.diagnostics.currentSsid

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 600.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(colors.surface)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(text = L("只在特定 Wi-Fi 下用这一组"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = L("不填就是任何网络下都算。填了之后只有连上这些 Wi-Fi 时这一组才会被选中——") +
                    L("比如「连上家里的 Wi-Fi 就走旁路由」。"),
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(text = Lf("当前 Wi-Fi：%s", current.ifEmpty { L("未连接") }), fontSize = 13.sp)
            if (current.isNotEmpty() && current !in list) {
                Spacer(modifier = Modifier.height(6.dp))
                AppButton(text = Lf("加入「%s」", current), onClick = { list = list + current })
            }
            Spacer(modifier = Modifier.height(8.dp))
            TextField(
                value = input,
                onValueChange = { input = it },
                label = L("手动输入 Wi-Fi 名称（区分大小写）"),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                AppButton(
                    text = L("添加"),
                    onClick = {
                        val v = input.trim()
                        if (v.isNotEmpty()) {
                            list = list + v
                            input = ""
                        }
                    },
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Column(modifier = Modifier.heightIn(max = 220.dp)) {
                list.forEach { ssid ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = ssid, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Text(
                            text = L("移除"),
                            fontSize = 12.sp,
                            color = colors.error,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .semantics { role = Role.Button }
                                .clickable { list = list - ssid }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                AppButton(text = L("取消"), onClick = onDismiss)
                Spacer(modifier = Modifier.size(8.dp))
                AppButton(text = L("保存"), onClick = { onSave(list) })
            }
        }
    }
}

/**
 * 规则组的时段生效。
 *
 * 和全局「按时段自动开关」是两回事：那个是开/关 VPN 的闸门，这里只决定
 * 「这段时间默认用哪一组」。窗口内没有应用、Wi-Fi 明确命中时，这一组会被选中。
 */
@Composable
internal fun RuleScheduleDialog(
    rule: VpnRule,
    onDismiss: () -> Unit,
    onSave: (Boolean, Int, Int, Set<Int>) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    var enabled by remember(rule.id) { mutableStateOf(rule.scheduleEnabled) }
    var startText by remember(rule.id) { mutableStateOf(SchedulePolicy.format(rule.scheduleStart)) }
    var endText by remember(rule.id) { mutableStateOf(SchedulePolicy.format(rule.scheduleEnd)) }
    var days by remember(rule.id) { mutableStateOf(rule.scheduleDays) }
    var timeError by remember(rule.id) { mutableStateOf(false) }
    val dayLabels = listOf(
        L("周日") to Calendar.SUNDAY, L("周一") to Calendar.MONDAY, L("周二") to Calendar.TUESDAY,
        L("周三") to Calendar.WEDNESDAY, L("周四") to Calendar.THURSDAY, L("周五") to Calendar.FRIDAY,
        L("周六") to Calendar.SATURDAY,
    )

    fun save() {
        val start = SchedulePolicy.parse(startText)
        val end = SchedulePolicy.parse(endText)
        if (start == null || end == null) {
            timeError = true
            return
        }
        onSave(enabled, start, end, days)
        onDismiss()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 620.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(colors.surface)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(
                text = Lf("%s · 时段生效", rule.displayName()),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = L("在这段时间内优先用这一组；Wi-Fi 条件和本组应用命中仍然优先。") +
                    L("和全局「按时段自动开关」独立：全局管开不开，这里管用哪组。"),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(L("启用时段"), fontSize = 14.sp, modifier = Modifier.weight(1f))
                Switch(checked = enabled, onCheckedChange = { enabled = it })
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(L("开始时间（HH:mm）"), fontSize = 12.sp, color = colors.onSurfaceVariantSummary)
            TextField(
                value = startText,
                onValueChange = { startText = it; timeError = false },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(L("结束时间（HH:mm，早于开始表示跨午夜）"), fontSize = 12.sp, color = colors.onSurfaceVariantSummary)
            TextField(
                value = endText,
                onValueChange = { endText = it; timeError = false },
                modifier = Modifier.fillMaxWidth(),
            )
            if (timeError) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = L("时间格式不对，请填 HH:mm，例如 09:00"),
                    fontSize = 12.sp,
                    color = colors.error,
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(L("生效的星期（一个都不选 = 每天）"), fontSize = 12.sp, color = colors.onSurfaceVariantSummary)
            Spacer(modifier = Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                dayLabels.forEach { (label, value) ->
                    val on = value in days
                    AppButton(
                        text = if (on) "✓$label" else label,
                        onClick = { days = if (on) days - value else days + value },
                        modifier = Modifier.weight(1f).padding(horizontal = 1.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                AppButton(text = L("取消"), onClick = onDismiss, modifier = Modifier.weight(1f))
                AppButton(text = L("保存"), onClick = { save() }, modifier = Modifier.weight(1f))
            }
        }
    }
}

/**
 * 导入单组规则：粘贴别人分享的导出文本，生成一个新组。
 *
 * 只认 [ruleGroupExportText] 的格式（中英文均可），没有口令或全局配置可导入。
 */
@Composable
internal fun RuleImportDialog(
    onDismiss: () -> Unit,
    onImport: (VpnRule) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 620.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(colors.surface)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(text = L("导入规则组"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = L("把另一台设备导出的「规则组导出」文本粘贴进来，会新建一个规则组（不会覆盖已有的组）。"),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                AppButton(
                    text = L("从剪贴板粘贴"),
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        if (clip.isNotEmpty()) {
                            text = clip
                            error = ""
                        }
                    },
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            TextField(
                value = text,
                onValueChange = {
                    text = it
                    error = ""
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 260.dp),
            )
            if (error.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(text = error, fontSize = 12.sp, color = colors.error)
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                AppButton(text = L("取消"), onClick = onDismiss)
                Spacer(modifier = Modifier.size(8.dp))
                AppButton(
                    text = L("导入"),
                    enabled = text.isNotBlank(),
                    onClick = {
                        val rule = parseRuleGroupExport(text)
                        if (rule == null) {
                            error = L("没有识别到规则组导出文本（至少需要客户端包名）")
                        } else {
                            onImport(rule)
                        }
                    },
                )
            }
        }
    }
}
