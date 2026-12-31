package com.vpnautoswitch.module.ui


/**
 * 设置页搜索。
 *
 * 只做「分组级」过滤：命中任意关键词就保留整组，避免为 37 个条目逐个建索引，
 * 也不会因为 UI 增删条目而和搜索表脱节。
 */
internal object SettingsSearch {

    data class Section(val title: String, val keywords: List<String>)

    val sections: List<Section> = listOf(
        Section(
            "网络条件",
            listOf(
                "wifi", "wi-fi", "无线", "网络", "数据", "流量", "移动", "ssid", "热点",
                "单个应用", "按应用", "覆盖", "仅 wifi", "仅移动", "条件",
                // 「指定 Wi-Fi」弹窗里的两个离开开关，用户多半记的是动词而不是 Wi-Fi
                "指定", "离开", "断开", "恢复",
                // 时段触发：用户记得的是「定时」「工作时间」，不是「schedule」
                "时段", "定时", "时间", "工作日", "星期", "几点", "schedule", "bssid", "路由器",
                // 低电量保护与「仅充电时自动连接」：用户记得的是「电量」「省电」「充电」，不是「battery」
                "电量", "低电量", "省电", "充电", "仅充电", "电池", "battery", "charge", "charging",
                "network", "connection", "conditions", "data", "cellular", "hotspot",
                "per app", "per-app", "override", "schedule", "time", "weekday",
                "low battery", "leave", "reconnect", "disconnect",
                "only while charging", "plugged in",
            ),
        ),
        Section(
            "外观",
            listOf(
                "深色", "浅色", "主题", "颜色", "跟随", "系统", "dark", "light", "夜间",
                "material", "md3", "风格", "界面", "配色", "hyperos", "miuix",
                "莫奈", "取色", "壁纸", "monet", "wallpaper",
                "图标", "桌面", "隐藏", "launcher", "icon", "desktop", "home",
                "appearance", "theme", "color", "colors", "style", "interface", "follow",
            ),
        ),
        Section(
            "界面与动画",
            listOf(
                "悬浮", "导航", "底部", "动画", "切页", "滑动", "手势", "震动", "触感", "haptic",
                "floating", "navigation", "bottom", "animation", "page", "swipe", "gesture", "vibration",
                "语言", "英文", "英语", "中文", "language", "english", "chinese",
            ),
        ),
        Section(
            "退出后自动断开",
            listOf(
                "退出", "切后台", "后台", "离开", "自动断开", "断开",
                "实验", "实验性", "小窗", "分屏", "画中画",
                "生效", "生效应用", "名单", "白名单", "应用列表",
                // 断开等待时间：独立成群后可调，用户会按「延迟」「等待」搜
                "等待", "延迟", "秒数", "等待时间",
                "background", "experimental",
                "leave", "auto disconnect", "floating window", "split screen", "picture-in-picture",
                "active apps", "whitelist", "apps list",
                "delay", "wait", "seconds", "grace",
            ),
        ),
        Section(
            "高级",
            listOf(
                "锁定", "lockdown", "划掉", "任务", "进程", "断开", "toast", "提示",
                "通知", "界面", "强制", "停止", "常驻", "恢复", "always", "任意", "后台",
                "全部退出", "全杀", "最后一个", "何时断开", "划掉任意",
                "兼容", "分组", "折叠", "通知栏", "状态通知", "常驻通知",
                // 锁屏后断开 / 锁屏断开等待时间：用户记得的是「锁屏」「息屏」，不是「锁定」
                "锁屏", "息屏", "延迟", "等待", "等待时间",
                "advanced", "swipe", "task", "process", "notification", "force", "stop",
                "always", "any", "when", "compatibility", "group", "collapse",
                "status", "screen", "delay", "wait",
            ),
        ),
        Section(
            "自动化接口",
            listOf(
                "tasker", "macrodroid", "自动化", "外部", "广播", "口令", "intent",
                "探测", "启动方式", "客户端适配",
                "查询", "暂停", "恢复", "切换规则组", "状态广播",
                "automation", "external", "broadcast", "token", "intent", "probe", "launch", "adapter",
                "query", "pause", "resume", "switch group", "state broadcast",
            ),
        ),
        Section(
            "备份与恢复",
            listOf("导出", "导入", "备份", "恢复", "配置", "json", "export", "import", "backup", "restore", "config"),
        ),
        Section(
            // 自检与日志现在同属一个分组，关键词也并到一起：
            // 用户记得的旧名字（状态诊断 / 运行日志）照样能搜到
            "诊断",
            listOf(
                "诊断", "状态诊断", "自检", "心跳", "状态", "检查", "transport", "耗时", "快慢",
                "报告", "反馈", "记录",
                "运行日志", "日志", "log", "刷新", "清空", "异常", "导出", "复制", "分享", "发送",
                "ssid", "wifi", "wi-fi", "脱敏", "隐私", "名称", "完整",
                // 诊断包与本应用后台存活
                "诊断包", "后台存活", "电池优化", "省电", "bundle", "background", "battery",
                "diagnostics", "self-check", "status", "check", "heartbeat", "report", "feedback",
                "refresh", "clear", "error", "export", "copy", "share", "mask", "privacy", "full",
                "survival", "optimization",
            ),
        ),
    )

    /** 返回命中的分组标题；查询为空时返回 null 表示不过滤 */
    fun matchedTitles(query: String): Set<String>? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        return sections.filter { matches(it, q) }.map { it.title }.toSet()
    }

    fun matches(section: Section, query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return true
        return section.title.lowercase().contains(q) ||
            section.keywords.any { it.lowercase().contains(q) }
    }
}
