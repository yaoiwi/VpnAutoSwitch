package com.vpnautoswitch.module.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.ExternalTokens
import com.vpnautoswitch.module.system.LaunchProbeRecord
import com.vpnautoswitch.module.system.SchedulePolicy
import java.util.Calendar
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 时段触发编辑。
 *
 * 起止时间用 HH:mm 输入，星期用七个开关，跨午夜（起点晚于终点）界面上给出说明。
 * 全部写回 Config 由 AppState.save 落盘，模块下次读配置即可生效。
 */
@Composable
internal fun ScheduleDialog(state: AppState, onDismiss: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val cfg = state.config
    var enabled by remember { mutableStateOf(cfg.scheduleEnabled) }
    var startText by remember { mutableStateOf(SchedulePolicy.format(cfg.scheduleStart)) }
    var endText by remember { mutableStateOf(SchedulePolicy.format(cfg.scheduleEnd)) }
    var offOutside by remember { mutableStateOf(cfg.scheduleOffOutside) }
    var days by remember { mutableStateOf(cfg.scheduleDays) }
    val dayLabels = listOf(L("周日") to Calendar.SUNDAY, L("周一") to Calendar.MONDAY, L("周二") to Calendar.TUESDAY,
        L("周三") to Calendar.WEDNESDAY, L("周四") to Calendar.THURSDAY, L("周五") to Calendar.FRIDAY, L("周六") to Calendar.SATURDAY)

    fun save() {
        val start = SchedulePolicy.parse(startText)
        val end = SchedulePolicy.parse(endText)
        if (start == null || end == null) return
        state.save(
            cfg.copy(
                scheduleEnabled = enabled,
                scheduleStart = start,
                scheduleEnd = end,
                scheduleOffOutside = offOutside,
                scheduleDays = days,
            ),
        )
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
            Text(L("按时段自动开关"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(
                L("在设定时段内自动连接 VPN，不用打开目标应用。可作为纯时段触发，也可叠加在应用规则上。"),
                fontSize = 12.sp, color = colors.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(12.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(L("启用时段触发"), fontSize = 14.sp, modifier = Modifier.weight(1f))
                Switch(checked = enabled, onCheckedChange = { enabled = it })
            }
            Spacer(Modifier.height(10.dp))

            Text(L("开始时间（HH:mm）"), fontSize = 12.sp, color = colors.onSurfaceVariantSummary)
            TextField(value = startText, onValueChange = { startText = it }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Text(L("结束时间（HH:mm，早于开始表示跨午夜）"), fontSize = 12.sp, color = colors.onSurfaceVariantSummary)
            TextField(value = endText, onValueChange = { endText = it }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp))

            Text(L("生效的星期（一个都不选 = 每天）"), fontSize = 12.sp, color = colors.onSurfaceVariantSummary)
            Spacer(Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                dayLabels.forEach { (label, value) ->
                    val on = value in days
                    AppButton(
                        text = if (on) "✓$label" else label,
                        onClick = {
                            days = if (on) days - value else days + value
                        },
                        modifier = Modifier.weight(1f).padding(horizontal = 1.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    L("离开时段就断开"),
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = offOutside, onCheckedChange = { offOutside = it })
            }
            Text(
                L("打开后变成「只在这个时段用」：出窗口的那一刻就断开，哪怕目标应用还开着。"),
                fontSize = 11.sp, color = colors.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(14.dp))

            Row(modifier = Modifier.fillMaxWidth()) {
                AppButton(text = L("取消"), onClick = onDismiss, modifier = Modifier.weight(1f))
                Spacer(Modifier.height(0.dp))
                AppButton(text = L("保存"), onClick = { save() }, modifier = Modifier.weight(1f))
            }
        }
    }
}

/**
 * 低电量保护编辑。
 *
 * 一个开关 + 一个阈值（加减按钮调，5%~50%）。滞回和「充电即恢复」是引擎的固定行为，
 * 界面上说明清楚，不暴露成配置，避免用户设出「阈值 50、滞回后 55」这类越界组合。
 */
@Composable
internal fun BatteryDialog(state: AppState, onDismiss: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val cfg = state.config
    var enabled by remember { mutableStateOf(cfg.batteryLowEnabled) }
    var threshold by remember { mutableIntStateOf(cfg.batteryLowThreshold) }

    fun save() {
        state.save(
            cfg.copy(
                batteryLowEnabled = enabled,
                batteryLowThreshold = threshold,
            ),
        )
        onDismiss()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 520.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(colors.surface)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(L("低电量自动断开"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(
                L("电量偏低且没在充电时自动断开 VPN，帮你省电。电量回升或插上充电器后恢复。"),
                fontSize = 12.sp, color = colors.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(12.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(L("启用低电量保护"), fontSize = 14.sp, modifier = Modifier.weight(1f))
                Switch(checked = enabled, onCheckedChange = { enabled = it })
            }
            Spacer(Modifier.height(14.dp))

            Text(Lf("触发电量：≤ %s%%", threshold), fontSize = 14.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                Lf("电量降到这个数值以下就断开；回升到 %s%% 以上才恢复，避免在临界点反复开关。", threshold + 5),
                fontSize = 11.sp, color = colors.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                AppButton(
                    text = "－",
                    onClick = { threshold = (threshold - 5).coerceIn(5, 50) },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.height(0.dp))
                AppButton(
                    text = "＋",
                    onClick = { threshold = (threshold + 5).coerceIn(5, 50) },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(16.dp))

            Row(modifier = Modifier.fillMaxWidth()) {
                AppButton(text = L("取消"), onClick = onDismiss, modifier = Modifier.weight(1f))
                Spacer(Modifier.height(0.dp))
                AppButton(text = L("保存"), onClick = { save() }, modifier = Modifier.weight(1f))
            }
        }
    }
}

/**
 * Tasker / MacroDroid 外部控制口令。
 *
 * 留空表示不修改（首次设置时留空则保持关闭）。设置后第三方广播必须带 external_token
 * extra 才会被转发；配置里只保存口令的 SHA-256 摘要，不回显原文。
 */
@Composable
internal fun ExternalControlDialog(state: AppState, onDismiss: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    var token by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val hadToken = state.config.externalTokenHash.isNotEmpty()
    val context = LocalContext.current

    fun copied() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("external_token", token.trim()))
        Toast.makeText(context, L("口令已复制"), Toast.LENGTH_SHORT).show()
    }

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
            Text(L("Tasker 外部控制"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(
                L("设置一个口令后，Tasker / MacroDroid 发送广播即可开关 VPN。") +
                    L("口令为空时外部控制关闭，任何外部广播都不会被接受。") +
                    L("口令只在本机保存摘要，不保存原文；设置后在下方输入新口令即可覆盖，留空保存则保持不变。"),
                fontSize = 12.sp, color = colors.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(12.dp))
            TextField(
                value = token,
                onValueChange = { token = it },
                modifier = Modifier.fillMaxWidth(),
                visualTransformation = if (visible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (visible) L("隐藏口令") else L("显示口令"),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .semantics { role = Role.Button }
                        .clickable { visible = !visible }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
                Text(
                    text = L("复制口令"),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (token.isEmpty()) colors.onSurfaceVariantSummary else colors.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .semantics { role = Role.Button }
                        .clickable(enabled = token.isNotEmpty()) { copied() }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
                if (hadToken) {
                    Text(
                        text = L("清除口令"),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.error,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .semantics { role = Role.Button }
                            .clickable {
                                state.save(state.config.copy(externalTokenHash = ""))
                                Toast.makeText(context, L("已关闭外部控制"), Toast.LENGTH_SHORT).show()
                                onDismiss()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                L("广播：com.vpnautoswitch.module.action.EXTERNAL_ON / EXTERNAL_OFF / EXTERNAL_QUERY / EXTERNAL_PAUSE / EXTERNAL_RESUME / EXTERNAL_SWITCH_GROUP\n") +
                    L("extra：external_token = <上方口令>；切换规则组时再加 group = <规则组 id 或名称>，留空或 auto 恢复自动切组\n") +
                    L("状态变化会发 com.vpnautoswitch.action.VPN_STATE_CHANGED（state_on / state_rule / state_since / state_paused；设置口令后另带 state_pkg / state_reason / state_group / state_group_name / state_forced_group / state_charging / state_battery / state_sig）。"),
                fontSize = 11.sp, color = colors.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                AppButton(text = L("取消"), onClick = onDismiss, modifier = Modifier.weight(1f))
                AppButton(
                    text = L("保存"),
                    onClick = {
                        val trimmed = token.trim()
                        if (trimmed.isNotEmpty()) {
                            state.save(
                                state.config.copy(
                                    externalTokenHash = ExternalTokens.hash(trimmed),
                                ),
                            )
                            Toast.makeText(context, L("已保存"), Toast.LENGTH_SHORT).show()
                        } else if (!hadToken) {
                            Toast.makeText(context, L("口令为空，外部控制仍处于关闭状态"), Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, L("未修改口令"), Toast.LENGTH_SHORT).show()
                        }
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * 客户端启动方式探测结果。
 *
 * 用户先点「开始探测」，再去客户端手动连一次，回来点「读取结果」。探测到的
 * action 若能提取出后缀，就存进配置，下次自动连接会优先用它。
 */
@Composable
internal fun ProbeDialog(state: AppState, onDismiss: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val pkg = state.config.vpnPackage
    val context = LocalContext.current
    var result by remember { mutableStateOf<LaunchProbeRecord?>(state.readProbeResult(pkg)) }
    var probing by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = {
            state.stopProbe()
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .clip(RoundedCornerShape(24.dp))
                .background(colors.surface)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(L("探测客户端启动方式"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(
                L("有些客户端的启动入口不是默认的 START_CLASH。点开始探测后，切到客户端手动连接一次，再回来读结果。"),
                fontSize = 12.sp, color = colors.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                AppButton(
                    text = if (probing) L("重新探测") else L("开始探测"),
                    onClick = {
                        state.startProbe(pkg)
                        probing = true
                        Toast.makeText(context, L("已开始探测，请切到客户端手动连接一次"), Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f),
                    enabled = pkg.isNotEmpty(),
                )
                AppButton(
                    text = L("读取结果"),
                    onClick = { result = state.readProbeResult(pkg) },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(12.dp))
            val suffix = result?.let { LaunchProbeRecord.startSuffixOf(it) }
            Text(
                when {
                    result == null -> L("还没有探测结果")
                    suffix != null -> Lf("探测到的启动入口：%s\n可用后缀：%s", result!!.action, suffix)
                    else -> Lf("探测到 %s，但它不属于当前客户端，无法作为启动入口", result!!.action)
                },
                fontSize = 12.sp, color = colors.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                AppButton(
                    text = L("关闭"),
                    onClick = {
                        state.stopProbe()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                )
                AppButton(
                    text = L("完成"),
                    onClick = {
                        // 探测结果由模块侧 ExternalControl 直接读取，无需改写配置
                        Toast.makeText(context, L("下次自动连接会优先用探测到的入口"), Toast.LENGTH_SHORT).show()
                        state.stopProbe()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                    enabled = suffix != null,
                )
            }
        }
    }
}
