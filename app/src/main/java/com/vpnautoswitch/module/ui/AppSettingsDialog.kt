package com.vpnautoswitch.module.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vpnautoswitch.module.Config
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 单个应用的网络条件。
 *
 * 全局的两个开关仍是默认值，这里只给「这个应用不一样」的场景留出口：
 * 下载工具只在 Wi-Fi 下连、银行类在移动数据下也要连，都是很具体的诉求。
 */
@Composable
internal fun AppSettingsDialog(state: AppState, pkg: String, onDismiss: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val current = state.config.networkModeOf(pkg)
    val follow = buildString {
        append("Wi-Fi ")
        append(if (state.config.allowWifi) L("允许") else L("禁止"))
        append(L(" · 移动数据 "))
        append(if (state.config.allowMobile) L("允许") else L("禁止"))
    }
    val options = listOf(
        Triple(Config.NET_FOLLOW, L("跟随全局"), follow),
        Triple(Config.NET_WIFI, L("仅 Wi-Fi 下生效"), L("移动数据下打开它不会连 VPN")),
        Triple(Config.NET_MOBILE, L("仅移动数据下生效"), L("Wi-Fi 下打开它不会连 VPN")),
        Triple(Config.NET_ANY, L("所有网络下生效"), L("不受全局开关限制，任何网络都连")),
    )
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text(
                text = state.labelOf(pkg),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = L("只影响这一个应用，其它应用仍按全局设置走。"),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(10.dp))
            options.forEach { (mode, title, summary) ->
                val selected = mode == current
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .selectable(selected = selected, role = Role.RadioButton) {
                            val next = if (mode == Config.NET_FOLLOW) {
                                state.config.networkOverride - pkg
                            } else {
                                state.config.networkOverride + (pkg to mode)
                            }
                            state.save(state.config.copy(networkOverride = next))
                            onDismiss()
                        }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            fontSize = 14.sp,
                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                        )
                        Text(
                            text = summary,
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariantSummary,
                            modifier = Modifier.padding(top = 1.dp),
                        )
                    }
                    if (selected) {
                        Text(text = "✓", fontSize = 15.sp, color = colors.primary)
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            AppButton(text = L("关闭"), onClick = onDismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}
