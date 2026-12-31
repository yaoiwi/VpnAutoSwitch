package com.vpnautoswitch.module.ui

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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.system.RuleSimulator
import com.vpnautoswitch.module.system.SchedulePolicy
import com.vpnautoswitch.module.system.SimGate
import com.vpnautoswitch.module.system.SimInput
import java.util.Calendar
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 规则模拟器：给定前台应用、Wi-Fi、网络与时间，推演会命中哪条规则。
 *
 * 结果完全由纯函数 [RuleSimulator] 计算，和真实引擎的判定顺序一致，
 * 但不会真的去开关 VPN。
 */
@Composable
internal fun RuleSimulatorDialog(
    state: AppState,
    onDismiss: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val cfg: Config = state.config
    val nowCal = remember {
        Calendar.getInstance().apply {
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
    }
    var foreground by remember { mutableStateOf<String?>(null) }
    var appQuery by remember { mutableStateOf("") }
    var transport by remember { mutableStateOf(1) }
    var ssid by remember { mutableStateOf(state.diagnostics.currentSsid) }
    var charging by remember { mutableStateOf(true) }
    var batteryText by remember { mutableStateOf("80") }
    var timeText by remember {
        mutableStateOf(
            SchedulePolicy.format(nowCal.get(Calendar.HOUR_OF_DAY) * 60 + nowCal.get(Calendar.MINUTE))
        )
    }
    var days by remember { mutableStateOf(setOf(nowCal.get(Calendar.DAY_OF_WEEK))) }

    val dayLabels = listOf(
        L("周日") to Calendar.SUNDAY, L("周一") to Calendar.MONDAY, L("周二") to Calendar.TUESDAY,
        L("周三") to Calendar.WEDNESDAY, L("周四") to Calendar.THURSDAY, L("周五") to Calendar.FRIDAY,
        L("周六") to Calendar.SATURDAY,
    )
    val minute = SchedulePolicy.parse(timeText)
    val day = days.firstOrNull() ?: nowCal.get(Calendar.DAY_OF_WEEK)
    val battery = batteryText.toIntOrNull()?.coerceIn(0, 100) ?: 80
    // 时间填错时不推演、直接提示错误，别把非法输入悄悄当成 00:00 去算
    val outcome = remember(cfg, foreground, transport, ssid, charging, battery, minute, day) {
        minute?.let {
            RuleSimulator.simulate(
                cfg,
                SimInput(
                    foreground = foreground,
                    // 只把用户选中的前台应用当作「在场」；把配置里所有目标应用都当成活着的话，
                    // 无论选什么都恒命中「目标应用」，模拟器就失去意义了
                    alive = foreground?.let { fg -> setOf(fg) } ?: emptySet(),
                    ssid = ssid.takeIf { s -> s.isNotBlank() },
                    transport = transport,
                    charging = charging,
                    batteryLevel = battery,
                    dayOfWeek = day,
                    minuteOfDay = it,
                ),
            )
        }
    }
    val matches = remember(appQuery, state.apps) {
        val q = appQuery.trim().lowercase()
        state.apps
            .asSequence()
            .filter { q.isEmpty() || it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
            .take(8)
            .toList()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 680.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(colors.surface)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(L("规则模拟器"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                L("按引擎的判定顺序推演，不会真的开关 VPN。用来确认「这个应用/这个时间到底用不用这一组」。"),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(10.dp))

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
            ) {
                // 前台应用
                Text(L("前台应用（可选）"), fontSize = 12.sp, color = colors.onSurfaceVariantSummary)
                if (foreground != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = Lf("已选：%s", state.labelOf(foreground!!)),
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = L("清除"),
                            fontSize = 12.sp,
                            color = colors.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .semantics { role = Role.Button }
                                .clickable { foreground = null }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                TextField(
                    value = appQuery,
                    onValueChange = { appQuery = it },
                    label = L("搜索应用名或包名"),
                    modifier = Modifier.fillMaxWidth(),
                )
                matches.forEach { app ->
                    Text(
                        text = "${app.label} · ${app.packageName}",
                        fontSize = 12.sp,
                        color = colors.onSurfaceVariantSummary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                foreground = app.packageName
                                appQuery = ""
                            }
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))

                // 网络
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(L("网络类型"), fontSize = 13.sp, modifier = Modifier.weight(1f))
                    AppButton(
                        text = if (transport == 1) "✓Wi-Fi" else "Wi-Fi",
                        onClick = { transport = 1 },
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    AppButton(
                        text = if (transport == 2) "✓移动数据" else "移动数据",
                        onClick = { transport = 2 },
                    )
                }
                if (transport == 1) {
                    Spacer(modifier = Modifier.height(6.dp))
                    TextField(
                        value = ssid,
                        onValueChange = { ssid = it },
                        label = L("Wi-Fi 名称（可留空）"),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))

                // 电量与充电
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(L("正在充电"), fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Switch(checked = charging, onCheckedChange = { charging = it })
                }
                Spacer(modifier = Modifier.height(6.dp))
                TextField(
                    value = batteryText,
                    onValueChange = { v -> batteryText = v.filter { it.isDigit() }.take(3) },
                    label = L("电量 %"),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(8.dp))

                // 时间与星期
                TextField(
                    value = timeText,
                    onValueChange = { timeText = it },
                    label = L("时间（HH:mm）"),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    dayLabels.forEach { (label, value) ->
                        val on = value in days
                        AppButton(
                            text = if (on) "✓$label" else label,
                            // 单选语义：点已选中的那天保持选中，别让「一天都没选」被悄悄当成今天
                            onClick = { if (!on) days = setOf(value) },
                            modifier = Modifier.weight(1f).padding(horizontal = 1.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))

                // 结果
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.surfaceContainerHigh)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    if (outcome == null) {
                        Text(
                            text = L("时间格式不对，请填 HH:mm，例如 09:00"),
                            fontSize = 13.sp,
                            color = colors.error,
                        )
                    } else {
                        Text(
                            text = Lf("结论：%s", DiagnosticsPolicy.ruleLabel(outcome.rule)),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = diagText(outcome.detail),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = colors.onSurfaceVariantSummary,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        outcome.steps.dropLast(1).forEach { step ->
                            Text(
                                text = "✓ " + gateLabel(step.gate),
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = colors.onSurfaceVariantSummary,
                            )
                        }
                        Text(
                            text = "→ " + gateLabel(outcome.steps.last().gate),
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = colors.primary,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                AppButton(text = L("关闭"), onClick = onDismiss)
            }
        }
    }
}

private fun gateLabel(gate: SimGate): String = when (gate) {
    SimGate.ENABLED -> L("模块已启用且已选客户端")
    SimGate.DISABLED -> L("模块已关闭或未选择客户端")
    SimGate.PAUSED -> L("自动联动已暂停")
    SimGate.WIFI_OFF -> L("命中 Wi-Fi 关闭规则")
    SimGate.LOW_BATTERY -> L("电量偏低，保持断开")
    SimGate.CHARGE_ONLY -> L("未在充电（仅充电时自动连接）")
    SimGate.SCHEDULE_OUTSIDE -> L("不在全局时段窗口内")
    SimGate.OFF_TARGET -> L("命中「打开即关闭」")
    SimGate.WIFI_ON -> L("命中指定 Wi-Fi 开启规则")
    SimGate.GLOBAL_SCHEDULE -> L("命中全局时段开启窗口")
    SimGate.GROUP_SCHEDULE -> L("命中规则组时段窗口")
    SimGate.NETWORK_DISABLED -> L("当前网络类型已停用自动开关")
    SimGate.MANUAL_OFF -> L("被手动关闭压住")
    SimGate.TARGET -> L("命中目标应用")
    SimGate.IDLE -> L("没有触发条件，保持空闲")
}
