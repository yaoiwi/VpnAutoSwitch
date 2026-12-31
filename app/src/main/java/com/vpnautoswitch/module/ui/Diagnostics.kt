package com.vpnautoswitch.module.ui

import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.vpnautoswitch.module.BuildConfig
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.ModuleContract
import com.vpnautoswitch.module.StatusSnapshot
import com.vpnautoswitch.module.apps.AppsRepository
import com.vpnautoswitch.module.system.ExternalControl
import com.vpnautoswitch.module.system.HEARTBEAT_KEY
import com.vpnautoswitch.module.system.HookCounts
import com.vpnautoswitch.module.system.MODULE_VERSION_KEY
import com.vpnautoswitch.module.system.ModuleLog
import com.vpnautoswitch.module.system.PauseStore
import com.vpnautoswitch.module.system.RuntimeDiagnostics
import com.vpnautoswitch.module.system.SSID_KEY
import com.vpnautoswitch.module.system.SSID_STATE_KEY
import com.vpnautoswitch.module.system.hookCountsFromMap
import org.json.JSONObject

/**
 * 系统侧当前状态。全部通过读取 Settings.Secure 获得（读操作不需要任何权限）。
 *
 * - heartbeat：system_server 里的 hook 写入的心跳时间戳，能读到就说明模块真的注入成功了
 * - alwaysOnApp：系统当前的「始终开启的 VPN」应用，等于我们配置的 VPN 就说明模块动作生效了
 * - takenByModule：本模块是否正处于「接管中」状态
 */
data class Diagnostics(
    val heartbeat: Long = 0L,
    val alwaysOnApp: String? = null,
    val takenByModule: Boolean = false,
    val network: String = L("未知"),
    val log: String = "",
    /** system_server 里实际加载的模块版本号；0 表示没读到（旧代码或未注入） */
    val moduleVersion: Int = 0,
    /** 当前 Wi-Fi 名称（模块写在 Settings 里，App 自己读不到 SSID） */
    val currentSsid: String = "",
    /** SSID 读取结果：ok / off / masked，用来区分「没连 Wi-Fi」和「被系统脱敏」 */
    val ssidState: String = "",
    /** 配置的 VPN 客户端 */
    val vpnPackage: String = "",
    /** null 表示未配置或无法查询 */
    val vpnInstalled: Boolean? = null,
    val vpnEnabled: Boolean? = null,
    val vpnHasService: Boolean? = null,
    val vpnConnected: Boolean = false,
    /** 模块上报的当前命中规则与说明 */
    val activeRule: String = "",
    val ruleDetail: String = "",
    /**
     * 判定链：命中之前已经排除掉的条件，形如「已排除：暂停 · Wi-Fi关」。
     *
     * 「该开却没开」时，用户第一个问题是「是不是被别的规则挡住了」。只给命中项
     * 回答不了这个问题，只能靠这一行。
     */
    val ruleTrace: String = "",
    /** 这个客户端是否成功连上过（模块只在真看到隧道后记一笔） */
    val everConnected: Boolean = false,
    /**
     * 规则要求连上、但隧道还没起来的这一刻，卡在哪一步。
     *
     * 「命中规则」和「实际状态」都是「未连接」时，光看这两行分不出是模块在动手、
     * 在等客户端、还是在冷却，用户只能反复刷新碰运气。
     */
    val blocked: String = "",
    /** [blocked] 那句话是不是必须用户动手才能过；只有这类在界面标黄 */
    val blockNeedsUser: Boolean = false,
    /** 客户端就绪状态名：READY / STOPPED / DISABLED / NO_VPN_SERVICE / SUSPENDED … */
    val readiness: String = "",
    /** 本轮已经发出的启动请求次数 */
    val attempt: Int = 0,
    /** 最近一次进入前台的目标应用（模块上报，可能为空） */
    val foreground: String = "",
    val ruleUpdatedAt: Long = 0L,
    val lastFailureAt: Long = 0L,
    val lastFailureStage: String = "",
    val lastFailurePackage: String = "",
    val lastFailureStreak: Int = 0,
    /** 最近一次失败的归因枚举名，见 system.FailureCause */
    val lastFailureCause: String = "",
    /** 模块给出的那句归因与下一步；比 App 自己按阶段拼的话准得多 */
    val lastFailureHint: String = "",
    /** 最近一次成功开启 / 关闭花了多久（毫秒），0 表示还没记录到 */
    val lastOnMs: Long = 0L,
    val lastOnAt: Long = 0L,
    val lastOffMs: Long = 0L,
    val lastOffAt: Long = 0L,
    /** 上次关闭的原因原文（`com.chrome.canary task removed` 之类），空表示没记录 */
    val lastOffReason: String = "",
    val heartbeatFresh: Boolean = false,
    val moduleState: DiagnosticsPolicy.ModuleState = DiagnosticsPolicy.ModuleState.NEVER,
    /** 快捷磁贴暂停了自动联动 */
    val paused: Boolean = false,
    /** 定时暂停的到期时刻（墙钟毫秒）；0 表示手动暂停、不会自动恢复 */
    val pausedUntil: Long = 0L,
    /** 状态通知：模块最后一次写下的是「要显示」还是「已撤掉」 */
    val notifyOn: Boolean = false,
    /** 模块最后一次更新通知内容的时刻，0 表示从没写过 */
    val notifyAt: Long = 0L,
    val notifyText: String = "",
    /** 本应用有没有通知权限（低于 Android 13 恒为 true） */
    val notifyPermission: Boolean = false,
    /** system_server 加载时各类 hook 挂上的方法数；null 表示没读到快照 */
    val hooks: HookCounts? = null,
    /** 快照写入时刻与当时的模块版本，用来判断是不是重启前的旧数据 */
    val hookSnapshotAt: Long = 0L,
    val hookSnapshotVersion: Int = 0,
    /** 模块当前配置来源：provider / mirror / none；空表示没上报 */
    val configSource: String = "",
    /** 镜像原文的写入时刻（source 为 mirror 时有效） */
    val configMirrorAt: Long = 0L,
    val configSourceAt: Long = 0L,
    /**
     * 这个客户端被记住的启动方式：service / activity / ui，空表示还没记过。
     *
     * 固定成 service 时模块不会走外部控制兜底，失败信息里要据此给出不同的建议。
     */
    val clientMode: String = "",
    /** 本应用是否已加入电池优化白名单（忽略电池优化） */
    val ignoringBatteryOptimizations: Boolean = false,
    /** 系统是否限制了本应用的后台活动（API 28+） */
    val backgroundRestricted: Boolean = false,
    /**
     * 本应用上一次进程结束的原因：user_stopped / low_memory / crash / anr / killed，空表示未知。
     *
     * 只有 system_server 侧的心跳不受本应用进程影响；配置镜像、状态通知和自检都靠本应用，
     * 被强停或后台杀掉之后这些会停摆，所以单拎出来给用户看。
     */
    val lastExitReason: String = "",
    val lastExitAt: Long = 0L,
) {
    companion object {

        /**
         * 主页关心的设置键。
         *
         * 这些键被模块写入时系统会回调 ContentObserver，界面可以立刻刷新；
         * 有了它就不必再每 5 秒主动轮询一遍（心跳、规则、失败、耗时、SSID、暂停）。
         */
        val WATCHED_KEYS = listOf(
            HEARTBEAT_KEY,
            MODULE_VERSION_KEY,
            SSID_KEY,
            SSID_STATE_KEY,
            RuntimeDiagnostics.RUNTIME_KEY,
            RuntimeDiagnostics.FAILURE_KEY,
            RuntimeDiagnostics.TIMING_KEY,
            RuntimeDiagnostics.HOOKS_KEY,
            RuntimeDiagnostics.CONFIG_SOURCE_KEY,
            ModuleContract.PAUSED_STATE_KEY,
            ModuleContract.PAUSED_KEY,
            ModuleContract.PAUSED_UNTIL_KEY,
            ModuleContract.STATUS_STATE_KEY,
            "always_on_vpn_app",
            "vpn_autoswitch_active",
        )

        fun load(context: Context, config: Config, heavy: Boolean = true): Diagnostics {
            val cr = context.contentResolver
            val now = System.currentTimeMillis()
            val pauseState = PauseStore.read(context)
            val heartbeat = try {
                Settings.Secure.getLong(cr, "vpn_autoswitch_heartbeat", 0L)
            } catch (t: Throwable) {
                0L
            }
            val moduleVersion = try {
                Settings.Secure.getInt(cr, "vpn_autoswitch_module_version", 0)
            } catch (t: Throwable) {
                0
            }
            val runtime = readJson(cr, RuntimeDiagnostics.RUNTIME_KEY)
            val failure = readJson(cr, RuntimeDiagnostics.FAILURE_KEY)
            val timing = readJson(cr, RuntimeDiagnostics.TIMING_KEY)
            val notify = readStatusSnapshot(cr, config.notifyKey)
            val hooks = readJson(cr, RuntimeDiagnostics.HOOKS_KEY)
            val configSrc = readJson(cr, RuntimeDiagnostics.CONFIG_SOURCE_KEY)
            val inspection = if (heavy) AppsRepository.inspectVpn(context, config.vpnPackage) else null
            return Diagnostics(
                heartbeat = heartbeat,
                alwaysOnApp = try {
                    Settings.Secure.getString(cr, "always_on_vpn_app")
                } catch (t: Throwable) {
                    null
                },
                takenByModule = try {
                    Settings.Secure.getInt(cr, "vpn_autoswitch_active", 0) == 1
                } catch (t: Throwable) {
                    false
                },
                network = networkLabel(context),
                log = if (heavy) ModuleLog.read(context) else "",
                moduleVersion = moduleVersion,
                currentSsid = try {
                    Settings.Secure.getString(cr, "vpn_autoswitch_ssid").orEmpty()
                } catch (t: Throwable) {
                    ""
                },
                ssidState = try {
                    Settings.Secure.getString(cr, SSID_STATE_KEY).orEmpty()
                } catch (t: Throwable) {
                    ""
                },
                vpnPackage = config.vpnPackage,
                vpnInstalled = inspection?.installed,
                vpnEnabled = inspection?.enabled,
                vpnHasService = inspection?.hasVpnService,
                vpnConnected = hasVpnTransport(context),
                activeRule = runtime?.optString("activeRule").orEmpty(),
                ruleDetail = runtime?.optString("detail").orEmpty(),
                ruleTrace = runtime?.optString("trace").orEmpty(),
                everConnected = runtime?.optBoolean("everConnected", false) ?: false,
                blocked = runtime?.optString("blocked").orEmpty(),
                blockNeedsUser = runtime?.optBoolean("blockNeedsUser", false) ?: false,
                readiness = runtime?.optString("readiness").orEmpty(),
                attempt = runtime?.optInt("attempt", 0) ?: 0,
                foreground = runtime?.optString("foreground").orEmpty(),
                ruleUpdatedAt = runtime?.optLong("updatedAt", 0L) ?: 0L,
                lastFailureAt = failure?.optLong("at", 0L) ?: 0L,
                lastFailureStage = failure?.optString("stage").orEmpty(),
                lastFailurePackage = failure?.optString("vpnPackage").orEmpty(),
                lastFailureStreak = failure?.optInt("failureStreak", 0) ?: 0,
                lastFailureCause = failure?.optString("cause").orEmpty(),
                lastFailureHint = failure?.optString("hint").orEmpty(),
                lastOnMs = timing?.optLong("onMs", 0L) ?: 0L,
                lastOnAt = timing?.optLong("onAt", 0L) ?: 0L,
                lastOffMs = timing?.optLong("offMs", 0L) ?: 0L,
                lastOffAt = timing?.optLong("offAt", 0L) ?: 0L,
                lastOffReason = timing?.optString("offReason").orEmpty(),
                heartbeatFresh = DiagnosticsPolicy.isHeartbeatFresh(heartbeat, now),
                moduleState = DiagnosticsPolicy.moduleState(
                    heartbeat,
                    moduleVersion,
                    BuildConfig.VERSION_CODE,
                    now,
                ),
                paused = pauseState.paused,
                pausedUntil = pauseState.until,
                notifyOn = notify?.optBoolean("on", false) ?: false,
                notifyAt = notify?.optLong("at", 0L) ?: 0L,
                notifyText = notify?.optString("text").orEmpty(),
                notifyPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED,
                hooks = hooks?.let { json ->
                    hookCountsFromMap(
                        HookCounts().asMap().keys.associateWith { key -> json.optInt(key, 0) }
                    )
                },
                hookSnapshotAt = hooks?.optLong("at", 0L) ?: 0L,
                hookSnapshotVersion = hooks?.optInt("version", 0) ?: 0,
                configSource = configSrc?.optString("source").orEmpty(),
                configMirrorAt = configSrc?.optLong("mirrorAt", 0L) ?: 0L,
                configSourceAt = configSrc?.optLong("at", 0L) ?: 0L,
                clientMode = try {
                    // 用 Fresh 版本：刚在「客户端适配」里测完并固定，缓存里可能还是旧方式
                    ExternalControl.modeOfFresh(context, config.vpnPackage).orEmpty()
                } catch (t: Throwable) {
                    ""
                },
                ignoringBatteryOptimizations = try {
                    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                    pm.isIgnoringBatteryOptimizations(context.packageName)
                } catch (t: Throwable) {
                    false
                },
                backgroundRestricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    try {
                        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                        am.isBackgroundRestricted
                    } catch (t: Throwable) {
                        false
                    }
                } else {
                    false
                },
                lastExitReason = lastExit(context)?.first.orEmpty(),
                lastExitAt = lastExit(context)?.second ?: 0L,
            )
        }

        /**
         * 本应用上一次进程退出的原因与时间（API 30+）。
         *
         * 读自己的退出历史不需要权限；低版本没有这个接口，返回 null，界面当作未知处理。
         */
        private fun lastExit(context: Context): Pair<String, Long>? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
            return try {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val info = am.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull()
                    ?: return null
                val reason = when (info.reason) {
                    ApplicationExitInfo.REASON_USER_REQUESTED -> "user_stopped"
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
                    ApplicationExitInfo.REASON_CRASH,
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash"
                    ApplicationExitInfo.REASON_ANR -> "anr"
                    ApplicationExitInfo.REASON_SIGNALED -> "killed"
                    else -> ""
                }
                if (reason.isEmpty()) null else reason to info.timestamp
            } catch (t: Throwable) {
                null
            }
        }

        private fun readJson(
            cr: android.content.ContentResolver,
            key: String,
        ): JSONObject? = try {
            Settings.Secure.getString(cr, key)?.let { JSONObject(it) }
        } catch (t: Throwable) {
            null
        }

        /** 状态快照可能用共享密钥加密过，旧版本明文也兼容 */
        private fun readStatusSnapshot(
            cr: android.content.ContentResolver,
            key: String,
        ): JSONObject? = try {
            StatusSnapshot.decode(
                Settings.Secure.getString(cr, ModuleContract.STATUS_STATE_KEY),
                key,
            )
        } catch (t: Throwable) {
            null
        }

        private fun hasVpnTransport(context: Context): Boolean = try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.allNetworks.any { network ->
                cm.getNetworkCapabilities(network)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        } catch (t: Throwable) {
            false
        }

        private fun networkLabel(context: Context): String = try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            when {
                caps == null -> L("无网络")
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> {
                    // VPN 已连上时，看底层网络
                    val underlying = cm.allNetworks
                        .mapNotNull { cm.getNetworkCapabilities(it) }
                        .firstOrNull {
                            !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                                (it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                                    it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
                        }
                    transportLabel(underlying)
                }
                else -> transportLabel(caps)
            }
        } catch (t: Throwable) {
            L("未知")
        }

        private fun transportLabel(caps: NetworkCapabilities?): String = when {
            caps == null -> L("未知")
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> L("移动数据")
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> L("以太网")
            else -> L("其他")
        }
    }
}

