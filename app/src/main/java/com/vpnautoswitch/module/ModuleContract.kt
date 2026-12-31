package com.vpnautoswitch.module


/** App 进程与 system_server 模块之间共用的常量。 */
object ModuleContract {

    /** 快捷磁贴 / App 请求切换「暂停自动联动」 */
    const val ACTION_TOGGLE_PAUSE = "com.vpnautoswitch.module.action.TOGGLE_PAUSE"

    /** 定时暂停自动联动；extra [EXTRA_PAUSE_MINUTES] 为分钟数，0 表示一直暂停到手动恢复 */
    const val ACTION_PAUSE_FOR = "com.vpnautoswitch.module.action.PAUSE_FOR"

    /** 定时暂停到期时由 AlarmManager 唤醒模块自身（只在 system_server 内部注册接收器） */
    const val ACTION_PAUSE_EXPIRED = "com.vpnautoswitch.module.action.PAUSE_EXPIRED"

    /** 时段边界到点时由 AlarmManager 唤醒模块自身（只在 system_server 内部注册接收器） */
    const val ACTION_SCHEDULE_BOUNDARY = "com.vpnautoswitch.module.action.SCHEDULE_BOUNDARY"

    /** 锁屏延时断开到点时由 AlarmManager 唤醒模块自身（只在 system_server 内部注册接收器） */
    const val ACTION_SCREEN_OFF_TIMEOUT = "com.vpnautoswitch.module.action.SCREEN_OFF_TIMEOUT"

    /** 定时暂停的分钟数（Int）；也用于外部广播 EXTERNAL_PAUSE 指定暂停时长 */
    const val EXTRA_PAUSE_MINUTES = "pause_minutes"

    /** 通知栏 / 磁贴长按菜单的「立即连接」：执行一次手动连接 */
    const val ACTION_MANUAL_ON = "com.vpnautoswitch.module.action.MANUAL_ON"

    /** 通知栏 / 磁贴长按菜单的「立即断开」：断开并压住自动重连 */
    const val ACTION_MANUAL_OFF = "com.vpnautoswitch.module.action.MANUAL_OFF"

    /** 磁贴长按菜单 / App 内切换强制规则组；extra 带组 id / 名称，空表示恢复自动 */
    const val ACTION_SWITCH_GROUP = "com.vpnautoswitch.module.action.SWITCH_GROUP"

    /** 当前手动指定的规则组：auto / 空串（默认组）/ 组 id */
    const val FORCED_GROUP_KEY = "vpn_autoswitch_forced_group"

    /** App 请求测试指定 VPN 客户端的启动方式 */
    const val ACTION_TEST_CLIENT = "com.vpnautoswitch.module.action.TEST_CLIENT"

    /** App 请求清除已记住的客户端启动方式 */
    const val ACTION_FORGET_CLIENT = "com.vpnautoswitch.module.action.FORGET_CLIENT"

    // ---- Tasker / MacroDroid 外部控制。第三方 App 广播给本 App 的 ExternalCommandReceiver，
    //      后者校验口令后转发给 system_server 的签名接收器。系统侧只认这几个 action。
    /** 外部请求连接 VPN */
    const val ACTION_EXTERNAL_ON = "com.vpnautoswitch.module.action.EXTERNAL_ON"

    /** 外部请求断开 VPN */
    const val ACTION_EXTERNAL_OFF = "com.vpnautoswitch.module.action.EXTERNAL_OFF"

    /** 外部请求查询当前状态：模块立即重播一条状态广播 */
    const val ACTION_EXTERNAL_QUERY = "com.vpnautoswitch.module.action.EXTERNAL_QUERY"

    /** 外部请求暂停自动联动（等同磁贴点一下进入暂停） */
    const val ACTION_EXTERNAL_PAUSE = "com.vpnautoswitch.module.action.EXTERNAL_PAUSE"

    /** 外部请求恢复自动联动 */
    const val ACTION_EXTERNAL_RESUME = "com.vpnautoswitch.module.action.EXTERNAL_RESUME"

    /** 外部请求切换到某条规则组；extra 带组 id 或名称，空 / auto 恢复自动 */
    const val ACTION_EXTERNAL_SWITCH_GROUP = "com.vpnautoswitch.module.action.EXTERNAL_SWITCH_GROUP"

    /** 外部切换规则组的目标：组 id 或名称；空 / auto 表示恢复自动匹配 */
    const val EXTRA_GROUP = "group"

    /** 模块状态变化时对外广播（供 Tasker / MacroDroid 的「收到广播」事件监听） */
    const val ACTION_STATE_CHANGED = "com.vpnautoswitch.action.VPN_STATE_CHANGED"

    /** 外部控制口令：第三方广播必须带这个 extra，空口令时不校验 */
    const val EXTRA_TOKEN = "external_token"
    const val EXTRA_STATE_ON = "state_on"
    const val EXTRA_STATE_RULE = "state_rule"
    const val EXTRA_STATE_SINCE = "state_since"

    /** 当前使用的 VPN 客户端包名，未选择时为空 */
    const val EXTRA_STATE_PKG = "state_pkg"

    /** 扩展字段的签名（HMAC，密钥为外部控制口令摘要）；监听方可据此校验广播确实来自本模块 */
    const val EXTRA_STATE_SIG = "state_sig"

    /** 自动联动是否处于暂停 */
    const val EXTRA_STATE_PAUSED = "state_paused"

    /** 当前规则的简短原因（中文原文，供自动化判断/展示） */
    const val EXTRA_STATE_REASON = "state_reason"

    /** 当前驱动这一拍的规则组 id（默认组为空串） */
    const val EXTRA_STATE_GROUP = "state_group"

    /** 当前驱动这一拍的规则组名称（默认组为「默认组」） */
    const val EXTRA_STATE_GROUP_NAME = "state_group_name"

    /** 手动指定的规则组：auto / 空串（强制默认组）/ 组 id */
    const val EXTRA_STATE_FORCED_GROUP = "state_forced_group"

    /** 是否正在充电 */
    const val EXTRA_STATE_CHARGING = "state_charging"

    /** 当前电量百分比；未知时为 -1 */
    const val EXTRA_STATE_BATTERY = "state_battery"

    // ---- 客户端启动方式探测。App 发起，模块 hook 到目标客户端被启动时记录入口 ----
    const val ACTION_START_PROBE = "com.vpnautoswitch.module.action.START_PROBE"
    const val ACTION_STOP_PROBE = "com.vpnautoswitch.module.action.STOP_PROBE"
    const val EXTRA_PROBE_PACKAGE = "probe_package"

    /** 探测中的客户端包名（模块写 App 读，空表示没在探测） */
    const val PROBE_PACKAGE_KEY = "vpn_autoswitch_probe_pkg"

    /** 探测结果（JSON，见 LaunchProbeRecord） */
    const val PROBE_RESULT_KEY = "vpn_autoswitch_probe_result"

    /**
     * system_server 通知 App 刷新常驻状态通知（由 App 自己发，归属和图标才是本应用）。
     *
     * 接收器 exported；Android 14+ 校验发送方 uid 为 SYSTEM_UID，
     * Android 14 以下靠 [EXTRA_NOTIFY_SIG] 的共享密钥签名校验。
     */
    const val ACTION_STATUS_NOTIFY = "com.vpnautoswitch.module.action.STATUS_NOTIFY"

    const val EXTRA_CLIENT_PACKAGE = "client_package"
    const val EXTRA_CLIENT_MODE = "client_mode"

    /** 状态通知的字段：on=false 表示撤掉，其余是正文内容 */
    const val EXTRA_STATUS_ON = "status_on"
    const val EXTRA_STATUS_TITLE = "status_title"
    const val EXTRA_STATUS_TEXT = "status_text"

    /** 点通知要打开的包（VPN 客户端），为空时退回本应用 */
    const val EXTRA_STATUS_PKG = "status_pkg"

    /** 隧道连上的墙钟时刻，通知用正计时显示「已连接多久」；0 表示没连 */
    const val EXTRA_STATUS_SINCE = "status_since"

    /** 自动联动是否暂停，通知上的「暂停 / 恢复」按钮据此切换文案 */
    const val EXTRA_STATUS_PAUSED = "status_paused"

    /** 广播签名，Android 14 以下用来校验发送方是 system_server */
    const val EXTRA_NOTIFY_SIG = "status_sig"

    /**
     * 状态通知的当前内容，system_server 写、App 读。
     *
     * 广播只在 App 进程能被拉起时有效（被强停、后台受限都会漏），
     * 所以内容同时留一份在这里：App 下次启动时读出来补发，通知不会一直缺着。
     */
    const val STATUS_STATE_KEY = "vpn_autoswitch_status_notify"

    /** 完整暂停状态：`0` 或 `1|<到期毫秒>`（到期 0 = 手动暂停），由 system_server 一次写入，App 与磁贴只读 */
    const val PAUSED_STATE_KEY = "vpn_autoswitch_paused_state"

    /** 暂停标记（旧版键，2.2.2 起仅作降级兼容的镜像） */
    const val PAUSED_KEY = "vpn_autoswitch_paused"

    /** 定时暂停的到期时刻（旧版键，2.2.2 起仅作降级兼容的镜像） */
    const val PAUSED_UNTIL_KEY = "vpn_autoswitch_paused_until"

    /**
     * 模块是否正接管着 VPN（1 = 已接管且隧道应当在）。
     *
     * 磁贴靠它判断亮不亮。以前磁贴看的是 [com.vpnautoswitch.module.system.HEARTBEAT_KEY]，
     * 那只是「模块进程还在跑」——模块一直跑，所以划掉应用、VPN 已经关了，磁贴却始终亮着。
     */
    const val ACTIVE_KEY = "vpn_autoswitch_active"
}

/**
 * 读取 [ModuleContract.EXTRA_PAUSE_MINUTES]：外部自动化 App 可能传 Int、Long 或字符串，
 * 统一换算成 Int；没带或无法解析时返回 null。
 */
internal fun android.content.Intent.pauseMinutesExtra(): Int? {
    val raw = extras?.get(ModuleContract.EXTRA_PAUSE_MINUTES) ?: return null
    return when (raw) {
        is Number -> raw.toInt()
        is String -> raw.trim().toIntOrNull()
        else -> null
    }
}
