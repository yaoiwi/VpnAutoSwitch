package com.vpnautoswitch.module.ui

import com.vpnautoswitch.module.VpnRule

/**
 * 解析单组规则导出的纯文本（[ruleGroupExportText] 的输出）。
 *
 * 兼容中英文两种导出：按行前缀识别字段，应用清单按行尾的 `(包名)` 提取。
 * 只要解析不到客户端包名或整段文本不像本应用的导出，就返回 null。
 */
internal fun parseRuleGroupExport(raw: String): VpnRule? {
    val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (lines.isEmpty()) return null
    val looksLikeExport = lines.any {
        it == "VpnAutoSwitch 规则组导出" || it == "VpnAutoSwitch rule group export"
    } || lines.any { it.startsWith("组名：") || it.startsWith("Group: ") }
    if (!looksLikeExport) return null

    var label = ""
    var client = ""
    var enabled = true
    val wifi = LinkedHashSet<String>()
    val targets = LinkedHashSet<String>()
    var inTargets = false

    for (line in lines) {
        when {
            line.startsWith("组名：") -> label = line.removePrefix("组名：")
            line.startsWith("Group: ") -> label = line.removePrefix("Group: ")
            line.startsWith("客户端名称：") || line.startsWith("Client name: ") -> Unit
            line.startsWith("客户端：") -> client = line.removePrefix("客户端：")
            line.startsWith("Client: ") -> client = line.removePrefix("Client: ")
            line == "状态：已停用" || line == "State: disabled" -> enabled = false
            line == "状态：启用" || line == "State: enabled" -> enabled = true
            line.startsWith("Wi-Fi 条件：") || line.startsWith("Wi-Fi condition: ") -> {
                val value = line.substringAfter("：").takeIf { it != line }
                    ?: line.removePrefix("Wi-Fi condition: ")
                if (value.isNotBlank() && value != "不限" && value != "Any" && value != "Any network") {
                    value.split("、", ",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { wifi += it }
                }
            }
            line.startsWith("目标应用（") || line.startsWith("Target apps (") -> inTargets = true
            inTargets && line.startsWith("- ") -> {
                val body = line.removePrefix("- ")
                val open = body.lastIndexOf(" (")
                if (open > 0 && body.endsWith(")")) {
                    val pkg = body.substring(open + 2, body.length - 1).trim()
                    if (pkg.isNotEmpty()) targets += pkg
                } else if (body.isNotBlank()) {
                    // 容错：只写了包名没有括号
                    targets += body.trim()
                }
            }
        }
    }
    if (client.isBlank()) return null
    return VpnRule(
        id = VpnRule.newId(),
        label = label.trim(),
        enabled = enabled,
        vpnPackage = client.trim(),
        targets = targets,
        wifiOn = wifi,
    )
}
