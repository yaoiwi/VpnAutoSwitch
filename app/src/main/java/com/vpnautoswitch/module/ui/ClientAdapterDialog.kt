package com.vpnautoswitch.module.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vpnautoswitch.module.apps.AppsRepository
import com.vpnautoswitch.module.system.ExternalControl
import com.vpnautoswitch.module.system.RuntimeDiagnostics
import kotlinx.coroutines.delay
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal data class ClientTest(
    val at: Long = 0L,
    val packageName: String = "",
    val mode: String = "",
    val status: String = "",
    val detail: String = "",
) {
    companion object {
        fun load(context: Context): ClientTest? = try {
            Settings.Secure.getString(
                context.contentResolver,
                RuntimeDiagnostics.CLIENT_TEST_KEY,
            )?.let { raw ->
                JSONObject(raw).let { o ->
                    ClientTest(
                        at = o.optLong("at", 0L),
                        packageName = o.optString("vpnPackage").orEmpty(),
                        mode = o.optString("mode").orEmpty(),
                        status = o.optString("status").orEmpty(),
                        detail = o.optString("detail").orEmpty(),
                    )
                }
            }
        } catch (t: Throwable) {
            null
        }
    }
}

@Composable
internal fun ClientAdapterDialog(state: AppState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val colors = MiuixTheme.colorScheme
    // 默认组 + 各启用规则组用到的客户端去重，允许逐组检测/测试启动方式
    val defaultPkg = state.config.vpnPackage
    val clientChoices = remember(state.config) {
        buildList {
            if (defaultPkg.isNotEmpty()) add(defaultPkg to L("默认"))
            state.config.rules.filter { it.enabled && it.vpnPackage.isNotEmpty() }
                .forEach { rule ->
                    if (none { it.first == rule.vpnPackage }) {
                        add(rule.vpnPackage to rule.displayName())
                    }
                }
        }
    }
    var selectedPkg by remember { mutableStateOf(defaultPkg) }
    LaunchedEffect(defaultPkg) { selectedPkg = defaultPkg }
    val pkg = selectedPkg
    val inspection = remember(pkg) { AppsRepository.inspectVpn(context, pkg) }
    val test = state.clientTest?.takeIf { it.packageName == pkg }
    // 清除记忆后要立刻刷新显示：固定值存在 Settings.Secure 里，不重建 remember 就还是旧值
    var refreshKey by remember { mutableIntStateOf(0) }
    val remembered = remember(pkg, test?.at, refreshKey) {
        if (pkg.isEmpty()) null else ExternalControl.modeOfFresh(context, pkg)
    }
    // 手动测过的那次会固定下来，自动连接不再改写；界面上要说清楚，否则
    // 用户会以为「记住的方式」还会自己变
    val pinState = remember(pkg, test?.at, refreshKey) {
        if (pkg.isEmpty()) null else ExternalControl.pinState(context, pkg)
    }
    // 过期之后 pinnedMode 会返回 null，引擎回到「重新学」；界面不能因此显示「未记忆」，
    // 那会让人以为从来没固定过。过期单独说一句，见下面的 InfoRow。
    val pinned = pinState?.takeIf { !it.stale }?.mode

    LaunchedEffect(Unit) { state.refreshClientTest() }
    LaunchedEffect(state.clientTest?.status) {
        var attempts = 0
        while (state.clientTest?.status == "running" && attempts < 40) {
            delay(500)
            state.refreshClientTest()
            attempts++
        }
        if (state.clientTest?.status == "running") {
            state.markClientTestTimeout()
        }
    }

    val hasService = inspection?.hasVpnService == true
    val hasExternal = inspection?.hasExternalStart == true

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
            Text(text = L("客户端适配"), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = L("检测启动方式并做一次真实测试。测试前请先断开当前 VPN；外部控制可能短暂打开客户端界面。"),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Spacer(modifier = Modifier.height(10.dp))

            LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                item {
                    if (clientChoices.size > 1) {
                        Text(
                            text = L("选择要测试的客户端（默认组 / 规则组）"),
                            fontSize = 12.sp,
                            color = colors.onSurfaceVariantSummary,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        clientChoices.forEach { (choicePkg, groupLabel) ->
                            AppButton(
                                text = "${if (choicePkg == pkg) "● " else "○ "}$groupLabel · ${state.labelOf(choicePkg)}",
                                onClick = { selectedPkg = choicePkg },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    InfoRow(L("当前客户端"), if (pkg.isEmpty()) L("未选择") else state.labelOf(pkg))
                    InfoRow(L("包名"), pkg.ifEmpty { "—" })
                    InfoRow(
                        "VpnService",
                        when {
                            inspection == null -> L("无法查询")
                            inspection.hasVpnService -> inspection.vpnServiceName ?: L("已声明")
                            else -> L("未声明")
                        },
                        inspection?.hasVpnService,
                    )
                    InfoRow(
                        L("外部控制入口"),
                        if (hasExternal) L("可用") else L("不可用"),
                        hasExternal,
                    )
                    InfoRow(
                        L("快捷磁贴"),
                        if (inspection?.hasQuickTile == true) L("已声明") else L("未声明"),
                        inspection?.hasQuickTile,
                    )
                    InfoRow(
                        when {
                            pinState?.stale == true -> L("当前方式（已过期）")
                            pinned != null -> L("当前方式（手动固定）")
                            else -> L("当前记忆方式")
                        },
                        when {
                            pinState?.stale == true ->
                                Lf("%s · 客户端升级过，需要重新测一次", modeLabel(pinState.mode))
                            else -> remembered?.let { modeLabel(it) } ?: L("未记忆")
                        },
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = Lf("建议：%s", recommendation(pkg, inspection)),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.primary,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = L("测试结果"),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = when (test?.status) {
                            "running" -> L("测试中，最多等待 15 秒…")
                            "success" -> Lf("成功：%s · %s", modeLabel(test.mode), test.detail)
                            "failure" -> Lf("失败：%s", test.detail)
                            "idle" -> test.detail
                            else -> L("尚未测试")
                        },
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = if (test?.status == "failure") {
                            colors.error
                        } else {
                            colors.onSurfaceVariantSummary
                        },
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            // 和「状态诊断」统一：两行两列等宽，避免长文案按钮挤在一起
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppButton(
                    text = L("测试外部控制"),
                    onClick = { state.testClient("activity", pkg) },
                    modifier = Modifier.weight(1f),
                )
                AppButton(
                    text = L("测试 VpnService"),
                    onClick = { state.testClient("service", pkg) },
                    modifier = Modifier.weight(1f),
                )
            }
            // 两行之间留空，否则上下两排按钮会贴成一整块
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppButton(
                    text = L("清除记忆"),
                    onClick = {
                        state.forgetClientMode(pkg)
                        refreshKey++
                    },
                    modifier = Modifier.weight(1f),
                )
                AppButton(
                    text = L("关闭"),
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
            }
            if (hasExternal && !state.config.allowVpnUi) {
                Text(
                    text = L("外部控制可能短暂打开客户端界面；若自动连接仍失败，请在「高级」开启「允许短暂打开 VPN 客户端界面」。"),
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = colors.onSurfaceVariantSummary,
                )
            }
            if (!hasExternal && hasService && !state.config.allowVpnUi) {
                Text(
                    text = L("这个客户端没有外部控制入口，不影响自动连接：模块走 always-on / VpnService 拉起；") +
                        L("若后台起不来，在「高级」打开「允许短暂打开 VPN 客户端界面」。"),
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = colors.onSurfaceVariantSummary,
                )
            }
            if (hasService || hasExternal) {
                Text(
                    text = L("提示：测试成功后会把该方式固定下来，自动连接不再改写；") +
                        L("想重新跟随自动判断，点「清除记忆」。always-on 不在这里测试，避免改写当前常驻 VPN。"),
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = colors.onSurfaceVariantSummary,
                )
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String, ok: Boolean? = null) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            color = colors.onSurfaceVariantSummary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            fontSize = 13.sp,
            textAlign = TextAlign.End,
            color = when (ok) {
                true -> colors.primary
                false -> colors.error
                null -> colors.onSurface
            },
            modifier = Modifier.weight(1.4f),
        )
    }
}

internal fun recommendation(pkg: String, inspection: com.vpnautoswitch.module.apps.VpnClientInspection?): String {
    if (pkg.isEmpty()) return L("先选择默认 VPN 客户端")
    if (inspection == null) return L("客户端未安装或无法查询，请重新选择")
    if (!inspection.enabled) return L("客户端已被禁用，请先在应用信息里启用")
    if (!inspection.hasVpnService) {
        return L("没有声明 VpnService，可能是 root / 透明代理模式，模块不支持自动连接")
    }
    if (inspection.hasExternalStart) return L("优先测试外部控制；失败再测试 VpnService")
    return L("外部控制不可用不影响自动连接：优先使用 always-on；连不上时测试 VpnService，") +
        L("并在「高级」开启「允许短暂打开 VPN 客户端界面」")
}

private fun modeLabel(mode: String): String = when (mode) {
    "activity" -> L("外部控制")
    "service" -> "VpnService"
    else -> mode.ifEmpty { L("未记忆") }
}
