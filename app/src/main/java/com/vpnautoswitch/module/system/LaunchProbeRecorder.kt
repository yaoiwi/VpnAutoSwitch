package com.vpnautoswitch.module.system

import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.vpnautoswitch.module.ModuleContract

/**
 * 客户端启动探测的记录端（system_server 侧）。
 *
 * 用户点「开始探测」后，App 把目标包名写进 [ModuleContract.PROBE_PACKAGE_KEY]，
 * 模块同时记到内存 [Engine.probePackage]。此后 hook 到这个包被启动时，把它的
 * action / component 写进 [ModuleContract.PROBE_RESULT_KEY] 供 App 读取。
 *
 * 只记一次：探测到第一条就清掉内存里的包名，避免把客户端内部一次连串启动
 * （界面 Activity + 服务）都记下来，反而不确定哪个才是连接入口。
 */
internal object LaunchProbeRecorder {

    /** hook 到一次候选启动时调用。是否记录在调用方已按包名过滤 */
    fun note(ctx: Context, intent: Intent) {
        val pkg = Engine.probePackage
        if (pkg.isEmpty()) return
        val action = intent.action ?: return
        // 只认这个包自己发出的 action：系统 action（MAIN/VIEW 等）拼不成外部控制入口
        if (!action.startsWith("$pkg.")) return

        val record = LaunchProbeRecord(
            packageName = pkg,
            action = action,
            component = intent.component?.flattenToString().orEmpty(),
            at = System.currentTimeMillis(),
        )
        try {
            Settings.Secure.putString(
                ctx.contentResolver,
                ModuleContract.PROBE_RESULT_KEY,
                record.toJson(),
            )
        } catch (t: Throwable) {
            // 写不进去不影响启动本身
        }
        // 记到一条就结束本次探测
        Engine.probePackage = ""
        Engine.log(ctx, LogCat.DIAG, "probe captured: $action")
    }
}
