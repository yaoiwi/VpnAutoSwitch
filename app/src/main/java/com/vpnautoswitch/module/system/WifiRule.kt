package com.vpnautoswitch.module.system


/**
 * Wi-Fi 规则条目匹配。
 *
 * 早期规则只按 SSID：同名 SSID（家里两个路由器、公司每层一个 AP）没法区分。
 * 现在一条规则可以写成 `SSID|BSSID`，两段都要对上才算命中：
 *   - `HomeWiFi`           只按名字，和老配置完全一样
 *   - `HomeWiFi|aa:bb:cc:dd:ee:ff`  名字和路由器都一致才命中
 *   - `|aa:bb:cc:dd:ee:ff` 不挑名字，只认这个路由器（适合多个 AP 共用同名）
 *
 * BSSID 大小写不敏感（MAC 有大写小写两种写法），前后空格忽略。这一段只在
 * system_server 里拿得到，App 侧没有读 Wi-Fi 的权限，所以匹配逻辑放在模块侧，
 * App 只负责把用户填的字符串存进配置。
 */
internal object WifiRule {

    /** 分隔符：SSID 里可以带竖线（虽然少见），只按第一个切 */
    private const val SEP = '|'

    /**
     * 一条规则是否命中当前网络。
     *
     * @param entry 配置里的原始条目
     * @param ssid 当前 SSID，null 表示不在 Wi-Fi 上 / 系统不给名字
     * @param bssid 当前 BSSID，null 表示读不到
     */
    fun matches(entry: String, ssid: String?, bssid: String?): Boolean {
        if (entry.isEmpty()) return false
        val sep = entry.indexOf(SEP)
        if (sep < 0) {
            // 老格式：纯 SSID。BSSID 读不到也照样按名字命中，保持升级前的行为
            return ssid != null && entry == ssid
        }
        val wantSsid = entry.substring(0, sep).trim()
        val wantBssid = entry.substring(sep + 1).trim()
        // 名字段空 = 不挑名字；非空就必须精确相等
        val nameOk = wantSsid.isEmpty() || wantSsid == ssid
        if (!nameOk) return false
        // BSSID 段空 = 只按名字；非空时当前必须读得到且大小写不敏感地相等
        if (wantBssid.isEmpty()) return true
        val got = bssid?.trim() ?: return false
        return wantBssid.equals(got, ignoreCase = true)
    }

    /** 一批规则里有没有一条命中 */
    fun matchesAny(entries: Collection<String>, ssid: String?, bssid: String?): Boolean =
        ssid != null && entries.any { matches(it, ssid, bssid) }

    /**
     * 这一条是不是带 BSSID 的规则。界面用它决定要不要提示「按路由器区分」。
     */
    fun hasBssid(entry: String): Boolean =
        entry.indexOf(SEP).let { it >= 0 && entry.substring(it + 1).trim().isNotEmpty() }

    /**
     * 把规则拆成展示用的名字段。给 ConfigCleaner 判空用：竖线后全空不算有效 BSSID。
     */
    fun ssidPart(entry: String): String {
        val sep = entry.indexOf(SEP)
        return if (sep < 0) entry else entry.substring(0, sep)
    }
}
