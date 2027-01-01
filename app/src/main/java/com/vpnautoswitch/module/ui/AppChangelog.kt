package com.vpnautoswitch.module.ui

/**
 * 应用内「关于 → 更新日志」的数据源。
 *
 * 以前文案同时写在 [MainScreenAbout] 的拼接串和 [L10n] 的翻译表里，改一条要改两处，
 * 还出现过把换行符写成字面 `\n`、界面直接显示反斜杠 n 的问题。现在只维护这一份，
 * 中英文并排，渲染时按当前语言取；条目之间用真正的换行拼接。
 */
internal object AppChangelog {

    data class Entry(val version: String, val zh: String, val en: String)

    val entries: List<Entry> = listOf(
        Entry(
            "2.2.7",
            "2027新年快乐！" +
                "2.2.7：修复关闭链代次失效后 busy 标志可能一直挂在旧链上，导致后续预热被挡、每次开启都被误判成「打断了关闭」；" +
                "手动切换规则组时现在会一并作废此前排队的延迟服务启动、延迟关闭与预热复查，避免旧客户端被重新拉起与新组互踢；" +
                "规则模拟器 / 判定链对手动指定规则组的网络闸门改为与引擎一致（只看全局类型开关，不再被组内单应用的网络覆盖判死）；" +
                "增删规则组或修改规则组客户端后，客户端能力探测缓存会立即刷新，诊断页不再显示上一个客户端的结论。",
            "Happy New Year 2027! " +
                "2.2.7: Fixed a stale close chain leaving its busy flag set, which blocked later prewarm and made every subsequent start look like an interrupted close; " +
                "manually switching rule groups now also cancels queued delayed service starts, delayed closes and prewarm rechecks so the previous client cannot be started again and fight the new group; " +
                "the rule simulator / decision chain now uses the same network gate as the engine for a forced group (global network type switch only, no longer blocked by a per-app network override inside the group); " +
                "adding/removing a rule group or changing its client now invalidates the client capability inspection cache immediately, so diagnostics no longer shows the previous client.",
        ),
        Entry(
            "2.2.6",
            "2.2.6：修复「打开即关闭」的应用退出后看门狗不再拉起，Wi-Fi 开启规则、时段窗口这类不依赖目标应用的触发会一直停在断开；" +
                "划掉这类应用的任务现在也会延迟复查后再解除压制，复查时按当下配置判定；暂停期间进程死亡也会清掉压制标记；" +
                "手动指定规则组时，打开其他组的应用不再让强制组和自动匹配来回互踢；预热复查加代次，" +
                "复查窗口内的手动连接或新开关意图不再被误判成「预热唤醒了客户端」而多关一次；多组配置下任意组的客户端都能正常预热；" +
                "不同包的任务复查互不作废，复查期间配置变化按当下配置判定；暂停、锁屏、电量、仅充电等压制现在会在改写接管状态前生效；" +
                "低电量功能关闭后残留的压制状态会被清除；切换被中止或取消后看门狗继续对账；磁贴组件名不再写死旧包名；" +
                "开机早期读不到配置时事件队列不再被清空，配置就绪后统一补处理。",
            "2.2.6: Fixed the watchdog never resuming after an opened-off app exits, leaving Wi-Fi-on rules and schedule windows stuck at disconnected; " +
                "swiping away such an app's task now also clears the suppression after a delayed recheck judged against the current config, and the marker is cleared even when the process dies during a pause; " +
                "with a forced rule group, opening another group's app no longer makes the forced group and auto matching fight each other; " +
                "the prewarm verification got a generation token so a manual connect or a new start/stop intent during the window is no longer mistaken for the prewarm waking the client up and killed again, and every group's client can be prewarmed in multi-group configs; " +
                "per-package task rechecks no longer cancel each other and honor config changes made during the wait; pause, screen-off, battery and charge-only gates now apply before takeover state is rewritten; " +
                "stale low-battery suppression is cleared once the feature is turned off; the watchdog keeps reconciling after an aborted or cancelled switch; the tile component name no longer hardcodes an old package; " +
                "queued events survive early boot when the config is not readable yet and are replayed once it warms up.",
        ),
        Entry(
            "2.2.5",
            "2.2.5：修复 Wi-Fi 关闭规则、时段窗口外、低电量、仅充电、锁屏超时与手动断开等关闭链在目标应用仍存活时被静默中止，" +
                "导致隧道关不掉时也不校验、不强停、不留守卫；在关闭 Wi-Fi 下打开目标应用不再丢掉存活记录与旧标记，离开该网络后会按规则重新连接；" +
                "暂停联动期间点「立即连接」现在会真正执行，只配规则组时也能选对客户端；" +
                "规则组客户端的服务方式启动不再被误判成「配置已换客户端」而取消，且排队期间进入暂停、锁屏、时段外或电量压制会取消启动；" +
                "恢复向系统侧下发外部控制口令摘要，设置口令后状态广播的扩展字段与 state_sig 正常生效；打开规则组客户端界面也会解除强停自启抑制。",
            "2.2.5: Fixed close chains for Wi-Fi-off rules, outside schedule windows, low battery, charge-only, screen-off timeout and manual disconnect being aborted silently while a target app was alive, which skipped verification, force-stop fallback and the close guard when the tunnel stayed up; " +
                "opening a target app on a Wi-Fi-off network no longer loses its alive bookkeeping or stale opened-off marker, so leaving that network reconnects by the rules; " +
                "the \"Connect now\" action works while automation is paused, and groups-only configs pick the right client; " +
                "service-mode starts for rule-group clients are no longer cancelled as a changed client, and a queued start is dropped if pause, screen-off, outside schedule or battery protection begins; " +
                "the external-control token digest now reaches the system side again so extended state-broadcast fields and state_sig work when a token is set, and opening a rule-group client UI also releases the force-stop start guard.",
        ),
        Entry(
            "2.2.4",
            "2.2.4：修复锁屏延时断开在设备休眠时不执行，改用唤醒闹钟并核验屏幕/耗时，锁屏期间时段边界不再绕过断开状态；" +
                "电量或「仅充电」恢复后重新拉起看门狗并恢复连接；时段窗口、强制组、规则组时段内退出目标应用不再被误断；" +
                "前台、网络、预热与切组接力统一遵守时段、锁屏、打开即关闭、电量与网络类型闸门，网络变化也能触发时段/强制组启动；" +
                "暂停期间「打开即关闭」应用退出会清掉标记；只配规则组时解锁、暂停恢复与配置镜像判定不再失效。",
            "2.2.4: Fixed the screen-off delayed disconnect not running while the device sleeps (it now uses a wake alarm and re-checks the screen and elapsed time), and schedule boundaries no longer bypass an active screen-off disconnect; " +
                "battery or charge-only recovery now restarts the watchdog and reconnects; leaving a target app inside a schedule window, forced group or group schedule no longer disconnect the VPN; " +
                "foreground, network, prewarm and pending-switch paths now honor schedule, screen-off, opened-off-app, battery and network-type gates, and network changes can trigger schedule/forced-group starts; " +
                "an opened-off-app exiting during pause clears its marker, and groups-only configs no longer break unlock, pause resume or config mirror validation.",
        ),
        Entry(
            "2.2.3",
            "2.2.3：修复默认组「手动关闭」压制失效；时段边界改用系统唤醒闹钟，休眠不再错过切换，跨午夜且限定星期时不再每分钟重排；" +
                "暂停到期后自动重启看门狗并刷新状态；规则模拟器不再把任意打开的应用当成目标应用；息屏/解锁广播独立注册；" +
                "补齐诊断规则标签，状态快照加密保存、诊断包遮罩 Wi-Fi 名称；外部暂停兼容 0/负数与不同数值类型；导入规则组置顶并避免 id 冲突。",
            "2.2.3: Fixed manual disconnect suppression for the default group; schedule boundaries now use a system wake alarm so sleeping devices do not miss switches, and crossing midnight with restricted weekdays no longer reschedules every minute; " +
                "pause expiry restarts the watchdog and refreshes the reported state; the rule simulator no longer counts any foreground app as a target; screen/unlock broadcasts are registered separately; " +
                "diagnostics rule labels are complete, the status snapshot is encrypted and the diagnostics bundle masks Wi-Fi names; external pause handles zero/negative minutes and numeric types; imported rule groups are placed first and avoid id collisions.",
        ),
        Entry(
            "2.2.2",
            "2.2.2：修复暂停恢复后可能误断 VPN（恢复时重建存活目标并重新拉起看门狗）；" +
                "定时暂停改用系统唤醒闹钟，并在前台、网络与时段事件里补做到期校验，锁屏休眠时也能到点恢复；" +
                "时段边界与暂停到期按实际毫秒计算，不再晚几十秒；规则模拟器与引擎共用同一份判定链，时间填错会直接提示、星期改为单选；" +
                "诊断报告补充暂停恢复时刻与规则组时段，「磁贴已暂停」改为「自动联动已暂停」；单组导出的英文 Wi-Fi 列表改用英文逗号，暂停状态合并存成一个设置键。",
            "2.2.2: Fixed resuming a pause potentially disconnecting the VPN (alive targets are rebuilt and the watchdog restarted on resume); " +
                "timed pauses now use a system wake alarm plus lazy expiry checks on foreground, network and schedule events, so they resume on time even while the screen is off; " +
                "schedule boundaries and pause expiry are computed to the millisecond; the rule simulator and the engine now share one decision chain, and the simulator reports an invalid time and uses single-select weekdays; " +
                "the diagnostics report adds the pause resume time and rule-group schedules, the paused label now reads \"automation paused\", English group export separates Wi-Fi names with commas, and pause state is stored in a single settings key.",
        ),
        Entry(
            "2.2.1",
            "2.2.1：修复规则模拟器把配置里的全部目标应用都当成「在场」，导致几乎总是显示命中「目标应用」；" +
                "单组导出 / 导入现在包含规则组的时段（起止时间与星期），导入也会拒绝「未选择」客户端；" +
                "规则组时段填错时间格式会给出提示，不再点了保存没反应；桌面快捷方式在数量上限较小时不再超限，并随配置变化刷新。",
            "2.2.1: Fixed the rule simulator treating every configured target app as running, which made almost every run report a target-app match. " +
                "Single-group export/import now includes a group's schedule (start/end and weekdays), and import rejects an unset client; " +
                "the group schedule dialog now reports an invalid time format instead of silently ignoring Save; " +
                "dynamic shortcuts respect a low shortcut limit and refresh when the config changes outside the app.",
        ),
        Entry(
            "2.2.0",
            "2.2.0：新增定时暂停（暂停 15 分钟 / 1 小时 / 到明早 7 点，到点自动恢复，磁贴、通知与首页会显示恢复时间）；" +
                "规则组可按星期与时段生效——这段时间内没有 Wi-Fi 或本组应用命中时自动用这一组，到边界自动切换；" +
                "桌面长按图标新增快捷方式（立即连接 / 断开、暂停 1 小时、切换到某规则组，点击后有确认框）；" +
                "规则组页新增规则模拟器（按引擎判定顺序推演某个应用/时间会走哪一组）与单组规则导入；" +
                "状态广播补充驱动组、手动指定组、充电与电量字段，关于页新增检查更新入口。",
            "2.2.0: Timed pause is here (15 minutes / 1 hour / until 7:00 tomorrow, resumes automatically, with the resume time shown on the tile, notification and Home), and rule groups can be limited to weekdays and time windows — the group is used when no Wi-Fi or in-group app matches, switching automatically at window boundaries. " +
                "Home-screen long-press shortcuts now connect, disconnect, pause for an hour or switch rule groups (with a confirmation dialog); " +
                "the rule-group page gains a rule simulator that walks the engine's decision order for an app or time, and single-group import from exported text; " +
                "state broadcasts add driving group, forced group, charging and battery fields, and About gains a check-for-updates entry.",
        ),
        Entry(
            "2.1.0",
            "2.1.0：外部控制增强——口令只存摘要，新增主动查询、暂停/恢复与切换规则组广播，状态广播补充客户端与规则字段；" +
                "常驻通知与磁贴长按菜单可直接开关 VPN、切换规则组；新增「仅在充电时自动连接」，退出后断开等待时间可调；" +
                "自检补充本应用后台状态，新增一键分享诊断包与单组规则导出；更新日志改为单一数据源并修复多余换行符。",
            "2.1.0: External control upgrades — tokens are stored as digests only; new broadcasts to query, pause/resume and switch rule groups; state broadcasts add client and rule fields. " +
                "The ongoing notification and the tile long-press menu can toggle the VPN and switch groups; added \"Connect only while charging\" and a configurable delay for disconnect-after-leaving; " +
                "self-check now reports this app's background status, with one-tap sharing of a diagnostics bundle and single rule-group export; the in-app changelog moved to a single source and no longer shows literal newlines.",
        ),
        Entry(
            "2.0.3",
            "2.0.3：安全加固——配置 provider 与系统镜像不再泄漏外部控制口令，provider 仅允许本应用与 system_server 读取；" +
                "Android 14 以下状态通知广播增加共享密钥签名校验，防止伪造通知。快捷磁贴标题与副标题也跟随应用内语言，切换语言即时刷新；" +
                "通知权限被拒时回弹开关并提示；清理 Lint 告警、升级依赖并拆分大文件。",
            "2.0.3: Security hardening — the config provider and the system mirror no longer expose the external control token, and the provider only serves this app and system_server; " +
                "status notification broadcasts are signed with a shared key on Android 14 and below to prevent forged notifications. " +
                "Quick Settings tile title and subtitle now follow the in-app language and refresh immediately on switch; denying notification permission reverts the toggle with a hint; " +
                "Lint warnings cleaned, dependencies upgraded and large files split.",
        ),
        Entry(
            "2.0.2",
            "2.0.2：英文界面补全常驻状态通知与模块侧提示——通知标题与正文、通知渠道、暂停/恢复按钮，以及 VPN 开关和规则组切换的 Toast 都会跟随语言；" +
                "主页状态轮询改为仅前台运行，首屏与配置写入改为异步，导出配置不再包含外部控制口令。",
            "2.0.2: English UI now covers the ongoing status notification and module-side prompts — notification title/text, channel, Pause/Resume action, plus VPN on/off and rule-switch toasts all follow the language; " +
                "the Home status poll now runs in the foreground only, first-screen loading and config writes are asynchronous, and exported configs no longer include the external control token.",
        ),
        Entry(
            "2.0.1",
            "2.0.1：英文界面补全「一键自检」与诊断报告——检查项、一句话结论、规则说明、卡点、失败归因、首页状态卡和日志分类标签都会随语言切换；" +
                "模块写入的运行日志仍保持中文，便于对照排查。",
            "2.0.1: English UI now covers Self-check and the diagnostics report — check items, verdicts, rule details, blockers, failure causes, the Home status card and log category tabs all follow the language; " +
                "runtime logs written by the module stay in Chinese for troubleshooting.",
        ),
        Entry(
            "2.0.0",
            "2.0.0：退出后自动断开改成「全局总开关 + 生效应用名单」——设置页独立分类里打开总开关，再到「生效应用」列表勾选目标应用，只有勾选的应用退出后才断；" +
                "未勾选（含从未设置过）的应用默认不生效，总开关关闭时一律不生效。旧版单应用覆盖里的开启项会自动迁入名单。" +
                "注意这仍是实验性功能，依赖各 ROM 的进程分级实现，可能有误断、漏断等 bug，没有需要的用户最好不要开启。" +
                "关于页环境光着色器改为独立实现，第三方许可全文见「关于 → 第三方许可全文」。",
            "2.0.0: \"Disconnect after leaving\" now uses a global master switch plus an active-app list — turn on the switch in its own settings section, then tick target apps under Active apps; only ticked apps disconnect after leaving. " +
                "Unticked apps (including never-configured ones) do nothing by default, and nothing works while the master switch is off. Enabled items from the old per-app override migrate into the list automatically. " +
                "Note this is still experimental and depends on each ROM's process classification, so false or missed disconnects are possible; users without a real need should leave it off. " +
                "The About-page ambient glow shader is now an independent implementation; see About → Third-party licenses for the full notices.",
        ),
        Entry(
            "1.13.0",
            "1.13.0：新增实验性「退出后自动断开」——目标应用退到后台、进程还活着时 10 秒后断开 VPN，分屏、小窗、画中画、前台服务仍算在场，切回来会取消；" +
                "默认关闭，在「设置 → 退出后自动断开」开启并勾选生效应用。",
            "1.13.0: added experimental \"Disconnect after leaving\" — when a target app goes to the background while its process stays alive, the VPN disconnects after 10 s; " +
                "split screen, floating windows and picture-in-picture still count as in use, foreground services keep counting as present, and returning cancels it; " +
                "off by default, enable under Settings → Disconnect after leaving and tick active apps.",
        ),
    )

    /** 最近 [count] 条日志，按当前界面语言取；条目之间是真正的换行 */
    fun recent(count: Int = 3): String {
        val english = L10n.usesEnglish()
        return entries.take(count).joinToString("\n") { if (english) it.en else it.zh }
    }
}
