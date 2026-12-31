package com.vpnautoswitch.module.ui


/**
 * 质检（一键自检）与诊断报告的双语文案。
 *
 * 与主界面一样以中文原文为键。除了固定句子，这里还要处理模块侧拼好的动态文本
 * （命中的规则说明、卡点、判定链、失败归因等）——这些在 system_server 里生成，
 * 带着包名、SSID、次数等变量，只能在展示时按句式翻。认不出的句子原样返回，
 * 宁可留着中文，也不能把排查信息吃掉。
 */
internal object DiagnosticsL10n {

    fun dynamic(raw: String): String {
        if (raw.isEmpty() || !L10n.usesEnglish()) return raw
        DIAG_EN[raw]?.let { return it }
        notifyText(raw)?.let { return it }
        hintText(raw)?.let { return it }
        blockText(raw)?.let { return it }
        ruleDetailText(raw)?.let { return it }
        traceText(raw)?.let { return it }
        return raw
    }

    private fun notifyText(raw: String): String? {
        val prefix = when {
            raw == "自动联动已暂停" -> "Automation paused"
            raw.startsWith("VPN 已连接") -> "VPN connected"
            raw.startsWith("VPN 未连接") -> "VPN disconnected"
            else -> return null
        }
        if (raw.length == prefix.length) return prefix
        // 通知正文是「状态 · 规则说明」
        val rest = raw.removePrefix(
            when {
                raw.startsWith("自动联动已暂停") -> "自动联动已暂停"
                raw.startsWith("VPN 已连接") -> "VPN 已连接"
                else -> "VPN 未连接"
            }
        )
        if (rest.startsWith(" · ")) return prefix + " · " + dynamic(rest.removePrefix(" · "))
        // 定时暂停的通知正文带恢复时刻：自动联动已暂停（08:00 恢复）
        val resume = Regex("^（(.+?) 恢复）$").matchEntire(rest)
        if (resume != null) return "$prefix (resumes at ${resume.groupValues[1]})"
        return prefix + rest
    }

    private fun hintText(raw: String): String? {
        val notStarted = Regex("^(.+?) 现在没法被拉起：(.+)$").matchEntire(raw)
        if (notStarted != null) {
            return "${notStarted.groupValues[1]} cannot be started right now: " +
                dynamic(notStarted.groupValues[2])
        }
        val rejected = Regex("^系统拒绝了启动 (.+?) 的请求（startForegroundService 返回 null）。(.+)$")
            .matchEntire(raw)
        if (rejected != null) {
            return "The system rejected the request to start ${rejected.groupValues[1]} " +
                "(startForegroundService returned null). " +
                "The package is likely still force-stopped or blocked by background limits — " +
                "open the client manually once, then allow auto-start and background activity in App info"
        }
        val neverConnected = Regex("^模块没有 (.+?) 成功连上过的记录。(.+)$").matchEntire(raw)
        if (neverConnected != null) {
            return "No record of ${neverConnected.groupValues[1]} ever connecting. " +
                "On first use you must connect manually once in the client and accept the system VPN " +
                "authorization dialog; until then no external launch can create a tunnel"
        }
        val gone = Regex("^启动请求被接受了，但 (.+?) 的进程两秒后就退出了。(.+)$").matchEntire(raw)
        if (gone != null) {
            return "The start request was accepted, but the ${gone.groupValues[1]} process exited two seconds later. " +
                "Usually system authorization is still missing or the client has no usable profile — " +
                "connect manually in the client once"
        }
        val noTunnel = Regex("^(.+?) 的进程一直在，但隧道没有建立。(.+)$").matchEntire(raw)
        if (noTunnel != null) {
            return "${noTunnel.groupValues[1]}'s process stays alive but no tunnel is established. " +
                "This is usually an in-client connection failure rather than authorization — " +
                "check its nodes and subscription"
        }
        val attempts = Regex("^连续 (\\d+) 次没能建立 VPN，(.+)$").matchEntire(raw)
        if (attempts != null) {
            return "Failed to establish the VPN ${attempts.groupValues[1]} times in a row; " +
                "the log does not show whether it stalled at launch, process, or tunnel. Share the full log"
        }
        return null
    }

    private fun blockText(raw: String): String? {
        Regex("^已发出第 (\\d+) 次启动请求，正在等客户端初始化，最多再等 (\\d+) 秒就重发$")
            .matchEntire(raw)?.let {
                return "Start request #${it.groupValues[1]} sent; waiting for the client to initialize, " +
                    "retrying in up to ${it.groupValues[2]} s"
            }
        Regex("^这一轮已经试了 (\\d+) 次都没连上，下一轮会换一条启动路径$")
            .matchEntire(raw)?.let {
                return "Tried ${it.groupValues[1]} times this round without connecting; " +
                    "the next round uses another launch path"
            }
        Regex("^已发出第 (\\d+) 次启动请求，等隧道建立$")
            .matchEntire(raw)?.let {
                return "Start request #${it.groupValues[1]} sent; waiting for the tunnel"
            }
        return null
    }

    private fun ruleDetailText(raw: String): String? {
        Regex("^Wi-Fi \"(.+)\" 命中关闭规则$").matchEntire(raw)?.let {
            return "Wi-Fi \"${it.groupValues[1]}\" matched the off rule"
        }
        Regex("^电量 (\\d+)% 偏低，保持断开$").matchEntire(raw)?.let {
            return "Battery at ${it.groupValues[1]}% is low; staying disconnected"
        }
        if (raw == "未在充电，仅充电时自动连接") {
            return "Not charging; connect only while charging"
        }
        if (raw == "已手动切换到默认组") {
            return "Manually switched to the default group"
        }
        Regex("^处于组「(.+)」的时段窗口$").matchEntire(raw)?.let {
            return "Within the schedule window of group \"${it.groupValues[1]}\""
        }
        Regex("^已手动切换到组「(.+)」$").matchEntire(raw)?.let {
            return "Manually switched to group \"${it.groupValues[1]}\""
        }
        Regex("^打开 (.+) 时保持断开$").matchEntire(raw)?.let {
            return "Staying disconnected while ${it.groupValues[1]} is open"
        }
        Regex("^Wi-Fi \"(.+)\" 命中组「(.+)」的开启规则$").matchEntire(raw)?.let {
            return "Wi-Fi \"${it.groupValues[1]}\" matched group \"${it.groupValues[2]}\" on rule"
        }
        Regex("^Wi-Fi \"(.+)\" 命中开启规则$").matchEntire(raw)?.let {
            return "Wi-Fi \"${it.groupValues[1]}\" matched the on rule"
        }
        if (raw.startsWith("目标应用在前台：")) {
            var rest = raw.removePrefix("目标应用在前台：")
            var group = ""
            val marker = " · 组「"
            val at = rest.lastIndexOf(marker)
            if (at >= 0 && rest.endsWith("」")) {
                group = " · group \"${rest.substring(at + marker.length, rest.length - 1)}\""
                rest = rest.substring(0, at)
            }
            return "Target app in foreground: ${listSample(rest)}$group"
        }
        return null
    }

    private fun traceText(raw: String): String? {
        if (!raw.startsWith("已排除：")) return null
        val items = raw.removePrefix("已排除：").split(" · ").map { term ->
            when (term.trim()) {
                "模块开关" -> "module switch"
                "暂停" -> "paused"
                "Wi-Fi关" -> "Wi-Fi off"
                "低电量" -> "low battery"
                "仅充电" -> "charge only"
                "时段窗口" -> "schedule window"
                "打开即关闭" -> "off when opened"
                "Wi-Fi开" -> "Wi-Fi on"
                "时段开" -> "schedule on"
                "网络类型" -> "network type"
                "手动关闭" -> "manual off"
                else -> term
            }
        }
        return "Excluded: " + items.joinToString(" · ")
    }

    /** 「A、B、C 等 3 个」这种列表摘要在英文里改成「A, B, C (3 total)」 */
    private fun listSample(raw: String): String {
        val total = Regex("^(.+?) 等 (\\d+) 个$").matchEntire(raw)
        val names = (total?.groupValues?.get(1) ?: raw).replace("、", ", ")
        return if (total != null) "$names (${total.groupValues[2]} total)" else names
    }
}

/** 动态诊断文本取值：英文环境按句式翻译，中文环境原样返回。 */
internal fun diagText(raw: String): String = DiagnosticsL10n.dynamic(raw)

/** 质检 / 诊断固定文案。主表 [L10n] 查不到时从这里取。 */
internal val DIAG_EN: Map<String, String> = mapOf(
    // ---- 首页状态卡 / DiagnosticsPolicy ----
    "目标应用 → 应连接" to "Target app → should connect",
    "Wi-Fi 规则 → 应连接" to "Wi-Fi rule → should connect",
    "打开即关闭 → 应断开" to "Off when opened → should disconnect",
    "Wi-Fi 规则 → 应断开" to "Wi-Fi rule → should disconnect",
    "当前网络已停用自动开关" to "Auto toggle disabled on the current network",
    "手动断开 → 等待重新打开" to "Manual disconnect → waiting to reopen",
    "已暂停 → 不干预" to "Paused → no action",
    "未启用或未选客户端" to "Module disabled or no client selected",
    "没有触发条件" to "No trigger active",
    "尚未收到规则" to "No rule reported yet",
    "等待注入" to "Waiting for injection",
    "模块未运行" to "Module not running",
    "运行中（旧代码）" to "Running (old code)",
    "已暂停" to "Paused",
    "运行中" to "Running",
    "待命中" to "Standby",
    "超过 90 秒没有收到系统框架心跳，去 LSPosed 里检查作用域并重启" to
        "No system_server heartbeat for over 90 s; check the LSPosed scope and reboot",
    "心跳已中断，最后一次是 %s前" to "Heartbeat lost; last seen %s ago",
    "App 是 v%s，系统框架仍是 v%s，重启手机后生效" to
        "App is v%s but system_server is still v%s; reboot to apply",
    "快捷磁贴暂停了自动联动，点「恢复联动」或磁贴恢复" to
        "Quick-settings tile paused automation; tap Resume automation or the tile to restore",
    "心跳 %s前 · 当前网络 %s" to "Heartbeat %s ago · current network %s",
    "无（当前没有目标应用在前台）" to "None (no target app in foreground)",
    "已连接" to "Connected",
    "刚刚" to "just now",
    "%s 秒" to "%s s",

    // ---- DiagnosticsPolicy.conclusion ----
    "模块还没运行过。在 LSPosed 里只勾「系统框架」，然后重启手机。" to
        "The module has never run. Select only System Framework in LSPosed, then reboot.",
    "系统里跑的还是旧版本模块。重启手机让新版本生效。" to
        "system_server is still running an older module version. Reboot to apply the new one.",
    "模块心跳停了，可能被系统回收。重启手机；反复出现的话把这份报告发出来。" to
        "The module heartbeat stopped; it may have been reclaimed by the system. Reboot; if it repeats, share this report.",
    "模块在跑，但关键 hook 没挂上，自动开关会失效。重启手机；还不行就检查 LSPosed 作用域是不是只有「系统框架」。" to
        "The module is running but critical hooks are not attached, so automation will fail. Reboot; if it persists, check that the LSPosed scope is System Framework only.",
    "进程死亡检测正常，但「划掉最近任务」那条 hook 没挂上：上滑清理不会触发断开，按返回键退出仍然有效。" to
        "Process-death detection works, but the task-removal hook is missing: swiping from recents will not trigger a disconnect, while backing out still does.",
    "选的 VPN 客户端没装。去设置里重新选一个。" to
        "The selected VPN client is not installed. Pick another one in Settings.",
    "这个客户端没有声明 VpnService，模块拉不起来。换一个客户端。" to
        "This client declares no VpnService, so the module cannot start it. Use another client.",
    "自动联动被快捷开关暂停了，恢复后才会自动开关。" to
        "Automation is paused by the quick-settings tile; it resumes once you restore it.",
    "启动方式被固定成 VpnService，隧道一直没建立。这个客户端可能只认自己的启动广播——到「客户端适配」测一次外部控制，成功后模块会自动改用这种方式。" to
        "The launch mode is pinned to VpnService and no tunnel is ever established. This client may only respond to its own start broadcast — test external control in Client adapter; on success the module switches to it automatically.",
    "连续 %s 次拉不起客户端。看日志里「拉起前包状态」：被强停就要放自启，后台受限就要关电池优化。" to
        "Failed to start the client %s times in a row. Check \"package state before start\" in the log: allow auto-start if it was force-stopped, and disable battery optimization if background-limited.",
    "规则要求断开，但最近 %s 次都没关掉。到「客户端适配」测一次外部控制，成功后模块会改走这条路关。" to
        "The rule requires off, but the last %s attempts failed to disconnect. Test external control in Client adapter; on success the module will use it to disconnect.",
    "最近 %s 次切换失败（%s）。看日志确认卡在哪一步。" to
        "The last %s toggles failed (%s). Check the log to see which step stalled.",
    "系统常驻 VPN 已经指向客户端，但隧道没建立。可能还在连；一直这样就在客户端里点一次连接，先确认它自己能连上。" to
        "System always-on VPN already points to the client, but no tunnel is up. It may still be connecting; if this persists, connect once in the client to confirm it works on its own.",
    "规则要求断开，系统里仍有 VPN 隧道。可能是别的 VPN，也可能关闭还没完成。" to
        "The rule requires off, but a VPN tunnel still exists. It may be another VPN or the disconnect is still in progress.",
    "当前没有目标应用或触发条件，VPN 保持断开属于正常；如果正在打开目标应用，可能还在启动中，过两秒再刷新。" to
        "No target app or trigger is active, so staying disconnected is normal; if you are opening a target app, it may still be starting — refresh in a couple of seconds.",
    "当前没有目标应用或触发条件，VPN 仍连着：可能正在关闭，或这是手动连上的隧道。" to
        "No target app or trigger is active, yet the VPN is still connected: it may be disconnecting, or this tunnel was connected manually.",
    "规则要求开启，系统还没指向客户端。模块正在切换，过几秒刷新看看。" to
        "The rule requires on, but the system does not point to the client yet. The module is switching; refresh in a few seconds.",
    "各项正常。" to "Everything looks good.",

    // ---- 失败阶段 / 关闭原因 ----
    "拉起客户端" to "Starting client",
    "关闭 VPN" to "Disconnecting VPN",
    "强制停止客户端" to "Force-stopping client",
    "开关 VPN" to "Toggling VPN",
    "划掉任务（%s）" to "Task swiped away (%s)",
    "打开即关闭（%s）" to "Off-when-opened (%s)",
    "Wi-Fi 关闭：%s" to "Wi-Fi off: %s",
    "Wi-Fi 关闭" to "Wi-Fi off",
    "当前网络类型不允许" to "Current network type not allowed",
    "息屏" to "Screen off",
    "模块被停用" to "Module disabled",
    "恢复自动化时没有目标应用" to "No target app when automation resumed",
    "手动关闭" to "Manual disconnect",

    // ---- 客户端就绪提示（模块侧生成，展示时翻译）----
    "客户端没装或查不到，先在系统里装回来" to
        "Client not installed or unavailable; install it first",
    "客户端被系统禁用了，到应用信息里启用" to
        "Client is disabled; enable it in App info",
    "这个客户端没有声明 VpnService，模块拉不起来，换一个客户端" to
        "This client declares no VpnService; the module cannot start it — pick another client",
    "客户端被强停过（stopped 状态），模块会在启动前自动清掉这个标记" to
        "Client was force-stopped (stopped state); the module clears that flag before starting",
    "客户端被系统冻结了，模块解不开，先在系统里解冻" to
        "Client is frozen by the system; the module cannot unfreeze it — unfreeze it first",
    "查不到客户端信息，可能正在安装或升级" to
        "Cannot query client info; it may be installing or updating",
    "正在冷却，马上会再试一次" to "Cooling down; retrying shortly",
    "还没有成功连上过，先在客户端里手动点一次连接完成系统授权" to
        "Never connected yet; connect manually in the client once to finish system authorization",

    // ---- DiagnosticsReport：标题 ----
    "模块运行" to "Module running",
    "LSPosed 作用域" to "LSPosed scope",
    "当前网络与规则" to "Current network & rule",
    "始终开启的 VPN" to "Always-on VPN",
    "Hook 挂载" to "Hook mounting",
    "配置来源" to "Config source",
    "最近失败" to "Recent failure",
    "状态通知" to "Status notification",
    "隧道状态" to "Tunnel state",
    "开关耗时" to "Toggle timing",
    "触发条件" to "Triggers",

    // ---- DiagnosticsReport：检查项详情 ----
    "心跳 %s，模块版本 v%s 与 App 一致" to "Heartbeat %s; module v%s matches the app",
    "App 是 v%s，system_server 仍加载 v%s。重启手机后新代码才会生效" to
        "App is v%s but system_server still runs v%s. Reboot to load the new code",
    "上次心跳在 %s，超过 90 秒没有新心跳。检查 LSPosed 是否启用模块、作用域是否只有「系统框架」" to
        "Last heartbeat %s; no new heartbeat for over 90 s. Check that the module is enabled in LSPosed and scoped only to System Framework",
    "从未收到心跳。请在 LSPosed 中启用模块，作用域只勾「系统框架」，然后重启手机" to
        "No heartbeat ever received. Enable the module in LSPosed, scope it to System Framework only, then reboot",
    "只能通过系统框架心跳推断；请在 LSPosed 里确认本模块只勾选了「系统框架」" to
        "Inferred only from the system_server heartbeat; confirm in LSPosed that this module is scoped to System Framework only",
    "读到的是占位值：系统对 SSID 做了脱敏，「指定 Wi-Fi」规则可能匹配不上" to
        "Placeholder value read: the system masked the SSID, so Wi-Fi rules may not match",
    "当前：%s，%s" to "Current: %s, %s",
    "模块还没有上报当前规则" to "The module has not reported the current rule yet",
    "系统当前指向：%s" to "System currently points to: %s",
    "已启用，但本应用没有通知权限，通知不会出现。打开应用时会请求授权，也可以去系统设置里手动打开" to
        "Enabled, but this app has no notification permission so the notification will not appear. Opening the app asks for it; you can also enable it in system settings",
    "已启用，但模块还没有上报过通知内容。切一次前台应用再看" to
        "Enabled, but the module has not reported notification content yet. Switch the foreground app once and check again",
    "最后一次更新在 %s，超过 30 分钟没变化。如果刚用过目标应用，说明广播没有送达 App" to
        "Last updated %s; unchanged for over 30 minutes. If you just used a target app, the broadcast did not reach the app",
    "模块已撤掉通知（当前不满足显示条件）" to
        "The module removed the notification (display conditions not met)",
    "最近一次更新在 %s · %s" to "Last updated %s · %s",
    "（无内容）" to "(no content)",
    "未启用（默认关闭，不影响自动开关）" to
        "Disabled (off by default; does not affect automation)",
    "还没有选择 VPN 客户端" to "No VPN client selected yet",
    "%s 未安装，或无法查询。重新选择客户端后重试" to
        "%s is not installed or cannot be queried. Select the client again and retry",
    "%s 已被系统禁用，请在应用信息里启用" to
        "%s is disabled by the system; enable it in App info",
    "%s 没有声明 VpnService，系统无法用它建立隧道" to
        "%s does not declare a VpnService; the system cannot build a tunnel with it",
    "%s 已安装、启用并声明了 VpnService" to
        "%s is installed, enabled and declares a VpnService",
    "被系统禁用" to "Disabled by system",
    "没有声明 VpnService" to "No VpnService declared",
    "被强停过（模块会在启动前自动清掉）" to
        "Force-stopped (the module clears this before starting)",
    "被系统冻结" to "Frozen by system",
    "状态未知" to "Unknown state",
    "模块还没有上报规则；系统当前 %s" to
        "The module has not reported a rule yet; system is currently %s",
    "规则要求开启，系统 VPN transport 已存在" to
        "The rule requires on, and the system VPN transport exists",
    "规则要求开启，但系统没有 VPN transport。可能仍在连接，或客户端没有建立隧道" to
        "The rule requires on, but there is no system VPN transport. It may still be connecting, or the client did not build the tunnel",
    "规则要求断开，但系统仍有 VPN transport。可能是其他 VPN，或关闭尚未完成" to
        "The rule requires off, but a system VPN transport still exists. It may be another VPN or the disconnect is still in progress",
    "规则要求断开，系统当前没有 VPN transport" to
        "The rule requires off, and there is no system VPN transport",
    "系统当前 %s；当前规则不强制开启或关闭" to
        "System is currently %s; the current rule does not force on or off",
    "还没有记录到完整的开关过程" to "No complete toggle has been recorded yet",
    "未记录" to "Not recorded",
    "开启偏慢：看运行日志里是客户端建隧道慢，还是模块在反复重试" to
        "Slow to connect: check the runtime log to see whether the client builds the tunnel slowly or the module keeps retrying",
    "没有记录到失败" to "No failure recorded",
    "，是较早前的记录，仅供参考" to ", an older record; for reference only",
    "这个客户端被固定成 VpnService 方式，模块只能用系统设置去关，关不掉时不会改走外部控制。到首页的「客户端适配」点一次「测试外部控制」，成功后会自动改用这种方式" to
        "This client is pinned to VpnService, so the module can only disconnect it via system settings and will not fall back to external control. Tap Test external control in Client adapter on Home; on success the module switches to it",
    "这个客户端被固定成 VpnService 方式，模块不会改走外部控制。到首页的「客户端适配」点一次「测试外部控制」，成功后会自动改用这种方式" to
        "This client is pinned to VpnService, so the module will not use external control. Tap Test external control in Client adapter on Home; on success the module switches to it",
    "这个客户端被记成 VpnService 方式，模块只会直接启动它的服务（不写常驻设置），隧道一直没建立。到「客户端适配」测一次外部控制，成功后会自动改用这种方式" to
        "This client is recorded as VpnService mode, so the module only starts its service (without writing always-on) and no tunnel ever forms. Test external control in Client adapter; on success the module switches to it",
    "系统常驻 VPN 已经指向客户端，隧道却一直没建立。这个客户端可能只认自己的启动广播，到「客户端适配」测一次外部控制" to
        "System always-on VPN already points to the client, but no tunnel ever forms. This client may only respond to its own start broadcast; test external control in Client adapter",
    "还没有配置任何目标应用或 Wi-Fi 规则" to "No target app or Wi-Fi rule configured yet",
    "目标 %s 个 · 打开即关闭 %s 个 · Wi-Fi 开 %s 个 / 关 %s 个" to
        "Targets: %s · off when opened: %s · Wi-Fi on: %s / off: %s",
    "模块还没上报 hook 挂载结果。升级过版本的话，重启手机后才有新数据" to
        "The module has not reported hook status yet. After upgrading, reboot to get fresh data",
    "这份 hook 快照来自旧版本模块（v%s），App 是 v%s。重启手机后重新检测" to
        "This hook snapshot came from an older module (v%s); the app is v%s. Reboot and retest",
    "关键 hook 一个都没挂上：%s。模块收不到应用切换或进程退出，自动开关不会工作。确认 LSPosed 作用域只勾「系统框架」，并重启手机" to
        "No critical hook is attached: %s. The module cannot see app switches or process exits, so automation will not work. Confirm the LSPosed scope is System Framework only and reboot",
    "%s没挂上。这个功能会降级：比如划掉任务后要等进程被系统回收才断开 VPN。%s" to
        "%s is not attached. This feature is degraded: for example, after swiping a task, the VPN disconnects only once the system reclaims the process. %s",
    "前台检测、进程死亡、划掉任务等核心 hook 均已挂载。%s" to
        "Core hooks such as foreground detection, process death and task removal are all attached. %s",
    "没有可用的 hook 挂载数据，重启手机后重新检测" to
        "No hook status data available; reboot and retest",
    " 可选：%s未挂载，不影响自动开关。" to
        " Optional: %s not attached; does not affect automation.",
    "实时读取模块 App 的配置，改动立即生效" to
        "Reading the module app's config live; changes apply immediately",
    "模块 App 进程暂时没起来，正在用 %s写下的配置镜像。开机初期属正常，打开一次本应用即可切回实时读取" to
        "The module app process is not up yet; using the config mirror written %s ago. Normal early after boot; open this app once to return to live reading",
    "已经连续使用 %s写下的配置镜像，模块 App 进程一直起不来，这期间改的设置可能没生效。打开一次本应用，或检查它的自启动 / 后台运行限制" to
        "Using the config mirror written %s ago continuously; the module app process never starts, so changes made since may not apply. Open this app once, or check its auto-start / background limits",
    "模块读不到配置（连镜像也没有），自动开关不会工作。打开一次本应用" to
        "The module cannot read any config (no mirror either); automation will not work. Open this app once",
    "模块还没上报配置来源；升级过版本的话，重启手机后生效" to
        "The module has not reported its config source yet; after upgrading, reboot to apply",
    "无" to "None",
    "拉起 VPN 失败" to "Failed to start VPN",
    "关闭 VPN 未成功" to "Failed to disconnect VPN",
    "强制停止失败" to "Force-stop failed",
    "未知阶段" to "Unknown stage",
    " · 连续 %s 次" to " · %s failures in a row",
    "当前版本运行中" to "Current version running",
    "system_server 仍是旧代码" to "system_server still runs old code",
    "心跳已过期" to "Heartbeat expired",
    "从未注入" to "Never injected",
    "模块未生效" to "Module inactive",
    "Wi-Fi 关闭规则" to "Wi-Fi off rule",
    "Wi-Fi 开启规则" to "Wi-Fi on rule",
    "打开即关闭" to "Off when opened",
    "网络类型已禁用" to "Network type disabled",
    "手动关闭后等待重开" to "Manually off; waiting to reopen",
    "目标应用在前台" to "Target app in foreground",
    "空闲" to "Idle",
    "未上报" to "Not reported",
    "读取失败（系统可能已脱敏）" to "Read failed (the system may have masked it)",
    "未连接 Wi-Fi" to "Not connected to Wi-Fi",
    "是" to "Yes",
    "否" to "No",

    // ---- DiagnosticsReport：报告头与各字段 ----
    "生成：%s" to "Generated: %s",
    "结论：%s" to "Conclusion: %s",
    "设备：%s %s · Android %s (API %s)" to "Device: %s %s · Android %s (API %s)",
    "ROM：%s" to "ROM: %s",
    "宿主：%s" to "Host: %s",
    "App：%s (%s)" to "App: %s (%s)",
    "模块：v%s · %s" to "Module: v%s · %s",
    "心跳：%s" to "Heartbeat: %s",
    "从未" to "Never",
    "网络：%s · SSID=%s" to "Network: %s · SSID=%s",
    "VPN 包：%s" to "VPN package: %s",
    "启动方式：%s" to "Launch mode: %s",
    "外部控制（activity）" to "External control (activity)",
    "VpnService（service）" to "VpnService (service)",
    "未记忆，按顺序尝试" to "Not remembered; trying in order",
    "安装：%s · 启用：%s · VpnService：%s" to "Installed: %s · Enabled: %s · VpnService: %s",
    "客户端状态：%s" to "Client state: %s",
    "隧道：%s" to "Tunnel: %s",
    "always-on：%s · 接管：%s" to "always-on: %s · taken over: %s",
    "当前规则：%s · %s" to "Current rule: %s · %s",
    "判定链：%s" to "Decision trace: %s",
    "卡在：%s" to "Stuck at: %s",
    "规则更新时间：%s" to "Rule updated: %s",
    "最近失败：%s" to "Recent failure: %s",
    "最近耗时：开启 %s · 关闭 %s" to "Last timing: on %s · off %s",
    "上次关闭：%s" to "Last off: %s",
    "状态通知：%s" to "Status notification: %s",
    "未启用" to "Disabled",
    "无通知权限" to "No notification permission",
    "最近更新 %s" to "Updated %s",
    "模块尚未上报" to "Not reported by module",
    "目标应用：%s · 打开即关闭：%s · Wi-Fi 开/关：%s/%s" to
        "Target apps: %s · Off when opened: %s · Wi-Fi on/off: %s/%s",
    " · Wi-Fi %s 个" to " · %s Wi-Fi",
    " · 已停用" to " · disabled",
    "规则组「%s」：%s · %s 个应用%s%s" to "Rule group \"%s\": %s · %s apps%s%s",
    "规则组「%s」：%s · %s 个应用%s%s%s" to "Rule group \"%s\": %s · %s apps%s%s%s",
    "配置来源：%s" to "Config source: %s",
    "实时（provider）" to "Live (provider)",
    "镜像（写于 %s）" to "Mirror (written %s ago)",
    "Hook：%s" to "Hook: %s",
    "（快照 v%s）" to " (snapshot v%s)",
    "检查结果：" to "Check results:",
    "[%s] %s：%s" to "[%s] %s: %s",
    "完整日志（%s 行，最新在最后）：" to "Full log (%s lines, newest last):",
    "最近日志：" to "Recent log:",
    "%s 毫秒" to "%s ms",
    "%.1f 秒" to "%.1f s",
    "、" to ", ",
    "%s 秒前" to "%s s ago",
    "%s 分钟前" to "%s min ago",
    "%s 小时前" to "%s h ago",
    "%s 天前" to "%s d ago",
    "未设置" to "Not set",
    "未安装" to "Not installed",
    "启动方式是外部控制，模块不写系统常驻设置，属于正常状态" to
        "Launch mode is external control; the module does not write always-on and this is normal",
    "隧道已经建立，常驻设置没写入不影响当前连接" to
        "The tunnel is up; a missing always-on setting does not affect the current connection",
    "模块未接管，当前规则也不需要常驻 VPN，属于正常状态" to
        "The module has not taken over and the current rule does not need always-on VPN; this is normal",
    "规则要求开启 VPN，但设置尚未指向 %s，可能正在切换" to
        "The rule requires VPN on, but the setting does not point to %s yet; a switch may be in progress",
    "上次开启 " to "Last on ",
    " · 上次关闭 " to " · last off ",
    "上次关闭原因：" to "Last off reason: ",
    "模块已关闭或未选择 VPN 客户端" to "Module is off or no VPN client selected",
    "快捷磁贴已暂停自动联动" to "Quick-settings tile paused automation",
    "命中关闭 Wi-Fi 规则" to "Matched the off Wi-Fi rule",
    "当前不在时段开启窗口内" to "Outside the schedule window",
    "当前处于时段开启窗口" to "Inside the schedule window",
    "当前网络类型已关闭自动开关" to "Auto toggle is disabled for the current network type",
    "已手动关闭，等待重新打开目标应用" to "Manually disabled; waiting for a target app to reopen",
    "当前没有目标应用或触发条件" to "No target app or trigger active",
    "目标应用在前台" to "Target app in foreground",
    "%s（%s）" to "%s (%s)",
    "前台应用检测" to "foreground app detection",
    "进程死亡回调" to "process-death callback",
    "划掉最近任务" to "recent task removal",
    "系统 VPN 通知隐藏" to "system VPN notification hiding",
    "客户端自启闸门" to "client start guard",
)
