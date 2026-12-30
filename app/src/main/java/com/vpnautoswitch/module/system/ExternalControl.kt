package com.vpnautoswitch.module.system

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import com.vpnautoswitch.module.ModuleContract

/**
 * 通过 VPN 客户端**自己暴露的外部控制入口**来启动 / 停止它。
 *
 * 背景：always-on VPN 只负责「让系统去 bind 它的 VpnService」，至于服务被 bind 之后
 * 要不要真的建立隧道，取决于客户端自己。Clash 系（Clash Meta / Clash for Android）
 * 就没有实现这个逻辑，所以设置写了也不会连上。
 *
 * 它们另外提供了一个导出的 `ExternalControlActivity`，响应：
 *   <包名>.action.START_CLASH
 *   <包名>.action.STOP_CLASH
 *   <包名>.action.TOGGLE_CLASH
 * 这是官方给「快捷方式 / 自动化工具」用的入口，等价于用户在 App 里点连接。
 *
 * 后缀不是统一的：FlClash 导出的是 `<包名>.action.START` / `.STOP`（QuickActionActivity），
 * 少一个 `_CLASH`。所以入口按客户端配置成候选列表，见 [ClientRecipe.startSuffixes]。
 */
internal object ExternalControl {

    /** 记住哪些客户端需要走外部控制，下次打开应用直接走这条路径，不用再等 always-on 超时 */
    internal const val KEY = "vpn_autoswitch_external_pkgs"

    /**
     * 用户在「客户端适配」里手动测过、并确认要用的方式。
     *
     * 和上面的自动记忆分开存：自动记忆每次连上都会改写（这轮靠服务连上就记 service，
     * 下轮靠界面就连记 activity），用户测试出来的选择活不过一次重启。固定之后
     * [remember] 不再覆盖，只有「清除记忆」或再测一次才会改。
     */
    internal const val PIN_KEY = "vpn_autoswitch_pinned_modes"

    /** 预热时等 onServiceConnected 的上限：客户端可能是冷启动，给足 6 秒 */
    internal const val PREWARM_TIMEOUT_MS = 6_000L

    /**
     * 确认过「没有这个入口」的 `包名|后缀`。
     *
     * 按后缀分开记：一个客户端可能没有 `action.START_CLASH` 却有 `action.START`
     * （FlClash 就是这样），按包名整体拉黑会让第二个候选永远试不到。
     */
    internal val unsupportedStart = HashSet<String>()
    internal val unsupportedStop = HashSet<String>()

    /** 已经记过「固定方式过期」的 `包|版本`，避免每次轮询都往日志里写一行 */
    internal val staleLogged = HashSet<String>()

    /** 查不到 VpnService 的包 → 探测失败的时刻（[SERVICE_PROBE_TTL_MS] 后重试） */
    internal val noVpnService = HashMap<String, Long>()

    /** 包 → 上次把它的界面拉到前台的时刻（节流用，[UI_REOPEN_GUARD_MS] 内不重拉） */
    internal val uiShownAt = HashMap<String, Long>()

    /** 同一个客户端的界面在这个窗口内最多被拉一次 */
    internal const val UI_REOPEN_GUARD_MS = 20_000L

    /** 探测失败结果的保留时长：客户端升级 / 刚装好时 PackageManager 会短暂查不到 */
    internal const val SERVICE_PROBE_TTL_MS = 60_000L

    /** 启动服务之后隔多久回来看进程还在不在 */
    internal const val SERVICE_CHECK_DELAY_MS = 2_000L
    private var cachedKnown: MutableSet<String>? = null

    // ------------------------------------------------------------ 一次启动请求的观察结果

    /**
     * `startForegroundService` 明确被系统拒绝（返回 null）。
     *
     * 和「发出去了但没连上」是两件事：前者说明包状态或后台限制把它挡住了，
     * 后者说明请求被接受、问题在客户端内部。以前两者在日志里都只有一行 started/restart，
     * 失败归因只能靠猜。
     */
    const val OUTCOME_REJECTED = "rejected"

    /** 请求被接受，两秒后进程已经不在（客户端自己退了） */
    const val OUTCOME_GONE = "gone"

    /** 请求被接受，两秒后进程还在（在等隧道建立） */
    const val OUTCOME_ALIVE = "alive"

    /** 请求刚发出，还没到复查时间 */
    const val OUTCOME_ACCEPTED = "accepted"

    // ------------------------------------------------------------ 成功连上过的记录

    /**
     * 哪些客户端成功建立过隧道，形如 `包=时刻`。
     *
     * 这是「第一次使用必须手动授权」唯一可靠的判据。系统没有持久化的 VPN 授权表可查，
     * `VpnService.prepare` 又只能查调用方自己，所以换个角度：模块只在真正看到隧道之后
     * 才记一笔。没这条记录 + 现在拉不起来，结论就是「还没授权过，先手动连一次」——
     * issue #3 那句「必须自己手动打开连接一次才会判定」正是这个。
     */
    internal const val CONNECTED_KEY = "vpn_autoswitch_connected_pkgs"

    /** 最多记几台客户端的连通时间，够判断「有没有成功过」就行 */
    internal const val CONNECTED_MAX_ENTRIES = 6

    /** 同一个包这么多秒内只写一次，避免连接窗口里每 900ms 都写设置 */
    internal const val CONNECTED_WRITE_GUARD_MS = 60_000L

    internal val connectedWrittenAt = HashMap<String, Long>()

    /** 记一笔「这个客户端确实连上过」；连上后每次 ensureVpn 都会调，内部有节流 */
    fun markConnected(ctx: Context, pkg: String) {
        if (pkg.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        val last = connectedWrittenAt[pkg] ?: 0L
        if (last != 0L && now - last < CONNECTED_WRITE_GUARD_MS) return
        connectedWrittenAt[pkg] = now
        val map = readConnected(ctx)
        map[pkg] = System.currentTimeMillis()
        // 只留最近几条：这张表只回答「有没有成功过」，不需要完整历史
        val kept = map.entries.sortedByDescending { it.value }.take(CONNECTED_MAX_ENTRIES)
        try {
            Settings.Secure.putString(
                ctx.contentResolver,
                CONNECTED_KEY,
                kept.joinToString(",") { "${it.key}=${it.value}" },
            )
        } catch (t: Throwable) {
            // 写不进去只影响「从未连上」的判断，最多多给一次手动连接提示
        }
    }

    /** 这个客户端最后一次成功连上的时刻；0 表示模块没见过它连上 */
    fun lastConnectedAt(ctx: Context, pkg: String): Long {
        if (pkg.isEmpty()) return 0L
        return readConnected(ctx)[pkg] ?: 0L
    }

    fun everConnected(ctx: Context, pkg: String): Boolean = lastConnectedAt(ctx, pkg) > 0L

    internal fun readConnected(ctx: Context): MutableMap<String, Long> {
        val map = HashMap<String, Long>()
        try {
            Settings.Secure.getString(ctx.contentResolver, CONNECTED_KEY)
                ?.split(',')
                ?.forEach { entry ->
                    val pkg = entry.substringBefore('=', "").trim()
                    val at = entry.substringAfter('=', "").trim().toLongOrNull()
                    if (pkg.isNotEmpty() && at != null && at > 0L) map[pkg] = at
                }
        } catch (t: Throwable) {
            // 读不到当作没连过
        }
        return map
    }

    /**
     * 已确认的启动方式："activity"（客户端导出的外部控制界面）或 "service"（直接启 VpnService）。
     * 只有**确实靠外部手段连上**过才会记录，避免把 always-on 能连上的客户端误判成外部控制。
     */
    fun modeOf(ctx: Context, pkg: String): String? {
        if (pkg.isEmpty()) return null
        // 用户固定过就用固定的：自动记忆可能被下一轮的成功路径改写
        return pinnedMode(ctx, pkg)
            ?: known(ctx).firstOrNull { it.startsWith("$pkg|") }?.substringAfter('|')
    }

    fun isKnown(ctx: Context, pkg: String): Boolean = modeOf(ctx, pkg) != null

    /** App 进程里可能缓存了旧值；界面刷新时强制重新读 Settings。 */
    fun modeOfFresh(ctx: Context, pkg: String): String? {
        cachedKnown = null
        return modeOf(ctx, pkg)
    }

    /**
     * 自动记住这次走通的方式。
     *
     * @return 是否真的写进去了。用户固定过就返回 false——调用方不能一边什么都没写，
     * 一边在日志里说「remembered」，排障的人会以为记录已经变了。
     */
    fun remember(ctx: Context, pkg: String, mode: String): Boolean {
        if (pkg.isEmpty() || mode.isEmpty()) return false
        // 用户固定过就不再改写，否则「测试外部控制」记下的 activity 会被某一次
        // 靠服务连上的成功覆盖掉，界面上看起来就是「选项自己变了」
        if (pinnedMode(ctx, pkg) != null) return false
        val set = known(ctx)
        set.removeAll { it.startsWith("$pkg|") }
        set.add("$pkg|$mode")
        saveKnown(ctx, set)
        return true
    }

    /** 一条固定记录的样子，给诊断和客户端适配界面显示 */
    data class PinState(
        val mode: String,
        val version: Int,
        val at: Long,
        val stale: Boolean,
    )

    /**
     * 用户手动确认过的启动方式；null 表示跟随自动记忆。
     *
     * 客户端升级之后这里会返回 null：升级可能改掉了导出的入口或者服务的行为，
     * 继续按旧方式重试只会一轮一轮失败。让引擎回到「重新学」的状态，
     * 比拿着一条过期记录硬试要好——issue #18 就是固定值一直生效、日志里却看不出原因。
     */
    fun pinnedMode(ctx: Context, pkg: String): String? {
        if (pkg.isEmpty()) return null
        val entry = PinCodec.entryFor(readPinnedRaw(ctx), pkg) ?: return null
        val version = clientVersion(ctx, pkg)
        if (PinCodec.isStale(entry, version)) {
            // 引擎每秒都会问一次，只记第一遍
            if (staleLogged.add("$pkg|${entry.version}")) {
                ModuleLog.append(
                    ctx,
                    "pinned ${entry.mode} for $pkg looks stale " +
                        "(client ${entry.version} -> $version), learning again",
                )
            }
            return null
        }
        if (ClientRecipes.pinConflicts(pkg, entry.mode)) {
            // 固定成 service，可这个客户端明明导出了外部控制入口：服务起得来不代表
            // 隧道建得起来（FlClash 就是「started」之后再无隧道）。继续听这条固定，
            // 等于把唯一能用的路挡在外面。引擎每秒都会问一次，只记第一遍。
            if (staleLogged.add("$pkg|conflict|${entry.mode}")) {
                ModuleLog.append(
                    ctx,
                    "pinned ${entry.mode} for $pkg conflicts with the recipe " +
                        "(${ClientRecipes.labelOf(pkg)} has an external control entry), learning again",
                )
            }
            return null
        }
        return entry.mode
    }

    /** 诊断用：固定记录当前是什么状态，过期也照样返回 */
    fun pinState(ctx: Context, pkg: String): PinState? {
        if (pkg.isEmpty()) return null
        val entry = PinCodec.entryFor(readPinnedRaw(ctx), pkg) ?: return null
        return PinState(
            mode = entry.mode,
            version = entry.version,
            at = entry.at,
            // 和配方矛盾也算过期：界面不能一边显示「已固定 service」，
            // 引擎一边已经不理它了
            stale = PinCodec.isStale(entry, clientVersion(ctx, pkg)) ||
                ClientRecipes.pinConflicts(pkg, entry.mode),
        )
    }

    fun pin(ctx: Context, pkg: String, mode: String) {
        if (pkg.isEmpty() || mode.isEmpty()) return
        val entry = PinCodec.Entry(pkg, mode, clientVersion(ctx, pkg), System.currentTimeMillis())
        val entries = PinCodec.upsert(PinCodec.parse(readPinnedRaw(ctx)), entry)
        writePinned(ctx, entries)
        staleLogged.remove("$pkg|${entry.version}")
        clearPinFailures(ctx, pkg)
    }

    fun unpin(ctx: Context, pkg: String) {
        if (pkg.isEmpty()) return
        val entries = PinCodec.remove(PinCodec.parse(readPinnedRaw(ctx)), pkg)
        writePinned(ctx, entries)
        staleLogged.removeAll { it.startsWith("$pkg|") }
    }

    internal fun readPinnedRaw(ctx: Context): String? = try {
        Settings.Secure.getString(ctx.contentResolver, PIN_KEY)
    } catch (t: Throwable) {
        null
    }

    internal fun writePinned(ctx: Context, entries: List<PinCodec.Entry>) {
        try {
            Settings.Secure.putString(ctx.contentResolver, PIN_KEY, PinCodec.format(entries))
        } catch (t: Throwable) {
            // 写不进去只影响下次是否还会被自动记忆覆盖
        }
    }

    /** 客户端版本号；查不到返回 0，此时不做过期判断 */
    fun clientVersion(ctx: Context, pkg: String): Int = try {
        val info = ctx.packageManager.getPackageInfo(pkg, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION")
            info.versionCode
        }
    } catch (t: Throwable) {
        0
    }

    // ------------------------------------------------------------ 固定方式的失败轮数

    /** 连续多少轮按固定方式启动都没连上，见 [notePinFailure] */
    internal const val PIN_FAIL_KEY = "vpn_autoswitch_pin_fails"

    fun pinFailRounds(ctx: Context, pkg: String): Int {
        if (pkg.isEmpty()) return 0
        return readPinFails(ctx)[pkg] ?: 0
    }

    /**
     * 记一轮「按固定方式没拉起来」，返回累计轮数。
     *
     * 一轮只该调一次（调用方用 serviceModeHintLogged 保证），所以这个数就是
     * 「用户第几次打开目标应用都没连上」。攒到阈值说明这条路真的不通，
     * 该换一条，而不是继续重试。
     */
    fun notePinFailure(ctx: Context, pkg: String): Int {
        if (pkg.isEmpty()) return 0
        val map = readPinFails(ctx)
        val next = (map[pkg] ?: 0) + 1
        map[pkg] = next
        try {
            Settings.Secure.putString(
                ctx.contentResolver,
                PIN_FAIL_KEY,
                map.entries.joinToString(",") { "${it.key}=${it.value}" },
            )
        } catch (t: Throwable) {
            // 记不下来最多就是永远不换路，不影响连接本身
        }
        return next
    }

    fun clearPinFailures(ctx: Context, pkg: String) {
        if (pkg.isEmpty()) return
        val map = readPinFails(ctx)
        if (map.remove(pkg) == null) return
        try {
            Settings.Secure.putString(
                ctx.contentResolver,
                PIN_FAIL_KEY,
                map.entries.joinToString(",") { "${it.key}=${it.value}" },
            )
        } catch (t: Throwable) {
            // 忽略
        }
    }

    internal fun readPinFails(ctx: Context): MutableMap<String, Int> {
        val map = HashMap<String, Int>()
        try {
            Settings.Secure.getString(ctx.contentResolver, PIN_FAIL_KEY)
                ?.split(',')
                ?.forEach { entry ->
                    val pkg = entry.substringBefore('=', "").trim()
                    val count = entry.substringAfter('=', "").trim().toIntOrNull()
                    if (pkg.isNotEmpty() && count != null && count > 0) map[pkg] = count
                }
        } catch (t: Throwable) {
            // 读不到当作没记过
        }
        return map
    }

    fun forget(ctx: Context, pkg: String) {
        if (pkg.isEmpty()) return
        val set = known(ctx)
        if (!set.removeAll { it.startsWith("$pkg|") }) return
        saveKnown(ctx, set)
    }

    /** 重新测试时清掉“这个客户端不行”的缓存，允许重新探测。 */
    fun resetProbe(pkg: String) {
        if (pkg.isEmpty()) return
        unsupportedStart.removeAll { it.startsWith("$pkg|") }
        unsupportedStop.removeAll { it.startsWith("$pkg|") }
        noVpnService.remove(pkg)
    }

    /**
     * 连续「静默启动没救回来、只能靠界面」的轮数。
     *
     * 1.6.5 起每次连接都先给静默两次机会，对服务起不来的客户端等于每轮白等
     * 两次初始化宽限（约 6~9 秒才看到界面）。连着两轮都只能靠界面，说明它的
     * VpnService 就是不会自己建隧道，下一轮直接开界面。
     */
    internal const val SILENT_FAIL_KEY = "vpn_autoswitch_silent_fails"

    /** 连续这么多轮只能靠界面，就不再先试静默 */
    const val SILENT_FAIL_LIMIT = 2

    fun silentFails(ctx: Context, pkg: String): Int {
        if (pkg.isEmpty()) return 0
        return readSilentFails(ctx)[pkg] ?: 0
    }

    fun noteSilentFail(ctx: Context, pkg: String) {
        if (pkg.isEmpty()) return
        val map = readSilentFails(ctx)
        map[pkg] = (map[pkg] ?: 0) + 1
        saveSilentFails(ctx, map)
    }

    /** 有一次静默就把它连上了，说明之前的记录已经过时（客户端升级、换了节点等） */
    fun clearSilentFails(ctx: Context, pkg: String) {
        if (pkg.isEmpty()) return
        val map = readSilentFails(ctx)
        if (map.remove(pkg) == null) return
        saveSilentFails(ctx, map)
    }

    internal fun readSilentFails(ctx: Context): MutableMap<String, Int> {
        val map = HashMap<String, Int>()
        try {
            Settings.Secure.getString(ctx.contentResolver, SILENT_FAIL_KEY)
                ?.split(',')
                ?.forEach { entry ->
                    val pkg = entry.substringBefore('=', "").trim()
                    val count = entry.substringAfter('=', "").trim().toIntOrNull()
                    if (pkg.isNotEmpty() && count != null && count > 0) map[pkg] = count
                }
        } catch (t: Throwable) {
            // 读不到就当没记过：最多再多等一轮
        }
        return map
    }

    internal fun saveSilentFails(ctx: Context, map: Map<String, Int>) {
        try {
            val text = map.entries.joinToString(",") { "${it.key}=${it.value}" }
            Settings.Secure.putString(ctx.contentResolver, SILENT_FAIL_KEY, text)
        } catch (t: Throwable) {
            // 同上：只影响下一轮是否要重试静默
        }
    }

    internal fun saveKnown(ctx: Context, set: MutableSet<String>) {
        try {
            Settings.Secure.putString(ctx.contentResolver, KEY, set.joinToString(","))
        } catch (t: Throwable) {
            // 写不进去只影响下次是否要重试，不影响功能
        }
    }

    internal fun known(ctx: Context): MutableSet<String> {
        cachedKnown?.let { return it }
        val set = HashSet<String>()
        try {
            Settings.Secure.getString(ctx.contentResolver, KEY)
                ?.split(',')
                ?.map { it.trim() }
                // 旧版本只存了包名，没有 "|方式"，直接忽略，让该客户端回到 always-on 路径
                ?.filter { it.contains('|') }
                ?.let { set.addAll(it) }
        } catch (t: Throwable) {
            // 忽略
        }
        cachedKnown = set
        return set
    }
}
