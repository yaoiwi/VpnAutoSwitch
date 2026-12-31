package com.vpnautoswitch.module

import org.json.JSONArray
import org.json.JSONObject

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
