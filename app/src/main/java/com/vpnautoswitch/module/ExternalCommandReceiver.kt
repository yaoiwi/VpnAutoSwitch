package com.vpnautoswitch.module

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Tasker / MacroDroid 外部控制的入口。
 *
 * system_server 里那个接收器用 signature 级权限保护，第三方 App 发不进去；这个接收器是
 * exported 的，专门收第三方广播：校验口令后，用本应用身份（有签名权限）转发给模块。
 *
 * 口令只在配置里存 SHA-256 摘要（[Config.externalTokenHash]）：为空时整个功能是关的，
 * 任何广播都被忽略——用户必须先到设置里设一个口令、并且只把口令告诉他信任的自动化 App。
 * 这样即使接收器对外可见，别人不知道口令也驱动不了 VPN。
 *
 * 广播示例（Tasker 的「发送广播」动作，包填本应用包名）：
 *   action = com.vpnautoswitch.module.action.EXTERNAL_ON
 *   extra  = external_token : <你设置的口令>
 */
class ExternalCommandReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != ModuleContract.ACTION_EXTERNAL_ON &&
            action != ModuleContract.ACTION_EXTERNAL_OFF &&
            action != ModuleContract.ACTION_TOGGLE_PAUSE &&
            action != ModuleContract.ACTION_EXTERNAL_QUERY &&
            action != ModuleContract.ACTION_EXTERNAL_SWITCH_GROUP &&
            action != ModuleContract.ACTION_EXTERNAL_PAUSE &&
            action != ModuleContract.ACTION_EXTERNAL_RESUME
        ) {
            return
        }

        val cfg = Config.load(context)
        // 口令为空 = 未启用外部控制，一律不转发
        if (cfg.externalTokenHash.isEmpty()) return
        // 只存摘要、输入现算摘要后常量时间比较
        if (!ExternalTokens.matches(intent.getStringExtra(ModuleContract.EXTRA_TOKEN).orEmpty(), cfg.externalTokenHash)) {
            return
        }

        // 用本应用身份转发给 system_server 的签名接收器。显式指定包 android，
        // 和磁贴 / 通知按钮走的是同一条路
        val forward = Intent(action).setPackage("android")
        intent.getStringExtra(ModuleContract.EXTRA_GROUP)?.let {
            forward.putExtra(ModuleContract.EXTRA_GROUP, it)
        }
        if (intent.hasExtra(ModuleContract.EXTRA_PAUSE_MINUTES)) {
            // 第三方 App 可能传 Int / Long / 字符串，统一换算并夹到非负；负数按手动暂停处理
            forward.putExtra(
                ModuleContract.EXTRA_PAUSE_MINUTES,
                (intent.pauseMinutesExtra() ?: 0).coerceAtLeast(0),
            )
        }
        try {
            context.sendBroadcast(forward)
        } catch (t: Throwable) {
            // 转发失败不影响其它逻辑
        }
    }
}
