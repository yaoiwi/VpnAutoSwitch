package com.vpnautoswitch.module.system

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import com.vpnautoswitch.module.BuildConfig
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.ModuleContract
import com.vpnautoswitch.module.NotifySignature
import com.vpnautoswitch.module.StatusSnapshot
import org.json.JSONObject

/**
 * 常驻状态通知的「决策层」。
 *
 * 状态机整体在 system_server 里，只有它知道「当前命中了哪条规则、VPN 是不是真的连上了」，
 * 所以由它决定什么时候该刷新；但**真正发通知的是 App**，不是这里。
 *
 * 为什么绕这一圈：从 system_server 发通知，归属包是 `android`。Android 13 起通知栏左侧
 * 显示的是「应用图标」而不是 small icon，于是那里永远是系统那个绿色小机器人——之前几版
 * 反复换 small icon 都不见效，就是卡在这儿。交给 App 发之后，归属、图标、点击全部回到
 * 本应用，small icon 也能正常生效。
 *
 * 两路投递：显式广播能把 App 进程拉起来，是主通道；同时把内容写进 Settings.Secure，
 * App 下次打开时读出来补发——广播偶尔会漏（后台受限、组件被停），兜底的这一份保证
 * 用户至少「打开一次应用就看到当前状态」。
 */
internal object StatusNotification {

    private var lastKey: String? = null
    private var cancelSent = false
    private var loggedFailure = false
    private var loggedSent = false
    private var legacyCleared = false

    /** 上一次「发不出去」的原因，用于去重，避免每次前台切换都写一行 */
    private var lastBlockReason: String? = null

    /**
     * 按当前状态刷新通知；[Config.statusNotification] 关掉或模块停用时把已有通知撤掉。
     *
     * [detail] 直接用 `currentRule` 的中文说明，不在通知层再翻译一遍，避免两处文案分叉。
     * [sinceMs] 是隧道连上的墙钟时刻，只在已连接时非 0，用于通知里的正计时。
     */
    fun sync(
        ctx: Context,
        cfg: Config,
        rule: String,
        detail: String,
        sinceMs: Long,
        on: Boolean,
        paused: Boolean = false,
    ) {
        clearLegacy(ctx)
        // 只配了规则组、没配默认组客户端也是合法配置：不能拿顶层 vpnPackage 判空，
        // 否则空闲状态通知会被误撤
        if (!cfg.statusNotification || !cfg.enabled || !cfg.hasAnyClient()) {
            cancel(ctx, cfg)
            return
        }
        // 由调用方给：接管标记或真实隧道任一成立都算连着（只读标记会把客户端
        // 自己连上的隧道显示成未连接）
        val connected = on
        // 暂停状态也要进 key：暂停/恢复时正文可能没变，按钮文案却变了。
        // 定时暂停的到期时刻也进 key，重新计时时通知要跟着更新；客户端包名也要进，
        // 切换客户端但规则文案没变时同样要刷新
        val pauseUntil = if (paused) readPausedUntil(ctx) else 0L
        val key = "$rule|$detail|$connected|$paused|$pauseUntil|${cfg.vpnPackage}"
        if (key == lastKey) return

        // 广播发出去不等于有人收：App 被强停、或者没有通知权限时，这条会石沉大海。
        // 先查一遍，把原因写进运行日志——否则用户只能看到「开关是开的、通知栏空的」。
        val blocked = blockedReason(ctx)
        if (blocked != null) {
            if (blocked != lastBlockReason) {
                lastBlockReason = blocked
                Engine.log(ctx, LogCat.DIAG, "status notification skipped: $blocked")
            }
            return
        }
        lastBlockReason = null

        val pausedText = if (paused) {
            // 定时暂停：正文带上恢复时刻，通知栏和 App 里都能看到还剩多久
            val until = readPausedUntil(ctx)
            if (until > System.currentTimeMillis()) {
                "自动联动已暂停（${clockOf(until)} 恢复）"
            } else {
                "自动联动已暂停"
            }
        } else {
            ""
        }
        val text = buildString {
            if (rule == "paused") append(pausedText.ifEmpty { "自动联动已暂停" }) else append(
                if (connected) "VPN 已连接" else "VPN 未连接"
            )
            if (detail.isNotEmpty()) append(" · ").append(detail)
        }
        val since = if (connected) sinceMs else 0L
        // 密钥还没生成（App 尚未打开过）时既不发广播也不落快照：广播在 Android 14
        // 以下会被接收方拒收，明文快照又会把状态写进全局可读的设置；等用户打开一次
        // App 生成密钥后，下一次状态变化或打开 App 的 replay 会补上
        if (cfg.notifyKey.isEmpty()) return
        // 先落盘再广播：万一广播这一下失败，App 下次启动还能从这份内容补上
        writeState(ctx, true, "VPN 自动开关", text, cfg.vpnPackage, since, paused, cfg.notifyKey)
        if (send(ctx, true, "VPN 自动开关", text, cfg.vpnPackage, since, paused, cfg.notifyKey)) {
            lastKey = key
            cancelSent = false
            if (!loggedSent) {
                loggedSent = true
                Engine.log(ctx, LogCat.DIAG, "status notification -> app")
            }
        }
    }

    fun cancel(ctx: Context, cfg: Config) {
        clearLegacy(ctx)
        // lastKey 为空只说明「本进程还没发过」，不代表上一轮进程没留下旧通知；
        // 每个进程至少主动撤一次，避免重启后旧通知一直挂着
        if (lastKey == null && cancelSent) return
        lastKey = null
        cancelSent = true
        writeState(ctx, false, "", "", "", 0L, false, cfg.notifyKey)
        if (cfg.notifyKey.isNotEmpty()) {
            send(ctx, false, "", "", "", 0L, false, cfg.notifyKey)
        }
    }

    /**
     * 撤掉 1.9.2 及以前由 system_server 直接发的那条通知。
     *
     * 那条的归属包是 `android`，App 自己 cancel 不掉；升级后如果不在这里清一次，
     * 它会一直挂在通知栏里（ongoing），跟新的那条并排显示。
     */
    private fun clearLegacy(ctx: Context) {
        if (legacyCleared) return
        legacyCleared = true
        try {
            ctx.getSystemService(NotificationManager::class.java)
                ?.cancel(NOTIFICATION_ID)
        } catch (t: Throwable) {
            // 忽略：清不掉也只是多一条旧通知，不影响功能
        }
    }

    /**
     * App 侧收不到广播的两种情况，查不到就当没问题。
     *
     * 只在状态真的变了之后才调（前面有 key 去重），不会随每次前台回调都查一遍。
     */
    private fun blockedReason(ctx: Context): String? = try {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val info = pm.getApplicationInfo(BuildConfig.APPLICATION_ID, 0)
        when {
            info.flags and ApplicationInfo.FLAG_STOPPED != 0 ->
                "App 处于强制停止状态，组件收不到广播，打开一次 App 即可恢复"
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                pm.checkPermission(
                    android.Manifest.permission.POST_NOTIFICATIONS,
                    BuildConfig.APPLICATION_ID,
                ) != PackageManager.PERMISSION_GRANTED ->
                "App 还没有通知权限，打开一次 App 授权"
            else -> null
        }
    } catch (t: Throwable) {
        "查 App 状态失败: $t"
    }

    /** 把当前内容写进 Secure 设置（用共享密钥加密），App 进程起不来时靠它补发 */
    private fun writeState(
        ctx: Context,
        on: Boolean,
        title: String,
        text: String,
        pkg: String,
        since: Long,
        paused: Boolean,
        key: String,
    ) {
        try {
            val json = JSONObject()
                .put("on", on)
                .put("title", title)
                .put("text", text)
                .put("pkg", pkg)
                .put("since", since)
                .put("paused", paused)
                .put("at", System.currentTimeMillis())
            Settings.Secure.putString(
                ctx.contentResolver,
                ModuleContract.STATUS_STATE_KEY,
                StatusSnapshot.encode(json, key),
            )
        } catch (t: Throwable) {
            // 写不进也不影响广播这条主通道
        }
    }

    /**
     * 发一条显式广播给 App 的接收器。
     *
     * 类名必须写全：应用 id 是 io.github.yaoiwi.vpnautoswitch，代码所在的包是
     * com.vpnautoswitch.module，两者不是一回事。
     */
    private fun send(
        ctx: Context,
        on: Boolean,
        title: String,
        text: String,
        pkg: String,
        since: Long,
        paused: Boolean,
        key: String,
    ): Boolean = try {
        val intent = Intent(ModuleContract.ACTION_STATUS_NOTIFY)
            .setClassName(BuildConfig.APPLICATION_ID, STATUS_RECEIVER)
            // 常驻通知要对得上当前状态，别排进后台队列里等
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra(ModuleContract.EXTRA_STATUS_ON, on)
            .putExtra(ModuleContract.EXTRA_STATUS_TITLE, title)
            .putExtra(ModuleContract.EXTRA_STATUS_TEXT, text)
            .putExtra(ModuleContract.EXTRA_STATUS_PKG, pkg)
            .putExtra(ModuleContract.EXTRA_STATUS_SINCE, since)
            .putExtra(ModuleContract.EXTRA_STATUS_PAUSED, paused)
            .putExtra(
                ModuleContract.EXTRA_NOTIFY_SIG,
                NotifySignature.sign(key, on, title, text, pkg, since, paused),
            )
        ctx.sendBroadcast(intent)
        true
    } catch (t: Throwable) {
        // 通知失败绝不能影响 VPN 控制；只在第一次记一行，避免刷屏
        if (!loggedFailure) {
            loggedFailure = true
            Engine.log(ctx, LogCat.DIAG, "status notification failed: $t")
        }
        false
    }

    // ---- 对外的状态广播，供 Tasker / MacroDroid 监听 ----
    private var lastStateKey: String? = null

    /**
     * 状态变化时发一条公开广播。和常驻通知相互独立：用户关掉通知后，
     * 仍可以让自动化 App 收到 VPN 连上/断开事件。
     *
     * 基础字段（on / rule / paused / since）总是附带；[extended] 为 true
     * （已设置外部控制口令）时再附带客户端包名 [pkg] 与规则说明 [reason]，
     * 避免默认状态下把应用使用信息广播给本机任意监听者。
     */
    fun broadcastState(
        ctx: Context,
        on: Boolean,
        rule: String,
        sinceMs: Long,
        paused: Boolean,
        extended: Boolean,
        pkg: String = "",
        reason: String = "",
        groupId: String = "",
        groupName: String = "",
        forcedGroup: String = "auto",
        charging: Boolean = false,
        battery: Int = -1,
        signKey: String = "",
    ) {
        // 去重键只包含实际会发出去的字段：没开扩展时客户端/原因怎么变都不该重发
        val baseKey = "$on|$rule|$sinceMs|$paused"
        val key = if (extended) {
            "$baseKey|1|$pkg|$reason|$groupId|$groupName|$forcedGroup|$charging|$battery"
        } else {
            "$baseKey|0"
        }
        if (key == lastStateKey) return
        lastStateKey = key
        try {
            val intent = Intent(ModuleContract.ACTION_STATE_CHANGED)
                .putExtra(ModuleContract.EXTRA_STATE_ON, on)
                .putExtra(ModuleContract.EXTRA_STATE_RULE, rule)
                .putExtra(ModuleContract.EXTRA_STATE_SINCE, sinceMs)
                .putExtra(ModuleContract.EXTRA_STATE_PAUSED, paused)
            if (extended) {
                intent.putExtra(ModuleContract.EXTRA_STATE_PKG, pkg)
                intent.putExtra(ModuleContract.EXTRA_STATE_REASON, reason)
                intent.putExtra(ModuleContract.EXTRA_STATE_GROUP, groupId)
                intent.putExtra(ModuleContract.EXTRA_STATE_GROUP_NAME, groupName)
                intent.putExtra(ModuleContract.EXTRA_STATE_FORCED_GROUP, forcedGroup)
                intent.putExtra(ModuleContract.EXTRA_STATE_CHARGING, charging)
                intent.putExtra(ModuleContract.EXTRA_STATE_BATTERY, battery)
                intent.putExtra(
                    ModuleContract.EXTRA_STATE_SIG,
                    NotifySignature.signFields(
                        signKey,
                        listOf(
                            on.toString(), rule, sinceMs.toString(), paused.toString(),
                            pkg, reason, groupId, groupName, forcedGroup,
                            charging.toString(), battery.toString(),
                        ),
                    ),
                )
            }
            ctx.sendBroadcast(intent)
        } catch (t: Throwable) {
            // 状态广播失败绝不影响控制逻辑
        }
    }

    /** 外部主动查询状态时清掉去重键：即使状态没变也重发一条 */
    fun resetStateKey() {
        lastStateKey = null
    }

    /** 接收器类名（namespace 下的全限定名，见上） */
    private const val STATUS_RECEIVER = "com.vpnautoswitch.module.StatusNotifyReceiver"

    /** 与 App 侧一致；只用来清理旧版本那条归属 `android` 的通知 */
    /** 把墙钟毫秒格式化成 HH:mm；时区取系统默认 */
    private fun clockOf(millis: Long): String {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = millis }
        return "%02d:%02d".format(cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE))
    }

    private const val NOTIFICATION_ID = 0x5650
}
