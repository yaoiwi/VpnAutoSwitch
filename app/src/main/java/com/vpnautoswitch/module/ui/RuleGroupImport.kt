package com.vpnautoswitch.module.ui

import com.vpnautoswitch.module.VpnRule
import com.vpnautoswitch.module.system.SchedulePolicy
import java.util.Calendar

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
    var schedOn = false
    var schedStart = 9 * 60
    var schedEnd = 18 * 60
    var schedDays = emptySet<Int>()
    val wifi = LinkedHashSet<String>()
    val targets = LinkedHashSet<String>()
    var inTargets = false
    val range = Regex("""(\d{1,2}:\d{2})\s*[-–—~]\s*(\d{1,2}:\d{2})""")

    for (line in lines) {
        when {
            line.startsWith("组名：") -> label = line.removePrefix("组名：")
            line.startsWith("Group: ") -> label = line.removePrefix("Group: ")
            line.startsWith("客户端名称：") || line.startsWith("Client name: ") -> Unit
            line.startsWith("客户端：") -> client = line.removePrefix("客户端：")
            line.startsWith("Client: ") -> client = line.removePrefix("Client: ")
            line == "状态：已停用" || line == "State: disabled" -> enabled = false
            line == "状态：启用" || line == "State: enabled" -> enabled = true
            line.startsWith("时段：") || line.startsWith("Schedule: ") -> {
                val value = line.substringAfter("：").takeIf { it != line }
                    ?: line.removePrefix("Schedule: ")
                range.find(value)?.let { m ->
                    val start = SchedulePolicy.parse(m.groupValues[1])
                    val end = SchedulePolicy.parse(m.groupValues[2])
                    if (start != null && end != null) {
                        schedOn = true
                        schedStart = start
                        schedEnd = end
                    }
                }
                Regex("""[（(]([^)）]*)[)）]""").find(value)?.let { m ->
                    schedDays = parseDays(m.groupValues[1])
                }
            }
            line.startsWith("Wi-Fi 条件：") || line.startsWith("Wi-Fi condition: ") -> {
                val chinese = line.startsWith("Wi-Fi 条件：")
                val value = if (chinese) {
                    line.removePrefix("Wi-Fi 条件：")
                } else {
                    line.removePrefix("Wi-Fi condition: ")
                }
                if (value.isNotBlank() && value != "不限" && value != "Any" && value != "Any network") {
                    // 按导出时的语言选分隔符：英文导出的列表用逗号，中文用顿号。
                    // 按逗号拆中文文本会把带逗号的 SSID 拆坏，反之亦然
                    val sep = if (chinese) "、" else ","
                    value.split(sep).map { it.trim() }.filter { it.isNotEmpty() }.forEach { wifi += it }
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
    val pkg = client.trim()
    if (pkg.isEmpty() || pkg == "未选择" || pkg == "None") return null
    return VpnRule(
        id = VpnRule.newId(),
        label = label.trim(),
        enabled = enabled,
        vpnPackage = pkg,
        targets = targets,
        wifiOn = wifi,
        scheduleEnabled = schedOn,
        scheduleStart = schedStart,
        scheduleEnd = schedEnd,
        scheduleDays = schedDays,
    )
}

/** 「每天 / 周一、周三 / Mon, Wed」→ Calendar 星期集合；空集合表示每天 */
private fun parseDays(raw: String): Set<Int> {
    val text = raw.trim()
    if (text.isEmpty() || text.contains("每天") || text.contains("every day", ignoreCase = true)) {
        return emptySet()
    }
    val out = LinkedHashSet<Int>()
    text.split(Regex("[、,，\\s]+")).map { it.trim() }.filter { it.isNotEmpty() }.forEach { token ->
        val day = when (token.lowercase()) {
            "日", "周日", "星期日", "sun", "sunday" -> Calendar.SUNDAY
            "一", "周一", "星期一", "mon", "monday" -> Calendar.MONDAY
            "二", "周二", "星期二", "tue", "tuesday" -> Calendar.TUESDAY
            "三", "周三", "星期三", "wed", "wednesday" -> Calendar.WEDNESDAY
            "四", "周四", "星期四", "thu", "thursday" -> Calendar.THURSDAY
            "五", "周五", "星期五", "fri", "friday" -> Calendar.FRIDAY
            "六", "周六", "星期六", "sat", "saturday" -> Calendar.SATURDAY
            else -> null
        }
        if (day != null) out += day
    }
    return out
}
