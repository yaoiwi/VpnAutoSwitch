package com.vpnautoswitch.module

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import com.vpnautoswitch.module.system.PausePolicy
import com.vpnautoswitch.module.system.PauseStore
import com.vpnautoswitch.module.ui.L
import com.vpnautoswitch.module.ui.L10n
import com.vpnautoswitch.module.ui.Lf

/**
 * 快捷磁贴长按弹出的菜单：立即开关 VPN、切换规则组。
 *
 * 长按磁贴由系统按 `android.service.quicksettings.action.QS_TILE_PREFERENCES`
 * 拉起本 Activity（任何 Android 版本都可用），点击磁贴仍是暂停 / 恢复联动。
 */
class TileMenuActivity : ComponentActivity() {

    private var shown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L10n.init(this)
        showMenu()
    }

    private fun showMenu() {
        if (shown) return
        shown = true
        val connected = vpnConnected()
        val cfg = Config.load(this)
        val current = forcedGroup()
        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        labels += if (connected) L("立即断开") else L("立即连接")
        actions += {
            send(if (connected) ModuleContract.ACTION_MANUAL_OFF else ModuleContract.ACTION_MANUAL_ON)
        }
        val paused = isPaused()
        if (paused) {
            labels += L("恢复联动")
            actions += { send(ModuleContract.ACTION_TOGGLE_PAUSE) }
        } else {
            val now = System.currentTimeMillis()
            // 7 点前说「明早」会让人以为是第二天，实际只到当天 7 点；按当前时刻换说法
            val morningLabel =
                if (PausePolicy.beforeHour(now, 7)) L("暂停到 7 点") else L("暂停到明早 7 点")
            val morningMinutes = PausePolicy.minutesUntilHour(now, 7)
            labels += L("暂停 15 分钟")
            actions += { sendPause(15) }
            labels += L("暂停 1 小时")
            actions += { sendPause(60) }
            labels += morningLabel
            actions += { sendPause(morningMinutes) }
        }
        labels += if (current == "auto") {
            Lf("%s（当前）", L("自动选择规则组"))
        } else {
            L("自动选择规则组")
        }
        actions += { sendGroup("") }
        labels += if (current == "") Lf("%s（当前）", L("默认组")) else L("默认组")
        actions += { sendGroup("default") }
        cfg.rules.filter { it.enabled && it.vpnPackage.isNotEmpty() }.forEach { rule ->
            val name = rule.displayName()
            labels += if (current == rule.id) Lf("%s（当前）", name) else name
            val id = rule.id
            actions += { sendGroup(id) }
        }

        AlertDialog.Builder(this)
            .setTitle(L("VPN 自动开关"))
            .setItems(labels.toTypedArray()) { _, which ->
                actions.getOrNull(which)?.invoke()
                finish()
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun send(action: String) {
        sendBroadcast(Intent(action).setPackage("android"))
    }

    private fun sendPause(minutes: Int) {
        sendBroadcast(
            Intent(ModuleContract.ACTION_PAUSE_FOR)
                .setPackage("android")
                .putExtra(ModuleContract.EXTRA_PAUSE_MINUTES, minutes)
        )
    }

    private fun isPaused(): Boolean = PauseStore.read(this).paused

    private fun sendGroup(group: String) {
        sendBroadcast(
            Intent(ModuleContract.ACTION_SWITCH_GROUP)
                .setPackage("android")
                .putExtra(ModuleContract.EXTRA_GROUP, group)
        )
    }

    private fun forcedGroup(): String = try {
        Settings.Secure.getString(contentResolver, ModuleContract.FORCED_GROUP_KEY) ?: "auto"
    } catch (t: Throwable) {
        "auto"
    }

    private fun vpnConnected(): Boolean = try {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.allNetworks.any { network ->
            cm.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    } catch (t: Throwable) {
        false
    }
}
