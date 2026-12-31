package com.vpnautoswitch.module.ui

import com.vpnautoswitch.module.VpnRule

/**
 * 单个规则组的纯文本导出，用于分享给朋友或贴到聊天里。
 *
 * 只包含组本身的信息（组名、客户端包名、应用清单、Wi-Fi 条件），不带任何全局配置、
 * 外部控制口令或通知密钥——这份文本本来就打算发出去。
 */
internal fun ruleGroupExportText(rule: VpnRule, labelOf: (String) -> String): String {
    val wifi = if (rule.wifiOn.isEmpty()) L("不限") else rule.wifiOn.sorted().joinToString("、")
    val clientName = rule.vpnPackage.takeIf { it.isNotEmpty() }?.let(labelOf).orEmpty()
    return buildString {
        appendLine(L("VpnAutoSwitch 规则组导出"))
        appendLine(Lf("组名：%s", rule.displayName()))
        appendLine(Lf("客户端：%s", rule.vpnPackage.ifEmpty { L("未选择") }))
        if (clientName.isNotEmpty() && clientName != rule.vpnPackage) {
            appendLine(Lf("客户端名称：%s", clientName))
        }
        appendLine(if (rule.enabled) L("状态：启用") else L("状态：已停用"))
        appendLine(Lf("Wi-Fi 条件：%s", wifi))
        appendLine(Lf("目标应用（%s 个）：", rule.targets.size))
        rule.targets.sortedBy { labelOf(it) }.forEach { pkg ->
            append("- ").append(labelOf(pkg)).append(" (").append(pkg).append(")\n")
        }
    }
}
