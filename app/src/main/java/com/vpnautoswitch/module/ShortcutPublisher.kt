package com.vpnautoswitch.module

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import com.vpnautoswitch.module.ui.L
import com.vpnautoswitch.module.ui.Lf

/**
 * 桌面长按图标的动态快捷方式：立即连接 / 立即断开 / 暂停 1 小时 / 规则组。
 *
 * 用动态快捷方式而不是静态 XML：标签跟随应用内语言，规则组会随配置增减。
 * 系统对每个 Activity 的动态快捷方式数量有上限（通常 5 个），超出的组不发布。
 */
internal object ShortcutPublisher {

    private const val PREFIX = "vas_"
    const val EXTRA_SHORTCUT_ACTION = "shortcut_action"
    const val EXTRA_GROUP = "shortcut_group"
    /** 启动校验令牌：用 App 私有配置里的随机密钥，第三方应用伪造 intent 也拉不起来 */
    const val EXTRA_SHORTCUT_TOKEN = "shortcut_token"
    const val ACTION_CONNECT = "connect"
    const val ACTION_DISCONNECT = "disconnect"
    const val ACTION_PAUSE_1H = "pause_1h"
    const val ACTION_SWITCH_GROUP = "switch_group"

    fun sync(context: Context, config: Config) {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        val max = manager.maxShortcutCountPerActivity
        if (max <= 0) return
        try {
            val list = ArrayList<ShortcutInfo>(max)
            val fixed = listOf(
                Triple("connect", L("立即连接"), ACTION_CONNECT),
                Triple("disconnect", L("立即断开"), ACTION_DISCONNECT),
                Triple("pause1h", L("暂停 1 小时"), ACTION_PAUSE_1H),
            )
            fixed.take(max).forEachIndexed { index, (id, label, action) ->
                list += shortcut(context, config, id, label, action, index)
            }
            config.rules
                .filter { it.enabled && it.vpnPackage.isNotEmpty() }
                .take((max - list.size).coerceAtLeast(0))
                .forEachIndexed { index, rule ->
                    val name = rule.displayName()
                    list += shortcut(
                        context,
                        config,
                        "group_${rule.id}",
                        Lf("切到 %s", name),
                        ACTION_SWITCH_GROUP,
                        3 + index,
                        groupId = rule.id,
                    )
                }
            manager.setDynamicShortcuts(list)
        } catch (t: Throwable) {
            // 桌面不支持或系统拒绝时不影响其它功能
        }
    }

    /** 清掉所有动态快捷方式（例如用户关闭了桌面图标） */
    fun clear(context: Context) {
        try {
            context.getSystemService(ShortcutManager::class.java)?.removeAllDynamicShortcuts()
        } catch (t: Throwable) {
            // 忽略
        }
    }

    private fun shortcut(
        context: Context,
        config: Config,
        id: String,
        label: String,
        action: String,
        rank: Int,
        groupId: String? = null,
    ): ShortcutInfo {
        val intent = Intent(context, ShortcutActivity::class.java)
            .setAction(ShortcutActivity.ACTION_SHORTCUT)
            .putExtra(EXTRA_SHORTCUT_ACTION, action)
            .putExtra(EXTRA_SHORTCUT_TOKEN, config.notifyKey)
            .apply { if (groupId != null) putExtra(EXTRA_GROUP, groupId) }
        val builder = ShortcutInfo.Builder(context, PREFIX + id)
            .setShortLabel(label)
            .setLongLabel(label)
            .setIcon(Icon.createWithResource(context, R.drawable.ic_tile_vpn))
            .setIntent(intent)
            .setRank(rank)
        return builder.build()
    }
}
