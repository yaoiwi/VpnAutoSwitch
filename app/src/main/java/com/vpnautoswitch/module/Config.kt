package com.vpnautoswitch.module

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/**
 * 模块配置。模块 App 负责写入，system_server 侧的 hook 通过 [ConfigProvider] 读取。
 */
data class Config(
    val enabled: Boolean = true,
    val targets: Set<String> = emptySet(),
    /** 打开这些应用时，如果 VPN 正连着就自动断开（优先级高于 [targets]） */
    val offTargets: Set<String> = emptySet(),
    val vpnPackage: String = "",
    val lockdown: Boolean = false,
    val restoreOriginal: Boolean = true,
    /** Wi-Fi 网络下是否生效 */
    val allowWifi: Boolean = true,
    /** 移动数据网络下是否生效 */
    val allowMobile: Boolean = true,
    /** VPN 开/关时是否弹 Toast */
    val toastEnabled: Boolean = true,
    /** 清设置断不掉时，是否强制停止 VPN 应用进程 */
    val forceStopVpn: Boolean = true,
    /** 从最近任务划掉应用时，即使进程仍在运行也断开 VPN */
    val disconnectOnTaskRemoved: Boolean = true,
    /**
     * 划掉任务时什么时候断开。
     *
     * [DISMISS_CURRENT] 只认「正在用的那个」，后台残留的目标被忽略；
     * [DISMISS_ANY] 目标都在后台时，划掉任意一个就断；
     * [DISMISS_ALL] 所有目标都退出（或都划掉）之后才断。
     */
    val dismissMode: String = DISMISS_ANY,
    /** 无法用后台方式拉起时，是否允许短暂打开 VPN 客户端界面（默认不允许） */
    val allowVpnUi: Boolean = false,
    /** 关闭后继续观察几秒，客户端自己把 VPN 拉回来时再关一次 */
    val offGuard: Boolean = true,
    /** 是否隐藏系统「始终开启的 VPN 已断开连接」通知 */
    val hideVpnNotification: Boolean = true,
    /** 底栏是否使用液态玻璃效果 */
    val glassBottomBar: Boolean = true,
    /** 左右滑动内容区切换标签 */
    val swipePaging: Boolean = true,
    /** 切页时的液态玻璃滑动动画 */
    val pageAnimation: Boolean = true,
    /** 悬浮底栏：滚动时自动隐藏 */
    val floatingBottomBar: Boolean = true,
    /**
     * Material 3 风格下的悬浮底栏。
     *
     * 两套风格各记各的：HyperOS 的下沉玻璃底栏是它的设计语言，M3 规范里底栏本就该贴底，
     * 所以这里默认关闭。用户在 M3 下打开后只影响 M3，切回 HyperOS 不会连带改掉那边的设置。
     */
    val md3FloatingBottomBar: Boolean = false,
    /** 点击底栏 / 列表项时震动 */
    val hapticFeedback: Boolean = true,
    /** 深浅色：system（跟随系统） / light / dark */
    val darkMode: String = "system",
    /** 界面风格：hyper（HyperOS/Miuix，默认） / md3（Material Design 3） */
    val themeStyle: String = THEME_HYPER,
    /**
     * Material 3 是否跟随壁纸取色（莫奈）。
     *
     * 打开后不再用固定的基线紫，而是让系统把它从壁纸里提取的种子色交给我们，
     * 换壁纸、换主题色，整个界面的配色会跟着变。系统低于 Android 12 时没有这套机制，
     * 会退回基线紫。
     */
    val md3Wallpaper: Boolean = true,
    /** 连上这些 Wi-Fi 时始终开启 VPN（优先于目标应用判断） */
    val wifiOn: Set<String> = emptySet(),
    /** 连上这些 Wi-Fi 时始终关闭 VPN，且不再自动开启 */
    val wifiOff: Set<String> = emptySet(),
    /**
     * 离开 [wifiOn] 里的 Wi-Fi 后是否断开 VPN。
     *
     * 默认关。多数人把「指定 Wi-Fi 开 VPN」理解成「在这条网络上总是开」，切到移动数据
     * 还要接着用；打开后语义变成「只在这些 Wi-Fi 下保持连接」——离开的瞬间就断开，
     * 哪怕目标应用还挂在后台。由用户自己选，别默认替所有人改行为。
     */
    val wifiOnOnly: Boolean = false,
    /**
     * 离开 [wifiOff] 里的 Wi-Fi 后是否把 VPN 开回来。
     *
     * 默认关。原来的语义是「只在这条网络上关」，离开后照旧停在关闭状态；打开后变成
     * 「到家断开、出门恢复」。同样由用户自己选——有人把「公司 Wi-Fi 关 VPN」当成
     * 「在公司别用」，也有人当成「只在这不连」，两种都合理，不能替他们决定。
     *
     * 只对模块自己关掉的那次生效：用户手动关的照样不恢复。
     */
    val wifiOffResume: Boolean = false,
    /**
     * 单个应用覆盖全局网络条件。
     *
     * 上面两个开关是「默认值」，这里只影响被点名的应用：比如全局允许 Wi-Fi 与移动数据，
     * 但某个下载工具设成「仅 Wi-Fi」，到移动数据下它就不会再把 VPN 拉起来。
     * 值取 [NET_WIFI] / [NET_MOBILE] / [NET_ANY]，不在表里就是跟随全局。
     */
    val networkOverride: Map<String, String> = emptyMap(),
    /** 已选应用列表按名称排序（默认按添加顺序） */
    val sortAppsByName: Boolean = false,
    /** 关闭 VPN 后保留客户端进程（下次打开应用时不用冷启动，代价是客户端常驻后台） */
    val keepClientAlive: Boolean = true,
    /**
     * 关闭时不走温和手段，直接强制停止客户端。
     *
     * 默认关：先发停止广播、点快捷磁贴，实在关不掉才强停。开着「保留客户端进程」时
     * 这两个开关互相矛盾（一个要留进程、一个要杀进程），界面上会置灰后者。
     */
    val forceStopImmediately: Boolean = false,
    /** 锁屏后等待多久断开 VPN（分钟）；需要 [disconnectOnScreenOff] 打开 */
    val screenOffMinutes: Int = 10,
    /** 锁屏超过 [screenOffMinutes] 分钟后断开 VPN（默认关） */
    val disconnectOnScreenOff: Boolean = false,
    /**
     * 常驻状态通知。
     *
     * 通知由 system_server 里的模块发出（App 不常驻，没法实时感知状态），
     * 所以通知归属会显示成「Android 系统」，这是权限决定的，不是 bug。
     */
    val statusNotification: Boolean = false,
    /**
     * 日志与诊断报告里显示完整的 Wi-Fi 名称。
     *
     * 默认关：SSID 常常带着姓名、房号、公司名，而排障的标准动作是把日志贴到 issue。
     * 关掉时显示成 `Ho***Fi`，同一个名字在日志里始终是同一个样子，照样能对比「切没切网」。
     */
    val fullSsid: Boolean = false,
    /**
     * 规则组：一个组对应一个客户端。
     *
     * 空列表表示走「默认组」——就是上面那些顶层字段，行为和以前完全一样。
     * 非空时，顶层 [targets] / [wifiOn] / [vpnPackage] 依然算第一组，组列表是
     * 在它之外追加的。这样老配置不用迁移，新配置也不必把三十多个字段复制 N 份。
     */
    val rules: List<VpnRule> = emptyList(),
    /** 按时段自动开关 VPN（默认关）。配合 [scheduleStart] / [scheduleEnd] / [scheduleDays] */
    val scheduleEnabled: Boolean = false,
    /** 窗口起点：当天第几分钟（0..1439） */
    val scheduleStart: Int = 9 * 60,
    /** 窗口终点：当天第几分钟（0..1439）；小于起点表示跨午夜 */
    val scheduleEnd: Int = 18 * 60,
    /** 允许的星期（Calendar 的 1..7）；空集合表示每天 */
    val scheduleDays: Set<Int> = emptySet(),
    /**
     * 离开窗口时是否断开 VPN。
     *
     * 默认关：时段只负责「窗口内把 VPN 拉起来」，离开后照旧由目标应用 / Wi-Fi 规则决定，
     * 不会到点就断。打开后语义变成「只在这个时段用」——出窗口的那一刻就断开，
     * 哪怕目标应用还开着。和 Wi-Fi 的 wifiOnOnly 是同一类选择，用户自己定。
     */
    val scheduleOffOutside: Boolean = false,
    /**
     * 低电量保护：电量不高于 [batteryLowThreshold] 且未充电时，断开 VPN 并保持关闭；
     * 电量回升（滞回 +5%）或插上充电器后解除，恢复正常规则。默认关。
     */
    val batteryLowEnabled: Boolean = false,
    /** 触发阈值（百分比 5..50），默认 20 */
    val batteryLowThreshold: Int = 20,
    /**
     * 实验性：目标应用退到后台（界面不可见）后自动断开 VPN。
     *
     * 默认关。现有逻辑看进程是否存活：按 Home 或切到别的应用后进程还在，VPN 就一直连着。
     * 打开后改看进程 importance：前台、分屏、小窗、画中画、带前台服务的应用仍算「在场」，
     * 离开界面超过 10 秒才断；期间切回来会取消。不同 ROM 对小窗的进程分级不一致，
     * 可能误断，所以标成实验性、默认关闭。
     */
    val closeOnBackground: Boolean = false,
    /**
     * 「退出后自动断开」的白名单：只有列在这里的应用才会在退到后台时断开。
     *
     * 全局开关是总闸：没打开时名单里有什么都不生效；打开后未勾选的应用
     * （包括从未单独设过的）也不会自动断开。工作表（默认组、规则组）共享这份名单。
     */
    val closeOnBackgroundApps: Set<String> = emptySet(),
    /**
     * 界面语言：system（跟随系统） / zh / en。
     *
     * 模块运行在 system_server，读不到 App 的 ui_prefs；模块侧弹的 Toast 需要这份拷贝。
     * 设置页切换语言时同步写入，App 启动时再以 ui_prefs 为准对齐一次。
     */
    val language: String = LANGUAGE_SYSTEM,
    /**
     * 状态通知广播的签名密钥。
     *
     * App 首次启动时随机生成，只经受限 ConfigProvider 提供给 system_server；
     * Android 14 以下拿不到广播发送方 uid，模块发通知广播时带上用它算出的签名，
     * 接收方校验通过才认，避免本机其它应用伪造或撤掉常驻通知。
     * 不写进 Settings.Secure 镜像（那里全局可读）。
     */
    val notifyKey: String = "",
    /**
     * Tasker / MacroDroid 外部控制口令。
     *
     * 空字符串表示不启用外部控制（默认）：ExternalCommandReceiver 会直接忽略所有广播。
     * 设置一个非空口令后，第三方广播必须带同样的 extra 才会被转发给模块。
     * 放在 config 里随其它设置一起保存；导出备份时会剔除，避免口令跟着 JSON 外流。
     */
    val externalToken: String = "",
) {

    /** 某个应用生效的网络条件：有覆盖用覆盖，否则看全局 */
    fun networkModeOf(packageName: String): String =
        networkOverride[packageName]?.takeIf { it.isNotEmpty() } ?: NET_FOLLOW

    /** 某个应用退出后是否会自动断开：总闸打开且应用在名单里才生效 */
    fun closeOnBackgroundOf(packageName: String): Boolean =
        closeOnBackground && packageName in closeOnBackgroundApps

    /** 配置里所有被当作目标的应用：默认组 + 全部规则组 */
    fun allTargets(): Set<String> {
        val out = LinkedHashSet<String>(targets)
        rules.forEach { out.addAll(it.targets) }
        return out
    }

    /** 白名单里只保留仍是目标的应用，避免移出目标后还留着孤儿项 */
    fun pruneBackgroundApps(): Config {
        val kept = closeOnBackgroundApps intersect allTargets()
        return if (kept.size == closeOnBackgroundApps.size) this
        else copy(closeOnBackgroundApps = kept)
    }

    /**
     * 把配置解析成「以某个客户端为准」的等效配置。
     *
     * 引擎整套逻辑都是按单客户端写的，多组只在入口处做一次翻译：把该组的
     * target / wifiOn / vpnPackage 换到顶层，其余三十多个开关保持全局。
     * 这样关旧客户端、开新客户端都只需要 `forClient(包名)`，不用把每个字段都改成按组存。
     *
     * @param ruleId 已知是哪一组时传进来。同一个客户端被两个组用的时候，
     *   只按包名找会拿到第一组的应用清单，切换过去就会算错目标。
     */
    fun forClient(packageName: String, ruleId: String? = null): Config {
        if (packageName.isEmpty() && ruleId == null) return this
        // 空串是「默认组」的 id，不是「没指定」。不区分的话会落到按包名猜的分支，
        // 默认组和某个规则组共用同一客户端时就会拿到错的应用清单
        if (ruleId != null && ruleId.isEmpty()) {
            return if (packageName.isEmpty()) this else copy(vpnPackage = packageName)
        }
        val rule = (ruleId?.let { id -> rules.firstOrNull { it.id == id && it.enabled } })
            ?: rules.firstOrNull { it.vpnPackage == packageName && it.enabled }
        if (rule == null) {
            // 没有对应的组：要么是默认组，要么是用户手动开的别的客户端
            return if (packageName.isEmpty()) this else copy(vpnPackage = packageName)
        }
        return copy(
            vpnPackage = rule.vpnPackage,
            targets = rule.targets,
            wifiOn = rule.wifiOn,
        )
    }

    /**
     * 默认组：顶层那套配置在切换队列里的表示。
     *
     * id 是空串（见 [forClient]），标签为空，其余照抄顶层。有它之后「切回默认组」
     * 和「切到某个规则组」走同一条路，不用在控制链里到处判 if。
     */
    fun defaultRule(): VpnRule = VpnRule(
        id = "",
        label = "",
        vpnPackage = vpnPackage,
        targets = targets,
        wifiOn = wifiOn,
    )

    /** 配置里出现过的所有客户端包名：默认组 + 每个规则组，用来在重启后认出「现在开着谁」 */
    fun knownClients(): Set<String> {
        val out = LinkedHashSet<String>(rules.size + 1)
        if (vpnPackage.isNotEmpty()) out.add(vpnPackage)
        rules.forEach { if (it.vpnPackage.isNotEmpty()) out.add(it.vpnPackage) }
        return out
    }

    /**
     * 有没有能用的客户端。
     *
     * 多组之后「没选客户端」不能只看顶层 [vpnPackage]：只配了规则组、没配默认组
     * 是合法配置，用顶层判会把模块当成没配好、直接关掉正在跑的 VPN。
     */
    fun hasAnyClient(): Boolean = knownClients().isNotEmpty()

    fun toJson(): String {
        val o = JSONObject()
        o.put("app", "vpn-autoswitch")
        o.put("schema", SCHEMA)
        o.put("enabled", enabled)
        o.put("targets", JSONArray(targets.toList()))
        o.put("offTargets", JSONArray(offTargets.toList()))
        o.put("vpn", vpnPackage)
        o.put("lockdown", lockdown)
        o.put("restore", restoreOriginal)
        o.put("allowWifi", allowWifi)
        o.put("allowMobile", allowMobile)
        o.put("toast", toastEnabled)
        o.put("forceStop", forceStopVpn)
        o.put("taskRemoved", disconnectOnTaskRemoved)
        o.put("dismissMode", dismissMode)
        // 旧版模块只认这个布尔：留着，免得它把「任意目标」读成「只断当前应用」
        o.put("anyDismiss", dismissMode != DISMISS_CURRENT)
        o.put("allowVpnUi", allowVpnUi)
        o.put("offGuard", offGuard)
        o.put("hideVpnNotif", hideVpnNotification)
        o.put("glassBar", glassBottomBar)
        o.put("swipe", swipePaging)
        o.put("pageAnim", pageAnimation)
        o.put("floatingBar", floatingBottomBar)
        o.put("md3FloatingBar", md3FloatingBottomBar)
        o.put("haptic", hapticFeedback)
        o.put("darkMode", darkMode)
        o.put("themeStyle", themeStyle)
        o.put("md3Wallpaper", md3Wallpaper)
        o.put("wifiOn", JSONArray(wifiOn.toList()))
        o.put("wifiOff", JSONArray(wifiOff.toList()))
        o.put("wifiOnOnly", wifiOnOnly)
        o.put("wifiOffResume", wifiOffResume)
        val ov = JSONObject()
        networkOverride.forEach { (pkg, mode) -> if (mode.isNotEmpty()) ov.put(pkg, mode) }
        o.put("netOverride", ov)
        o.put("statusNotif", statusNotification)
        o.put("sortApps", sortAppsByName)
        o.put("keepAlive", keepClientAlive)
        o.put("forceStopNow", forceStopImmediately)
        o.put("screenOff", disconnectOnScreenOff)
        o.put("screenOffMin", screenOffMinutes)
        o.put("fullSsid", fullSsid)
        if (rules.isNotEmpty()) {
            val arr = JSONArray()
            rules.forEach { arr.put(it.toJson()) }
            o.put("rules", arr)
        }
        o.put("schedOn", scheduleEnabled)
        o.put("schedStart", scheduleStart)
        o.put("schedEnd", scheduleEnd)
        o.put("schedOffOutside", scheduleOffOutside)
        val days = JSONArray()
        scheduleDays.sorted().forEach { days.put(it) }
        o.put("schedDays", days)
        o.put("battLow", batteryLowEnabled)
        o.put("battPct", batteryLowThreshold)
        o.put("closeOnBg", closeOnBackground)
        if (closeOnBackgroundApps.isNotEmpty()) {
            o.put("closeOnBgApps", JSONArray(closeOnBackgroundApps.sorted()))
        }
        o.put("lang", language)
        if (notifyKey.isNotEmpty()) o.put("nkey", notifyKey)
        if (externalToken.isNotEmpty()) o.put("extToken", externalToken)
        return o.toString()
    }

    /** 供受限 ConfigProvider 返回：外部控制口令不外流，签名密钥只给 system_server */
    fun redactedForProvider(): Config = copy(externalToken = "")

    /** 供 Settings.Secure 镜像：那里全局可读，口令与通知签名密钥都不能落盘 */
    fun redactedForMirror(): Config = copy(externalToken = "", notifyKey = "")

    companion object {
        const val PREFS_NAME = "vpn_autoswitch_config"
        internal const val KEY_JSON = "config_json"

        /**
         * 配置结构版本。
         *
         * 2：多了「单应用网络覆盖」与「常驻状态通知」。
         * 3：多了 [Config.fullSsid]。旧版本读到新配置只会忽略这个键，行为不变。
         * 4：多了 [Config.rules]。键缺省时和 3 完全一样；旧模块读到只会忽略，
         *   降级成「只认默认组」，不会误把别的组的应用当成自己的目标。
         * 5：多了 [Config.wifiOnOnly]。缺省 false，和 4 的行为一致。
         * 6：多了 [Config.wifiOffResume]。缺省 false，和 5 的行为一致。
         * 7：多了时段触发（schedOn / schedStart / schedEnd / schedDays / schedOffOutside）。
         *   缺省关，和 6 的行为一致；旧模块读到只会忽略这些键。
         * 8：多了低电量保护（battLow / battPct）。缺省关，和 7 的行为一致；
         *   旧模块读到只会忽略这两个键。
         * 9：多了实验性「退出后自动断开」（closeOnBg）。缺省关，和 8 的行为一致；
         *   旧模块读到只会忽略这个键。
         * 10：多了退出断开的单应用生效名单（closeOnBgApps），配合全局总闸使用；
         *   未勾选的应用默认不生效。旧版 10 的覆盖对象（closeOnBgOverride）读取时
         *   会把 true 项迁进名单，旧版模块读到新字段只会忽略数组。
         * 11：多了界面语言（lang），供 system_server 侧的 Toast 跟随 App 语言。
         *   缺省 system，旧模块读到只会忽略这个键。
         * 12：多了状态通知广播签名密钥（nkey），供 Android 14 以下校验广播来源。
         *   缺省空，旧模块读到只会忽略这个键。
         */
        const val SCHEMA = 12

        /** 界面语言：跟随系统 */
        const val LANGUAGE_SYSTEM = "system"

        /** 界面语言：简体中文 */
        const val LANGUAGE_ZH = "zh"

        /** 界面语言：English */
        const val LANGUAGE_EN = "en"

        internal fun normalizeLanguage(raw: String): String = when (raw) {
            LANGUAGE_ZH, LANGUAGE_EN -> raw
            else -> LANGUAGE_SYSTEM
        }

        /** 配置 provider 的调用方白名单：只允许本应用与 system_server */
        fun isAllowedProviderCaller(callingUid: Int, selfUid: Int): Boolean =
            callingUid == selfUid || callingUid == android.os.Process.SYSTEM_UID

        /** 界面风格：HyperOS / Miuix 那套 */
        const val THEME_HYPER = "hyper"

        /** 界面风格：Material Design 3 */
        const val THEME_MD3 = "md3"

        /** 应用网络条件：跟随全局 */
        const val NET_FOLLOW = ""

        /** 应用网络条件：仅 Wi-Fi 下生效 */
        const val NET_WIFI = "wifi"

        /** 应用网络条件：仅移动数据下生效 */
        const val NET_MOBILE = "mobile"

        /** 应用网络条件：任何网络下都生效（即便全局关了某种网络） */
        const val NET_ANY = "any"

        /** 划掉任务时：只断「正在用的那个」 */
        const val DISMISS_CURRENT = "current"

        /** 划掉任务时：目标都在后台，划掉任意一个就断 */
        const val DISMISS_ANY = "any"

        /** 划掉任务时：所有目标都退出后才断 */
        const val DISMISS_ALL = "all"

        /**
         * 把配置里的两个键归到一个档位上。
         *
         * 新键认得出就用新键；认不出（老配置、手改成乱码）就退回 [legacyAny]，
         * 不要直接吞成默认值——那会让用户明明关过「任意目标」却又被打开。
         */
        fun dismissModeOf(raw: String?, legacyAny: Boolean): String = when (raw) {
            DISMISS_CURRENT, DISMISS_ANY, DISMISS_ALL -> raw
            else -> if (legacyAny) DISMISS_ANY else DISMISS_CURRENT
        }

        private val NET_MODES = setOf(NET_WIFI, NET_MOBILE, NET_ANY)

        fun parse(raw: String?): Config? {
            if (raw.isNullOrEmpty()) return null
            return try {
                val o = JSONObject(raw)
                val set = readSet(o.optJSONArray("targets"))
                val offSet = readSet(o.optJSONArray("offTargets"))
                Config(
                    enabled = o.optBoolean("enabled", true),
                    targets = set,
                    offTargets = offSet,
                    vpnPackage = o.optString("vpn", ""),
                    lockdown = o.optBoolean("lockdown", false),
                    restoreOriginal = o.optBoolean("restore", true),
                    allowWifi = o.optBoolean("allowWifi", true),
                    allowMobile = o.optBoolean("allowMobile", true),
                    toastEnabled = o.optBoolean("toast", true),
                    forceStopVpn = o.optBoolean("forceStop", true),
                    disconnectOnTaskRemoved = o.optBoolean("taskRemoved", true),
                    dismissMode = dismissModeOf(
                        raw = o.optString("dismissMode", ""),
                        // 老配置没这个键，按原来的布尔还原，别把用户的设置读丢
                        legacyAny = o.optBoolean("anyDismiss", true),
                    ),
                    allowVpnUi = o.optBoolean("allowVpnUi", false),
                    offGuard = o.optBoolean("offGuard", true),
                    hideVpnNotification = o.optBoolean("hideVpnNotif", true),
                    glassBottomBar = o.optBoolean("glassBar", true),
                    swipePaging = o.optBoolean("swipe", true),
                    pageAnimation = o.optBoolean("pageAnim", true),
                    floatingBottomBar = o.optBoolean("floatingBar", true),
                    md3FloatingBottomBar = o.optBoolean("md3FloatingBar", false),
                    hapticFeedback = o.optBoolean("haptic", true),
                    wifiOn = readSet(o.optJSONArray("wifiOn")),
                    wifiOff = readSet(o.optJSONArray("wifiOff")),
                    wifiOnOnly = o.optBoolean("wifiOnOnly", false),
                    wifiOffResume = o.optBoolean("wifiOffResume", false),
                    networkOverride = readOverrides(o.optJSONObject("netOverride")),
                    statusNotification = o.optBoolean("statusNotif", false),
                    sortAppsByName = o.optBoolean("sortApps", false),
                    keepClientAlive = o.optBoolean("keepAlive", true),
                    forceStopImmediately = o.optBoolean("forceStopNow", false),
                    disconnectOnScreenOff = o.optBoolean("screenOff", false),
                    screenOffMinutes = o.optInt("screenOffMin", 10).coerceIn(1, 120),
                    fullSsid = o.optBoolean("fullSsid", false),
                    rules = readRules(o.optJSONArray("rules")),
                    scheduleEnabled = o.optBoolean("schedOn", false),
                    scheduleStart = o.optInt("schedStart", 9 * 60).coerceIn(0, 1439),
                    scheduleEnd = o.optInt("schedEnd", 18 * 60).coerceIn(0, 1439),
                    scheduleDays = readDays(o.optJSONArray("schedDays")),
                    scheduleOffOutside = o.optBoolean("schedOffOutside", false),
                    batteryLowEnabled = o.optBoolean("battLow", false),
                    batteryLowThreshold = o.optInt("battPct", 20).coerceIn(5, 50),
                    closeOnBackground = o.optBoolean("closeOnBg", false),
                    closeOnBackgroundApps = readBackgroundApps(o),
                    externalToken = o.optString("extToken", ""),
                    language = normalizeLanguage(o.optString("lang", LANGUAGE_SYSTEM)),
                    notifyKey = o.optString("nkey", ""),
                    darkMode = when (o.optString("darkMode", "system")) {
                        "dark" -> "dark"
                        "light" -> "light"
                        else -> "system"
                    },
                    themeStyle = if (o.optString("themeStyle", THEME_HYPER) == THEME_MD3) {
                        THEME_MD3
                    } else {
                        THEME_HYPER
                    },
                    md3Wallpaper = o.optBoolean("md3Wallpaper", true)
                )
            } catch (t: Throwable) {
                null
            }
        }

        private fun readSet(arr: JSONArray?): Set<String> {
            if (arr == null) return emptySet()
            val set = LinkedHashSet<String>(arr.length())
            for (i in 0 until arr.length()) {
                val p = arr.optString(i, "")
                if (p.isNotEmpty()) set.add(p)
            }
            return set
        }

        /**
         * 规则组：id 或客户端为空的一律丢掉。
         *
         * 这两个字段缺一个，这一组就没法被切过来（认不出、也拉不起来），
         * 留在列表里只会让「第几个组」这种序号和界面上的对不上。
         */
        private fun readRules(arr: JSONArray?): List<VpnRule> {
            if (arr == null) return emptyList()
            val out = ArrayList<VpnRule>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "")
                val pkg = o.optString("vpn", "")
                if (id.isEmpty() || pkg.isEmpty()) continue
                out.add(
                    VpnRule(
                        id = id,
                        label = o.optString("label", ""),
                        enabled = o.optBoolean("on", true),
                        vpnPackage = pkg,
                        targets = readSet(o.optJSONArray("targets")),
                        wifiOn = readSet(o.optJSONArray("wifiOn")),
                    ),
                )
            }
            return out
        }

        /** 星期集合：只收 Calendar 的 1..7，非法值丢掉；空集合表示每天 */
        private fun readDays(arr: JSONArray?): Set<Int> {
            if (arr == null) return emptySet()
            val set = LinkedHashSet<Int>()
            for (i in 0 until arr.length()) {
                val d = arr.optInt(i, -1)
                if (d in 1..7) set.add(d)
            }
            return set
        }

        /** 非法值直接丢掉：宁可退回「跟随全局」，也不要让一个拼错的模式让应用永远不触发 */
        private fun readOverrides(obj: JSONObject?): Map<String, String> {
            if (obj == null) return emptyMap()
            val out = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                val mode = obj.optString(pkg, "")
                if (pkg.isNotEmpty() && mode in NET_MODES) out[pkg] = mode
            }
            return out
        }

        /** 白名单：新字段是数组；旧测试包可能还留着覆盖对象，只迁 true 的项 */
        private fun readBackgroundApps(o: JSONObject): Set<String> {
            val arr = o.optJSONArray("closeOnBgApps")
            if (arr != null) return readSet(arr)
            val legacy = readBoolOverrides(o.optJSONObject("closeOnBgOverride"))
            return legacy.filterValues { it }.keys
        }

        private fun readBoolOverrides(obj: JSONObject?): Map<String, Boolean> {
            if (obj == null) return emptyMap()
            val out = LinkedHashMap<String, Boolean>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                if (pkg.isEmpty()) continue
                when (val raw = obj.opt(pkg)) {
                    is Boolean -> out[pkg] = raw
                    is String -> when (raw.lowercase()) {
                        "on", "true", "1" -> out[pkg] = true
                        "off", "false", "0" -> out[pkg] = false
                    }
                }
            }
            return out
        }

        fun load(ctx: Context): Config {
            val raw = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_JSON, null)
            return parse(raw) ?: Config()
        }

        fun save(ctx: Context, config: Config) {
            // apply 而不是 commit：ConfigProvider 在同一进程读 SharedPreferences 内存值，
            // 写完立刻可见；磁盘落盘交给系统调度，避免主线程改设置时同步等 IO
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit { putString(KEY_JSON, config.toJson()) }
        }
    }
}

/**
 * 一个规则组：一组应用 / 一个 Wi-Fi，对应一个 VPN 客户端。
 *
 * 只放「跟组有关」的四个字段。toast、强停、划掉任务、锁屏断开这些全都还是全局的——
 * 它们描述的是「模块怎么干活」，不是「用哪个客户端」，按组存只会让用户配 N 遍。
 *
 * 命中条件是「或」：应用在前台，或者当前 Wi-Fi 在这个组的 [wifiOn] 里。
 * 后者不需要配任何应用，场景就是「连上家里的 Wi-Fi 就全局走旁路由」。
 */
data class VpnRule(
    /** 稳定 id，改名换客户端都不变；切换编排和诊断靠它认人 */
    val id: String,
    /** 用户起的名字，例如「科学上网」「内网穿透」；空的时候界面上退化成客户端名 */
    val label: String = "",
    /** 关掉只是不参与匹配，配置留着，不用重新配 */
    val enabled: Boolean = true,
    val vpnPackage: String = "",
    val targets: Set<String> = emptySet(),
    val wifiOn: Set<String> = emptySet(),
) {

    /** 界面上怎么称呼这一组：没起名就用客户端包名，总比「未命名」有信息量 */
    fun displayName(): String = label.takeIf { it.isNotBlank() } ?: vpnPackage

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("label", label)
        o.put("on", enabled)
        o.put("vpn", vpnPackage)
        o.put("targets", JSONArray(targets.toList()))
        o.put("wifiOn", JSONArray(wifiOn.toList()))
        return o
    }

    companion object {
        /** 新建一组时用的 id：时间戳足够，用户不会在一毫秒内建两个组 */
        fun newId(at: Long = System.currentTimeMillis()): String = "g$at"
    }
}
