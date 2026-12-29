package com.vpnautoswitch.module.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vpnautoswitch.module.BuildConfig
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.ConfigCleaner
import com.vpnautoswitch.module.ModuleContract
import com.vpnautoswitch.module.RuleConflicts
import com.vpnautoswitch.module.VpnRule
import com.vpnautoswitch.module.apps.AppInfo
import com.vpnautoswitch.module.apps.AppsRepository
import com.vpnautoswitch.module.system.Engine
import com.vpnautoswitch.module.system.ExternalControl
import com.vpnautoswitch.module.system.HookCounts
import com.vpnautoswitch.module.system.LaunchProbeRecord
import com.vpnautoswitch.module.system.ModuleLog
import com.vpnautoswitch.module.system.RuntimeDiagnostics
import com.vpnautoswitch.module.system.hookCountsFromMap
import com.vpnautoswitch.module.withoutPackages
import org.json.JSONObject
import java.util.concurrent.Executors

sealed class Screen {
    data object Main : Screen()
    data object Picker : Screen()

    /** 规则组列表：一个组对应一个客户端 */
    data object RuleGroups : Screen()
}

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
) {
    companion object {

        /**
         * 主页关心的设置键。
         *
         * 这些键被模块写入时系统会回调 ContentObserver，界面可以立刻刷新；
         * 有了它就不必再每 5 秒主动轮询一遍（心跳、规则、失败、耗时、SSID、暂停）。
         */
        val WATCHED_KEYS = listOf(
            Engine.HEARTBEAT_KEY,
            Engine.MODULE_VERSION_KEY,
            Engine.SSID_KEY,
            Engine.SSID_STATE_KEY,
            RuntimeDiagnostics.RUNTIME_KEY,
            RuntimeDiagnostics.FAILURE_KEY,
            RuntimeDiagnostics.TIMING_KEY,
            RuntimeDiagnostics.HOOKS_KEY,
            RuntimeDiagnostics.CONFIG_SOURCE_KEY,
            ModuleContract.PAUSED_KEY,
            ModuleContract.STATUS_STATE_KEY,
            "always_on_vpn_app",
            "vpn_autoswitch_active",
        )

        fun load(context: Context, config: Config): Diagnostics {
            val cr = context.contentResolver
            val now = System.currentTimeMillis()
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
            val notify = readJson(cr, ModuleContract.STATUS_STATE_KEY)
            val hooks = readJson(cr, RuntimeDiagnostics.HOOKS_KEY)
            val configSrc = readJson(cr, RuntimeDiagnostics.CONFIG_SOURCE_KEY)
            val inspection = AppsRepository.inspectVpn(context, config.vpnPackage)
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
                log = ModuleLog.read(context),
                moduleVersion = moduleVersion,
                currentSsid = try {
                    Settings.Secure.getString(cr, "vpn_autoswitch_ssid").orEmpty()
                } catch (t: Throwable) {
                    ""
                },
                ssidState = try {
                    Settings.Secure.getString(cr, Engine.SSID_STATE_KEY).orEmpty()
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
                paused = try {
                    Settings.Secure.getInt(cr, ModuleContract.PAUSED_KEY, 0) == 1
                } catch (t: Throwable) {
                    false
                },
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
            )
        }

        private fun readJson(
            cr: android.content.ContentResolver,
            key: String,
        ): JSONObject? = try {
            Settings.Secure.getString(cr, key)?.let { JSONObject(it) }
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

class AppState(private val context: Context) {

    var screen by mutableStateOf<Screen>(Screen.Main)
    var config by mutableStateOf(Config.load(context))
        private set

    /**
     * 高级设置里三个折叠分组，默认只展开最常用的「关闭与断开」。
     * 只影响界面，不写进配置——下次打开应用恢复成默认展开状态。
     */
    var advancedGroups by mutableStateOf(setOf(ADV_GROUP_CLOSE))
        private set

    var apps by mutableStateOf(emptyList<AppInfo>())
    var appsLoading by mutableStateOf(false)
    var pickerMode by mutableIntStateOf(MODE_MULTI)
    var pickerSelection by mutableStateOf(setOf<String>())

    /**
     * 选择器正在为哪一组选东西；null 表示默认组（顶层配置）。
     *
     * 选择器只有一个页面，三处入口共用：默认组的目标应用、某个组的目标应用、
     * 某个组的客户端。靠这个字段把结果写回对的地方。
     */
    var editingRuleId by mutableStateOf<String?>(null)
        private set
    var diagnostics by mutableStateOf(Diagnostics.load(context, config))
    internal var clientTest by mutableStateOf(ClientTest.load(context))
        private set

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences(Config.PREFS_NAME, Context.MODE_PRIVATE)

    /** 卸载广播在别的组件里改完配置后，界面要跟着变 */
    private val prefsListener =
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == Config.KEY_JSON) {
                mainHandler.post { config = Config.load(context) }
            }
        }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        // 旧版本没有卸载清理，打开 App 时补一次；删掉包名才能让重装默认关闭
        executor.execute {
            val gone = ConfigCleaner.findMissing(context, config)
            if (gone.isNotEmpty()) {
                mainHandler.post {
                    val next = config.withoutPackages(gone)
                    if (next != config) save(next)
                }
            }
        }
    }

    /** Activity 销毁时解绑，避免监听器一直持有已销毁的界面 */
    fun dispose() {
        try {
            prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        } catch (t: Throwable) {
            // 忽略
        }
        executor.shutdown()
    }

    fun save(next: Config) {
        // 白名单里只留仍是目标的应用：移出目标、换组后孤儿项自动消失
        val pruned = next.pruneBackgroundApps()
        // 换了客户端，能力探测的那份缓存立刻作废，诊断页不用等一分钟后才更新
        if (pruned.vpnPackage != config.vpnPackage) AppsRepository.invalidateInspection()
        config = pruned
        Config.save(context, pruned)
    }

    /** 从二级页面回到主页时要落在哪一页（0 首页 / 1 应用 / 2 设置…） */
    private var pendingMainPage = 0

    /** 主页首次组合时取一次；取完清零，之后普通切页不受影响 */
    fun takeMainPage(): Int {
        val page = pendingMainPage
        pendingMainPage = 0
        return page
    }

    /**
     * 应用页刚移除的一批应用，留着给用户反悔。
     *
     * 只记包名和原属列表，不存整份 Config——5 秒里用户可能又改了别的设置，
     * 撤销时在当前 Config 上加回，不会把那几秒的改动一起回退掉。
     *
     * [packages] 是「包 -> 原属列表（true 为目标应用）」的映射。撤销窗口里连着移除的
     * 几批都并进来，点一次撤销各自放回原列表——之前只存一条，连着移除时先移除的
     * 那批就撤不回来了。
     */
    data class PendingUndo(
        val packages: Map<String, Boolean>,
        val label: String,
    )

    var undo by mutableStateOf<PendingUndo?>(null)
        private set

    private var undoClear = Runnable { undo = null }

    /** 移除应用：真删掉，同时挂一个几秒的撤销条 */
    fun removeApps(pkgs: Set<String>, fromTargets: Boolean, label: String) {
        val removed = pkgs.intersect(if (fromTargets) config.targets else config.offTargets)
        if (removed.isEmpty()) return
        val next = if (fromTargets) {
            config.copy(targets = config.targets - removed)
        } else {
            config.copy(offTargets = config.offTargets - removed)
        }
        save(next)
        // 窗口内连续移除：并入同一条，撤销时一次性全放回
        val merged = UndoPolicy.merge(undo?.packages, removed, fromTargets)
        undo = PendingUndo(merged, UndoPolicy.label(merged, label))
        mainHandler.removeCallbacks(undoClear)
        mainHandler.postDelayed(undoClear, UNDO_WINDOW_MS)
    }

    /**
     * 撤销移除：按每个包原来的归属放回，走 keepOn / keepOff 保证同名应用不会落进两张表。
     *
     * 两批分开处理——一批回目标应用、一批回关闭列表时，各走各的冲突清理，
     * 不能把整包混在一张表里 addAll，否则后加的会把先加的挤掉。
     */
    fun undoRemoval() {
        val u = undo ?: return
        mainHandler.removeCallbacks(undoClear)
        undo = null
        var next = config
        val toTargets = u.packages.filter { it.value }.keys
        val toOff = u.packages.filter { !it.value }.keys
        if (toTargets.isNotEmpty()) {
            next = RuleConflicts.keepOn(next, next.targets + toTargets).first
        }
        if (toOff.isNotEmpty()) {
            next = RuleConflicts.keepOff(next, next.offTargets + toOff).first
        }
        save(next)
    }

    fun dismissUndo() {
        mainHandler.removeCallbacks(undoClear)
        undo = null
    }

    /**
     * 清空全部运行日志。
     *
     * 普通 App 没有 WRITE_SECURE_SETTINGS，直接写 Settings.Secure 会静默失败，
     * 所以请 system_server 里的模块代删，并先把本地界面清空。
     */
    fun clearLog() {
        try {
            context.sendBroadcast(Intent(Engine.ACTION_CLEAR_LOG).setPackage("android"))
        } catch (t: Throwable) {
            // 忽略，界面仍然先清空
        }
        diagnostics = diagnostics.copy(log = "")
    }

    /**
     * 取完整日志（最多 1500 行，比界面能看到的 500 行多）。
     *
     * 普通应用写不进 Settings.Secure，所以流程是：发广播请模块代写 → 等一下读回来 →
     * 读完请模块清空。700 毫秒是给它排队写设置的余量，模块那边是同步写。
     *
     * @param onReady 回调在主线程；拿不到时给空字符串，由调用方提示「模块没响应」
     */
    fun requestFullLog(onReady: (String) -> Unit) {
        try {
            context.sendBroadcast(Intent(Engine.ACTION_DUMP_LOG).setPackage("android"))
        } catch (t: Throwable) {
            onReady("")
            return
        }
        mainHandler.postDelayed({
            // 这份最多 1500 行、一百多 KB，主线程读会卡一帧
            try {
                executor.execute {
                    val text = try {
                        Settings.Secure.getString(
                            context.contentResolver,
                            ModuleLog.FULL_KEY,
                        ).orEmpty()
                    } catch (t: Throwable) {
                        ""
                    }
                    if (text.isNotEmpty()) {
                        try {
                            context.sendBroadcast(
                                Intent(Engine.ACTION_CLEAR_LOG_FULL).setPackage("android")
                            )
                        } catch (t: Throwable) {
                            // 清不掉只是多占一点设置空间
                        }
                    }
                    mainHandler.post { onReady(text) }
                }
            } catch (t: Throwable) {
                onReady("")
            }
        }, 700L)
    }

    /** 最新一次读取的编号：后台线程排队时，只有最后一次的结果值得写回 */
    private var diagnosticsSeq = 0

    /**
     * 读一遍系统侧状态。
     *
     * 这里要读十几次 Settings.Secure（每次都是一次跨进程调用），再查包管理器和网络状态。
     * 以前是主线程直接做：打开诊断页、点刷新、内容变化触发的刷新都会卡一下，低端机上
     * 能看出掉帧。现在整段丢给后台线程，只把结果搬回主线程赋值。
     *
     * 首屏那份仍然是同步读的——冷启动只做一次，换成异步会让状态卡先闪一下「模块未运行」，
     * 比省下的几十毫秒更扎眼。
     */
    fun refreshDiagnostics() {
        val seq = ++diagnosticsSeq
        val cfg = config
        try {
            executor.execute {
                val next = Diagnostics.load(context, cfg)
                mainHandler.post {
                    // 单线程池是 FIFO，但快速连点时前面的结果已经过时，别拿它盖掉新的
                    if (seq == diagnosticsSeq) diagnostics = next
                }
            }
        } catch (t: Throwable) {
            // 界面已销毁（线程池关了）：这次刷新没有意义
        }
    }

    private var refreshPosted = false

    /**
     * 由 Settings.Secure 的观察者调用：合并短时间内的多次变化。
     *
     * 一次状态切换常常连着写好几个键（心跳、运行时快照、失败记录、耗时），
     * 观察者会挨个回调；300 毫秒内只读一次，避免一瞬间把日志和包信息各读十几遍。
     */
    fun requestRefresh() {
        if (refreshPosted) return
        refreshPosted = true
        mainHandler.postDelayed({
            refreshPosted = false
            refreshDiagnostics()
        }, 300L)
    }

    fun refreshClientTest() {
        val current = clientTest
        val loaded = ClientTest.load(context)
        // 新测试刚发出时，Settings 里可能还是上一次的结果；不要用它覆盖 running。
        if (current?.status == "running" && (loaded == null || loaded.at < current.at)) return
        clientTest = loaded
    }

    fun testClient(mode: String, pkg: String = config.vpnPackage) {
        if (pkg.isEmpty()) return
        try {
            context.sendBroadcast(
                Intent(ModuleContract.ACTION_TEST_CLIENT)
                    .setPackage("android")
                    .putExtra(ModuleContract.EXTRA_CLIENT_PACKAGE, pkg)
                    .putExtra(ModuleContract.EXTRA_CLIENT_MODE, mode)
            )
        } catch (t: Throwable) {
            // 模块未注入时不会有响应，界面超时后会提示
        }
        clientTest = ClientTest(
            at = System.currentTimeMillis(),
            packageName = pkg,
            mode = mode,
            status = "running",
            detail = L("已发送测试请求…"),
        )
    }

    fun forgetClientMode(pkg: String = config.vpnPackage) {
        if (pkg.isEmpty()) return
        try {
            context.sendBroadcast(
                Intent(ModuleContract.ACTION_FORGET_CLIENT)
                    .setPackage("android")
                    .putExtra(ModuleContract.EXTRA_CLIENT_PACKAGE, pkg)
            )
        } catch (t: Throwable) {
            // 忽略
        }
        mainHandler.postDelayed({ refreshClientTest() }, 500L)
    }

    /** 开始探测客户端的启动方式：让模块记下用户手动连接时用哪个入口 */
    fun startProbe(pkg: String) {
        if (pkg.isEmpty()) return
        try {
            context.sendBroadcast(
                Intent(ModuleContract.ACTION_START_PROBE)
                    .setPackage("android")
                    .putExtra(ModuleContract.EXTRA_PROBE_PACKAGE, pkg)
            )
        } catch (t: Throwable) {
            // 模块未注入时没有响应，界面提示由调用方处理
        }
    }

    /** 停止探测 */
    fun stopProbe() {
        try {
            context.sendBroadcast(Intent(ModuleContract.ACTION_STOP_PROBE).setPackage("android"))
        } catch (t: Throwable) {
            // 忽略
        }
    }

    /** 读探测结果；过期或不匹配当前客户端时返回 null */
    fun readProbeResult(pkg: String): LaunchProbeRecord? {
        val raw = try {
            Settings.Secure.getString(context.contentResolver, ModuleContract.PROBE_RESULT_KEY)
        } catch (t: Throwable) {
            null
        }
        val record = LaunchProbeRecord.parse(raw) ?: return null
        if (record.packageName != pkg) return null
        if (System.currentTimeMillis() - record.at > LaunchProbeRecord.MAX_AGE_MS) return null
        return record
    }

    fun markClientTestTimeout() {
        val current = clientTest ?: return
        if (current.status != "running") return
        clientTest = current.copy(
            status = "failure",
            detail = L("没有收到模块响应，确认模块已启用并重启后再试"),
        )
    }

    /** 与快捷磁贴相同的暂停开关；App 自己不能写 Settings.Secure，只能请模块代改。 */
    fun togglePause() {
        try {
            context.sendBroadcast(
                Intent(ModuleContract.ACTION_TOGGLE_PAUSE).setPackage("android")
            )
        } catch (t: Throwable) {
            // 忽略，模块没注入时不会有任何效果
        }
        mainHandler.postDelayed({ refreshDiagnostics() }, 500L)
    }

    fun toggleAdvancedGroup(id: String) {
        advancedGroups = if (id in advancedGroups) advancedGroups - id else advancedGroups + id
    }

    fun loadApps(force: Boolean = false) {
        if (appsLoading) return
        if (apps.isNotEmpty() && !force) return
        appsLoading = true
        executor.execute {
            // 只装名称和包名：图标改成每行滚到眼前再取，几百个应用同时解码会把首帧拖慢
            val list = AppsRepository.loadLaunchable(context)
            mainHandler.post {
                apps = list
                appsLoading = false
            }
        }
    }

    /**
     * 打开应用选择器。
     *
     * @param ruleId 为哪一组选；null 是默认组。选完回到来时的页面，不会把用户
     *   从规则组列表踢回首页
     */
    fun openPicker(mode: Int, ruleId: String? = null) {
        editingRuleId = ruleId
        pickerMode = mode
        pickerSelection = when (mode) {
            MODE_SINGLE -> listOfNotNull(config.vpnPackage.takeIf { it.isNotEmpty() }).toSet()
            MODE_OFF -> config.offTargets
            MODE_BG_APPS -> config.closeOnBackgroundApps intersect config.allTargets()
            MODE_RULE_CLIENT -> listOfNotNull(ruleOf(ruleId)?.vpnPackage?.takeIf { it.isNotEmpty() }).toSet()
            MODE_RULE_TARGETS -> ruleOf(ruleId)?.targets.orEmpty()
            else -> config.targets
        }
        // 「退出后自动断开」从设置页进入，选完要回到设置页而不是首页
        if (mode == MODE_BG_APPS) pendingMainPage = 2
        screen = Screen.Picker
        loadApps()
    }

    fun ruleOf(id: String?): VpnRule? =
        id?.let { rid -> config.rules.firstOrNull { it.id == rid } }

    fun toggleSelection(packageName: String) {
        // 总开关没开时名单纯查看，不允许改；也不允许把非目标应用加进来
        if (pickerMode == MODE_BG_APPS) {
            if (!config.closeOnBackground || packageName !in config.allTargets()) return
        }
        pickerSelection = if (pickerMode == MODE_SINGLE || pickerMode == MODE_RULE_CLIENT) {
            setOf(packageName)
        } else if (pickerSelection.contains(packageName)) {
            pickerSelection - packageName
        } else {
            pickerSelection + packageName
        }
    }

    fun confirmPicker() {
        val selection = LinkedHashSet(pickerSelection)
        val ruleId = editingRuleId
        when (pickerMode) {
            MODE_BG_APPS -> {
                if (config.closeOnBackground) {
                    val allowed = config.allTargets()
                    save(config.copy(closeOnBackgroundApps = selection intersect allowed))
                }
                screen = Screen.Main
                return
            }
            MODE_RULE_CLIENT -> {
                val pkg = selection.firstOrNull().orEmpty()
                if (ruleId != null && pkg.isNotEmpty()) {
                    updateRule(ruleId) { it.copy(vpnPackage = pkg) }
                    AppsRepository.invalidateInspection()
                }
                screen = Screen.RuleGroups
                return
            }
            MODE_RULE_TARGETS -> {
                if (ruleId != null) {
                    // 同一个应用只能属于一组：从别的组和默认组里摘掉。
                    // 留着的话，两个组都认为它是自己的目标，切换时会来回抢
                    val dropped = config.rules.filter { it.id != ruleId }
                        .sumOf { (it.targets intersect selection).size } +
                        (config.targets intersect selection).size
                    val next = config.rules.map {
                        if (it.id == ruleId) it.copy(targets = selection)
                        else it.copy(targets = it.targets - selection)
                    }
                    save(config.copy(rules = next, targets = config.targets - selection))
                    if (dropped > 0) {
                        Toast.makeText(
                            context,
                            Lf("已从其他组移出 %s 个应用", dropped),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
                screen = Screen.RuleGroups
                return
            }
        }
        val (next, dropped) = when (pickerMode) {
            MODE_SINGLE -> config.copy(vpnPackage = pickerSelection.firstOrNull().orEmpty()) to 0
            MODE_OFF -> RuleConflicts.keepOff(config, selection)
            else -> RuleConflicts.keepOn(config, selection)
        }
        save(next)
        if (dropped > 0) {
            // 交叉项会被静默清掉，说一声，免得用户以为自己的选择丢了
            Toast.makeText(
                context,
                if (pickerMode == MODE_OFF) {
                    Lf("已从「目标应用」移出 %s 个冲突项", dropped)
                } else {
                    Lf("已从「打开时关闭 VPN」移出 %s 个冲突项", dropped)
                },
                Toast.LENGTH_SHORT,
            ).show()
        }
        screen = Screen.Main
    }

    fun closePicker() {
        screen = if (editingRuleId != null) Screen.RuleGroups else Screen.Main
        editingRuleId = null
    }

    // ---------------------------------------------------------------- 规则组

    fun openRuleGroups() {
        screen = Screen.RuleGroups
    }

    fun closeRuleGroups() {
        screen = Screen.Main
        editingRuleId = null
    }

    /** 新建一组；返回新组的 id，调用方可以紧接着打开客户端选择 */
    fun addRule(label: String, vpnPackage: String): String {
        val id = VpnRule.newId()
        save(config.copy(rules = config.rules + VpnRule(id = id, label = label, vpnPackage = vpnPackage)))
        return id
    }

    fun updateRule(id: String, block: (VpnRule) -> VpnRule) {
        save(config.copy(rules = config.rules.map { if (it.id == id) block(it) else it }))
    }

    fun removeRule(id: String) {
        save(config.copy(rules = config.rules.filterNot { it.id == id }))
        if (editingRuleId == id) editingRuleId = null
    }

    /** 导出配置到 SAF 选定的文件；返回是否成功 */
    fun exportConfig(uri: Uri): Boolean = try {
        val json = JSONObject(config.toJson()).toString(2)
        context.contentResolver.openOutputStream(uri)?.use { out ->
            out.write(json.toByteArray(Charsets.UTF_8))
            out.flush()
        }
        true
    } catch (t: Throwable) {
        false
    }

    /** 从 SAF 选定的文件导入配置；返回是否成功 */
    fun importConfig(uri: Uri): Boolean = try {
        val text = context.contentResolver.openInputStream(uri)
            ?.bufferedReader()
            ?.use { it.readText() }
        val parsed = Config.parse(text)
        if (parsed == null) {
            false
        } else {
            // 导入的配置可能来自旧设备，里面会有这台手机没装的应用，先摘掉
            val gone = ConfigCleaner.findMissing(context, parsed)
            val trimmed = if (gone.isEmpty()) parsed else parsed.withoutPackages(gone)
            // 旧配置里可能同一个应用同时在「开」「关」两边，导入时按「关优先」清一次
            val (cleaned, conflicts) = RuleConflicts.normalize(trimmed)
            save(cleaned)
            refreshDiagnostics()
            if (!conflicts.isEmpty) {
                Toast.makeText(
                    context,
                    Lf("已清理 %s 个应用 / %s 个 Wi-Fi 的冲突规则", conflicts.apps.size, conflicts.wifi.size),
                    Toast.LENGTH_LONG,
                ).show()
            }
            true
        }
    } catch (t: Throwable) {
        false
    }

    /**
     * 打开 LSPosed 管理器。
     *
     * 管理器被冻结 / 停用 / 装在分身里时 [PackageManager.getLaunchIntentForPackage]
     * 返回 null，以前直接 return false，界面只提示「没有找到」——用户手里明明装着，
     * 却没有任何可操作的东西（#15 那位就卡在这里）。现在退回应用详情页，
     * 至少能点「启用」或解除冻结。
     *
     * 包名不再写死：Vector 是 LSPosed 改名后的延续，管理器换成了
     * `org.matrix.vector.manager`，写死一个包名会让 Vector 用户看到「没安装」（#26）。
     */
    fun openLsposed(): Boolean {
        val pkg = LspManager.resolve(context) ?: return false
        return try {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            } else {
                openAppDetails(pkg)
            }
        } catch (t: Throwable) {
            // 部分 ROM 会拦掉后台启动 Activity（抛 SecurityException），没装则是 ActivityNotFound
            openAppDetails(pkg)
        }
    }

    /** 系统「设置 → VPN」；极少数 ROM 没有这个页面，退回设置首页 */
    fun openVpnSettings(): Boolean = try {
        context.startActivity(
            Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (t: Throwable) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        } catch (t2: Throwable) {
            false
        }
    }

    /** 应用详情页：自启动、电池优化、强制停止都在这一页里 */
    fun openAppDetails(pkg: String): Boolean = try {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:$pkg"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (t: Throwable) {
        false
    }

    fun labelOf(packageName: String): String =
        apps.firstOrNull { it.packageName == packageName }?.label
            ?: AppsRepository.labelOf(context, packageName)

    companion object {

        /** 移除应用后可撤销的时长 */
        const val UNDO_WINDOW_MS = 5_000L

        const val MODE_MULTI = 0
        const val MODE_SINGLE = 1

        /** 选择「打开时关闭 VPN」的应用 */
        const val MODE_OFF = 2

        /** 给某个规则组选目标应用 */
        const val MODE_RULE_TARGETS = 3

        /** 给某个规则组选客户端（单选） */
        const val MODE_RULE_CLIENT = 4

        /** 「退出后自动断开」的生效应用白名单（只列目标应用） */
        const val MODE_BG_APPS = 5

        /** 高级设置三个折叠分组的 id，界面和默认展开状态都用它 */
        const val ADV_GROUP_CLOSE = "close"
        const val ADV_GROUP_COMPAT = "compat"
        const val ADV_GROUP_HINTS = "hints"
    }
}
