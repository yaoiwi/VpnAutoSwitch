package com.vpnautoswitch.module

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Process
import android.provider.Settings
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.NotifySignature
import com.vpnautoswitch.module.ui.L
import com.vpnautoswitch.module.ui.L10n
import com.vpnautoswitch.module.ui.diagText
import org.json.JSONObject

/**
 * 常驻状态通知的渲染方。
 *
 * system_server 只算出「现在是什么状态」，然后把内容发一条显式广播过来，由 App 自己发通知。
 * 这样通知的归属包是本应用，Android 13 起通知栏左侧显示的才是应用图标（蓝底钥匙），
 * 而不是系统那个绿色小机器人。
 *
 * 广播这条通道会漏（后台受限、组件被停、开机未解锁），所以模块把内容同时写进
 * [ModuleContract.STATUS_STATE_KEY]。App 每次启动时调 [replay] 读一遍，缺什么补什么。
 */
class StatusNotifyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ModuleContract.ACTION_STATUS_NOTIFY) return
        val on = intent.getBooleanExtra(ModuleContract.EXTRA_STATUS_ON, false)
        val title = intent.getStringExtra(ModuleContract.EXTRA_STATUS_TITLE).orEmpty()
        val text = intent.getStringExtra(ModuleContract.EXTRA_STATUS_TEXT).orEmpty()
        val pkg = intent.getStringExtra(ModuleContract.EXTRA_STATUS_PKG).orEmpty()
        val since = intent.getLongExtra(ModuleContract.EXTRA_STATUS_SINCE, 0L)
        val paused = intent.getBooleanExtra(ModuleContract.EXTRA_STATUS_PAUSED, false)
        // Android 14+ 直接认 system_server 的 uid；低版本用共享密钥签名验明正身，
        // 否则本机任意应用都能发这条 exported 广播伪造或撤掉状态通知
        val fromSystem = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            sentFromUid == Process.SYSTEM_UID
        if (!fromSystem && !NotifySignature.verify(
                Config.load(context).notifyKey,
                intent.getStringExtra(ModuleContract.EXTRA_NOTIFY_SIG),
                on, title, text, pkg, since, paused,
            )
        ) {
            return
        }
        if (!on) {
            cancel(context)
            return
        }
        render(context, title, text, pkg, since, paused)
    }

    companion object {

        /** 补发时的保鲜期：模块十分钟没更新过，说明状态早就变了，不如不发 */
        private const val REPLAY_MAX_AGE_MS = 10 * 60_000L

        private const val CHANNEL_ID = "vpn_autoswitch_status"

        /** 固定 id：状态变了就覆盖同一条，不会堆成一列 */
        private const val NOTIFICATION_ID = 0x5650

        /**
         * 读模块留下的那份内容，补一次通知。
         *
         * 只在 App 真正启动时调：用户打开应用，看到的第一眼就该是当前状态。
         * [force] 用于切换语言后按新语言重绘已在通知栏里的那条：跳过「十分钟保鲜」
         * 判断，否则状态长期不变时不会重画、语言一直停在旧的。
         */
        fun replay(context: Context, force: Boolean = false) {
            val raw = try {
                Settings.Secure.getString(
                    context.contentResolver,
                    ModuleContract.STATUS_STATE_KEY,
                )
            } catch (t: Throwable) {
                null
            }
            if (raw.isNullOrEmpty()) return

            val json = try {
                JSONObject(raw)
            } catch (t: Throwable) {
                return
            }
            if (!json.optBoolean("on", false)) {
                cancel(context)
                return
            }
            val at = json.optLong("at", 0L)
            if (at <= 0L || (!force && System.currentTimeMillis() - at > REPLAY_MAX_AGE_MS)) return

            render(
                context,
                json.optString("title"),
                json.optString("text"),
                json.optString("pkg"),
                json.optLong("since", 0L),
                json.optBoolean("paused", false),
            )
        }

        fun cancel(context: Context) {
            try {
                context.getSystemService(NotificationManager::class.java)
                    ?.cancel(NOTIFICATION_ID)
            } catch (t: Throwable) {
                // 忽略
            }
        }

        private fun render(
            context: Context,
            title: String,
            text: String,
            pkg: String,
            since: Long,
            paused: Boolean,
        ) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            // 通知内容由 App 进程渲染，语言偏好以 ui_prefs 为准；Receiver 起来时可能
            // 还没经过 MainActivity，先初始化一次，避免手动语言被当成「跟随系统」
            L10n.init(context)
            // 模块写入的标题/正文是中文原文：标题查固定表，正文按句式翻（含规则说明等动态部分）
            val shownTitle = L(title)
            val shownText = diagText(text)

            // Android 13 起没有运行时授权时 notify 会被静默丢弃，提前返回省得白跑
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return
            }

            try {
                ensureChannel(manager)
                val builder = Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_vpn_key)
                    .setContentTitle(shownTitle)
                    .setContentText(shownText)
                    // 内容可能在锁屏上被看到，别把 Wi-Fi 名称之类的东西挂上去
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(openTarget(context, pkg))
                    // 立即开关：当前连着就给「立即断开」，没连就给「立即连接」。
                    // 广播发给 android（模块在 system_server 里注册了接收器）
                    .addAction(quickToggleAction(context, vpnConnected(context)))
                    // 暂停联动的快捷入口：通知栏直接切，不用打开应用或找磁贴。
                    // 广播发给 android（模块在 system_server 里注册了接收器）
                    .addAction(togglePauseAction(context, paused))
                if (since > 0L) {
                    // 交给系统自己走秒：模块不会为了「已连接 3 分钟」再发一次通知
                    builder.setWhen(since).setUsesChronometer(true)
                } else {
                    builder.setShowWhen(false)
                }
                manager.notify(NOTIFICATION_ID, builder.build())
            } catch (t: Throwable) {
                // 通知失败不能影响任何控制逻辑
            }
        }

        /**
         * 通知上的「立即连接 / 立即断开」按钮。
         *
         * 系统里当前有没有 VPN transport 决定按钮方向和文案；点击后由模块立刻执行，
         * 不依赖规则命中。连接后规则仍会接管后续联动。
         */
        private fun quickToggleAction(context: Context, connected: Boolean): Notification.Action {
            val action = if (connected) {
                ModuleContract.ACTION_MANUAL_OFF
            } else {
                ModuleContract.ACTION_MANUAL_ON
            }
            val intent = Intent(action).setPackage("android")
            val pi = PendingIntent.getBroadcast(
                context,
                if (connected) 3 else 2,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return Notification.Action.Builder(
                null,
                if (connected) L("立即断开") else L("立即连接"),
                pi,
            ).build()
        }

        /** 系统当前有没有 VPN 隧道（有 VPN transport 的网络即视为已连接） */
        private fun vpnConnected(context: Context): Boolean = try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.allNetworks.any { network ->
                cm.getNetworkCapabilities(network)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        } catch (t: Throwable) {
            false
        }

        /**
         * 通知上的「暂停 / 恢复联动」按钮。
         *
         * 和快捷磁贴走同一个广播，行为完全一致。pending intent 用不可变标志，
         * 每次都发新广播，不复用旧的 requestCode，避免系统把上一次的意图缓存下来。
         */
        private fun togglePauseAction(context: Context, paused: Boolean): Notification.Action {
            val intent = Intent(ModuleContract.ACTION_TOGGLE_PAUSE).setPackage("android")
            val pi = PendingIntent.getBroadcast(
                context,
                if (paused) 1 else 0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val label = if (paused) L("恢复联动") else L("暂停联动")
            return Notification.Action.Builder(null, label, pi).build()
        }

        private fun ensureChannel(manager: NotificationManager) {
            // 只建一次；已存在时系统会忽略重复创建
            val channel = NotificationChannel(
                CHANNEL_ID,
                L("运行状态"),
                // LOW：不响、不弹横幅，只在通知栏里挂着
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = L("显示 VPN 当前是否连接，以及命中的规则")
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        /**
         * 点通知直接进 VPN 客户端——连不上时第一反应是去客户端里看，而不是翻设置。
         *
         * 客户端没装、或拿不到启动入口时，退回本应用：桌面图标被隐藏时
         * activity-alias 是 disabled，`getLaunchIntentForPackage` 会返回 null，
         * 但 MainActivity 本身一直 exported，直接指过去就行。
         */
        private fun openTarget(context: Context, pkg: String): PendingIntent? = try {
            val client = pkg.takeIf { it.isNotEmpty() }
                ?.let { context.packageManager.getLaunchIntentForPackage(it) }
            val intent = client
                ?: context.packageManager.getLaunchIntentForPackage(BuildConfig.APPLICATION_ID)
                ?: Intent(context, MainActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            PendingIntent.getActivity(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } catch (t: Throwable) {
            null
        }
    }
}
