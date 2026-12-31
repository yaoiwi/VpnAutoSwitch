package com.vpnautoswitch.module

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.vpnautoswitch.module.ui.L
import com.vpnautoswitch.module.ui.L10n
import com.vpnautoswitch.module.ui.Lf

/**
 * 桌面快捷方式的执行入口。
 *
 * 桌面快捷方式只能拉起 Activity，所以借这个透明 Activity 发广播给 system_server。
 * 每次都会弹一次确认：ShortcutActivity 必须导出，桌面才能启动；不确认的话
 * 任何第三方应用都能悄悄替用户点「立即断开」。
 */
class ShortcutActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        L10n.init(this)
        val action = intent.getStringExtra(ShortcutPublisher.EXTRA_SHORTCUT_ACTION).orEmpty()
        val groupId = intent.getStringExtra(ShortcutPublisher.EXTRA_GROUP)
        val cfg = Config.load(this)

        val message: String
        val run: () -> Unit
        when (action) {
            ShortcutPublisher.ACTION_CONNECT -> {
                message = L("立即连接 VPN？")
                run = { send(ModuleContract.ACTION_MANUAL_ON) }
            }
            ShortcutPublisher.ACTION_DISCONNECT -> {
                message = L("立即断开 VPN？")
                run = { send(ModuleContract.ACTION_MANUAL_OFF) }
            }
            ShortcutPublisher.ACTION_PAUSE_1H -> {
                message = L("暂停自动联动 1 小时？")
                run = {
                    sendBroadcast(
                        Intent(ModuleContract.ACTION_PAUSE_FOR)
                            .setPackage("android")
                            .putExtra(ModuleContract.EXTRA_PAUSE_MINUTES, 60)
                    )
                }
            }
            ShortcutPublisher.ACTION_SWITCH_GROUP -> {
                val rule = cfg.rules.firstOrNull { it.id == groupId && it.enabled }
                if (rule == null) {
                    finish()
                    return
                }
                message = Lf("切换到规则组「%s」？", rule.displayName())
                run = {
                    sendBroadcast(
                        Intent(ModuleContract.ACTION_SWITCH_GROUP)
                            .setPackage("android")
                            .putExtra(ModuleContract.EXTRA_GROUP, groupId)
                    )
                }
            }
            else -> {
                finish()
                return
            }
        }

        AlertDialog.Builder(this)
            .setTitle(L("VPN 自动开关"))
            .setMessage(message)
            .setPositiveButton(L("确定")) { _, _ ->
                run.invoke()
                finish()
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun send(action: String) {
        sendBroadcast(Intent(action).setPackage("android"))
    }

    companion object {
        /** 桌面快捷方式启动本 Activity 时带的 action */
        const val ACTION_SHORTCUT = "com.vpnautoswitch.module.action.SHORTCUT"
    }
}
