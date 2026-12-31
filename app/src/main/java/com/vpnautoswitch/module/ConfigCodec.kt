package com.vpnautoswitch.module

import org.json.JSONArray
import org.json.JSONObject

/**
 * 配置 JSON 的解析与兼容迁移。
 *
 * 历史版本字段的兼容分支只会越堆越多，单独放一个文件，让 [Config] 主数据类保持可读。
 * 所有解析失败都退回 null，由调用方决定用默认配置还是跳过这一份。
 */
internal object ConfigCodec {

    private val NET_MODES = setOf(Config.NET_WIFI, Config.NET_MOBILE, Config.NET_ANY)

    fun parse(raw: String?): Config? {
        if (raw.isNullOrEmpty()) return null
        return try {
            val o = JSONObject(raw)
            // 别的应用 / 别的格式的 JSON 不要当成自己的配置解析；旧配置没有 app 键仍接受
            val app = o.optString("app", "")
            if (app.isNotEmpty() && app != "vpn-autoswitch") return null
            // 未来版本的配置结构可能改过字段含义，读不懂就别猜，让调用方回退旧镜像
            val schema = o.optInt("schema", 0)
            if (schema > Config.SCHEMA) return null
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
                dismissMode = Config.dismissModeOf(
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
                closeOnBgDelaySec = o.optInt("closeOnBgDelay", 10).coerceIn(3, 120),
                chargeOnly = o.optBoolean("chargeOnly", false),
                // 12 及以前的配置存的是明文 extToken：读到时转成摘要，下次保存就只剩摘要
                externalTokenHash = o.optString("extTokenHash", "").ifEmpty {
                    ExternalTokens.hash(o.optString("extToken", ""))
                },
                language = Config.normalizeLanguage(o.optString("lang", Config.LANGUAGE_SYSTEM)),
                notifyKey = o.optString("nkey", ""),
                darkMode = when (o.optString("darkMode", "system")) {
                    "dark" -> "dark"
                    "light" -> "light"
                    else -> "system"
                },
                themeStyle = if (o.optString("themeStyle", Config.THEME_HYPER) == Config.THEME_MD3) {
                    Config.THEME_MD3
                } else {
                    Config.THEME_HYPER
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
        val seen = HashSet<String>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "")
            val pkg = o.optString("vpn", "")
            // 重复 id 会让切换和诊断认错组，只保留第一条
            if (id.isEmpty() || pkg.isEmpty() || !seen.add(id)) continue
            out.add(
                VpnRule(
                    id = id,
                    label = o.optString("label", ""),
                    enabled = o.optBoolean("on", true),
                    vpnPackage = pkg,
                    targets = readSet(o.optJSONArray("targets")),
                    wifiOn = readSet(o.optJSONArray("wifiOn")),
                    scheduleEnabled = o.optBoolean("schedOn", false),
                    scheduleStart = o.optInt("schedStart", 9 * 60).coerceIn(0, 1439),
                    scheduleEnd = o.optInt("schedEnd", 18 * 60).coerceIn(0, 1439),
                    scheduleDays = readDays(o.optJSONArray("schedDays")),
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
}
