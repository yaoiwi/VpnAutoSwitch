package com.vpnautoswitch.module.system

import org.json.JSONObject

/**
 * 客户端启动方式探测的记录格式。
 *
 * 探测开关和结果都存在 Settings.Secure：App 发起探测时写开关，模块 hook 到目标客户端
 * 被启动时写结果，App 再读出来展示。这样不用改配方表就能适配新客户端。
 *
 * 记录只放「能拼出启动入口」的最小信息：action 与组件。不包含 uri/extras——那些往往带
 * 节点订阅地址等敏感数据，而且下次连接未必还是同一个节点，记下来也没用。
 */
data class LaunchProbeRecord(
    val packageName: String,
    val action: String,
    val component: String,
    val at: Long,
) {
    fun toJson(): String = JSONObject()
        .put("pkg", packageName)
        .put("action", action)
        .put("component", component)
        .put("at", at)
        .toString()

    companion object {
        /** 探测结果的保鲜期：超过 10 分钟当作过期，不展示 */
        const val MAX_AGE_MS = 10 * 60_000L

        fun parse(raw: String?): LaunchProbeRecord? {
            if (raw.isNullOrEmpty()) return null
            return try {
                val o = JSONObject(raw)
                LaunchProbeRecord(
                    packageName = o.optString("pkg"),
                    action = o.optString("action"),
                    component = o.optString("component"),
                    at = o.optLong("at", 0L),
                ).takeIf { it.action.isNotEmpty() }
            } catch (t: Throwable) {
                null
            }
        }

        /**
         * 从探测到的 action 里提取「后缀」，供 ExternalControl 拼 `<包名>.<后缀>`。
         *
         * 只认 `<探测包名>.xxx` 形式的 action：其它包或系统 action 拼出来的入口对不上，
         * 宁可返回 null 让调用方继续用默认配方。FlClash 的 `action.START`、
         * Clash 的 `action.START_CLASH` 都能这样抽出来。
         */
        fun startSuffixOf(record: LaunchProbeRecord): String? {
            val prefix = record.packageName + "."
            val action = record.action
            if (!action.startsWith(prefix)) return null
            val suffix = action.substring(prefix.length)
            return suffix.takeIf { it.isNotEmpty() && ' ' !in it }
        }
    }
}
