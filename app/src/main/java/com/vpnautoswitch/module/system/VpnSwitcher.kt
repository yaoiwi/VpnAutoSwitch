package com.vpnautoswitch.module.system

import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import android.service.quicksettings.TileService
import de.robv.android.xposed.XposedBridge

/**
 * VPN 开关的实际执行者。
 *
 * 思路：操纵系统的「始终开启的 VPN」（always-on VPN）。
 *  - 首选 ConnectivityManager.setAlwaysOnVpnPackageForUser(...)（系统「设置」应用用的同一条路径）
 *  - 该方法在个别版本上不可用时，退化为直接写 Settings.Secure
 *
 * 关闭时会校验设置是否真的被清掉（写入 null 在个别 ROM 上不会删除），
 * 并在日志里留下证据，方便排查「Toast 说关了但 VPN 还在」。
 *
 * 本类运行在 system_server（uid 1000），天然通过 CONTROL_VPN / WRITE_SECURE_SETTINGS 校验。
 */
internal object VpnSwitcher {

    private const val TAG = "VpnAutoSwitch"

    /** Settings.Secure.ALWAYS_ON_VPN_APP，部分 SDK 未公开，直接用字符串 */
    private const val KEY_ALWAYS_ON_APP = "always_on_vpn_app"
    private const val KEY_ALWAYS_ON_LOCKDOWN = "always_on_vpn_lockdown"

    /** 模块自己的辅助键，用于崩溃/重启后恢复用户原有设置 */
    private const val KEY_ORIGINAL_APP = "vpn_autoswitch_original_app"
    private const val KEY_ORIGINAL_LOCKDOWN = "vpn_autoswitch_original_lockdown"
    private const val KEY_ACTIVE = com.vpnautoswitch.module.ModuleContract.ACTIVE_KEY

    /**
     * 让快捷磁贴立刻重画。
     *
     * 磁贴只在用户拉下面板（onStartListening）时重读状态，中间一直显示上一次的样子。
     * 以前磁贴看的是心跳，模块一直在跑，所以「划掉应用、VPN 已经关了」磁贴还亮着；
     * 现在磁贴看 [KEY_ACTIVE]，这里负责在状态变化的那一刻通知它。
     *
     * 调用者是 system_server（uid 1000），系统可能因为「不是磁贴所属应用」而拒绝，
     * 拒绝也无所谓：磁贴自己监听这个键，拉下面板就会纠正。
     */
    private fun refreshTile(ctx: Context) {
        try {
            TileService.requestListeningState(
                ctx,
                ComponentName(
                    com.vpnautoswitch.module.BuildConfig.APPLICATION_ID,
                    com.vpnautoswitch.module.VpnTileService::class.java.name,
                ),
            )
        } catch (t: Throwable) {
            XposedBridge.log("$TAG refresh tile failed: $t")
        }
    }

    fun isActive(cr: ContentResolver): Boolean = try {
        Settings.Secure.getInt(cr, KEY_ACTIVE, 0) == 1
    } catch (t: Throwable) {
        false
    }

    /**
     * 只清「接管标记」，不碰 always-on 设置。
     *
     * 用在标记陈旧的时候：隧道早就没了（用户手动断开、客户端被杀），标记却还是 1，
     * 磁贴和通知就会一直说「已连接」。
     *
     * 不能拿 [disable] 顶替：那会去恢复用户原本的常驻 VPN 设置，而这条隧道并不是
     * 在关闭流程里断的，改设置反而可能把别的客户端弄乱。
     */
    fun markIdle(ctx: Context) {
        try {
            Settings.Secure.putInt(ctx.contentResolver, KEY_ACTIVE, 0)
            refreshTile(ctx)
        } catch (t: Throwable) {
            XposedBridge.log("$TAG mark idle failed: $t")
        }
    }

    /** 系统当前的「始终开启的 VPN」应用 */
    fun currentAlwaysOn(ctx: Context): String? = try {
        Settings.Secure.getString(ctx.contentResolver, KEY_ALWAYS_ON_APP)
    } catch (t: Throwable) {
        null
    }

    /**
     * 从当前 VPN 网络的归属推断是哪个已配置客户端在跑。
     *
     * always-on 没写（用户手动连的、或模块被重启后还没补接管标记）时，
     * [Engine.resolveActivePkg] 认不出隧道归谁，切换判定只能一直返回 UNKNOWN
     * （日志 14:06–14:23 每 30 秒一条）。VPN 网络自己记着所有者 uid，
     * 只在本机已配置的客户端里挑，认不出就返回 null，维持原来的保守行为。
     *
     * 这些方法在 SDK 里是隐藏/系统接口，只用反射取；取不到就当没有。
     */
    fun vpnOwnerPackage(ctx: Context, known: Set<String>): String? {
        if (known.isEmpty()) return null
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val networks = try {
            cm.allNetworks
        } catch (t: Throwable) {
            return null
        }
        for (network in networks) {
            val caps = try {
                cm.getNetworkCapabilities(network)
            } catch (t: Throwable) {
                null
            } ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            val uids = ownerUids(cm, caps) ?: continue
            for (uid in uids) {
                val pkgs = try {
                    ctx.packageManager.getPackagesForUid(uid)?.toList().orEmpty()
                } catch (t: Throwable) {
                    emptyList()
                }
                val hit = pkgs.firstOrNull { it in known }
                if (hit != null) return hit
            }
        }
        return null
    }

    /** VPN 网络的所有者 uid：先试 ConnectivityManager 的接口，再退回 NetworkCapabilities */
    private fun ownerUids(cm: ConnectivityManager, caps: NetworkCapabilities): IntArray? {
        try {
            val m = ConnectivityManager::class.java.getMethod(
                "getConnectionOwnerUid", NetworkCapabilities::class.java,
            )
            val uid = m.invoke(cm, caps) as? Int
            if (uid != null && uid >= 0) return intArrayOf(uid)
        } catch (_: Throwable) {
            // 接口不存在或无权调用：继续试下一条
        }
        try {
            val m = NetworkCapabilities::class.java.getMethod("getAdministratorUids")
            val uids = m.invoke(caps) as? IntArray
            if (uids != null && uids.isNotEmpty()) return uids
        } catch (_: Throwable) {
            // 同上
        }
        try {
            val m = NetworkCapabilities::class.java.getMethod("getOwnerUid")
            val uid = m.invoke(caps) as? Int
            if (uid != null && uid >= 0) return intArrayOf(uid)
        } catch (_: Throwable) {
            // 同上
        }
        return null
    }

    /**
     * 设置已经指向我们的 VPN、但实际没连上时（例如用户在 VPN 客户端里手动断开），
     * 先清空再写回一次，让系统重新 bind 一次 VpnService。
     */
    fun reapply(ctx: Context, vpnPackage: String, lockdown: Boolean): Boolean {
        val cr = ctx.contentResolver
        return try {
            clearAlwaysOn(ctx, "reapply")
            // 只需让设置的 ContentObserver 收到一次变化，250ms 是白等
            Thread.sleep(120)
            applyAlwaysOn(ctx, vpnPackage, lockdown)
        } catch (t: Throwable) {
            ModuleLog.append(ctx, "reapply failed: $t")
            false
        }
    }

    /**
     * 接管一条已经建立、但不是模块拉起的隧道。
     *
     * 客户端自己恢复连接时（FlClash 改包版进程一起来就连、v2rayNG 开着「自动连接」），
     * 系统里隧道是通的，模块的 `vpn_autoswitch_active` 却还是 0。后果有两个：
     * 看门狗每 5 秒判一次「没接管」（日志里那一长串 reconcile），关闭时还会
     * `disable skipped: not in takeover state`，`always_on_vpn_app` 留在原地，
     * 停完 service 又被系统按常驻设置拉回来。
     *
     * 只补标记和原始设置，**不动 always-on**：这条隧道不是我们写设置建立的，
     * 改设置反而会把它打断。
     *
     * @return 这次是否真的补了标记（已经接管过返回 false）
     */
    fun adopt(ctx: Context): Boolean {
        val cr = ctx.contentResolver
        if (isActive(cr)) return false
        return try {
            Settings.Secure.putString(
                cr, KEY_ORIGINAL_APP,
                Settings.Secure.getString(cr, KEY_ALWAYS_ON_APP)
            )
            Settings.Secure.putInt(
                cr, KEY_ORIGINAL_LOCKDOWN,
                Settings.Secure.getInt(cr, KEY_ALWAYS_ON_LOCKDOWN, 0)
            )
            Settings.Secure.putInt(cr, KEY_ACTIVE, 1)
            refreshTile(ctx)
            ModuleLog.append(
                ctx,
                "takeover adopted an existing tunnel, original always_on=" +
                    "${Settings.Secure.getString(cr, KEY_ORIGINAL_APP)}"
            )
            true
        } catch (t: Throwable) {
            ModuleLog.append(ctx, "takeover adopt failed: $t")
            false
        }
    }

    /**
     * 打开 VPN：把常驻 VPN 应用设为 [vpnPackage]。
     * @return 是否成功
     */
    fun enable(ctx: Context, vpnPackage: String, lockdown: Boolean): Boolean {
        if (vpnPackage.isEmpty()) return false
        val cr = ctx.contentResolver
        return try {
            if (!isActive(cr)) {
                // 第一次接管：记录用户原本的常驻 VPN 配置
                Settings.Secure.putString(
                    cr, KEY_ORIGINAL_APP,
                    Settings.Secure.getString(cr, KEY_ALWAYS_ON_APP)
                )
                Settings.Secure.putInt(
                    cr, KEY_ORIGINAL_LOCKDOWN,
                    Settings.Secure.getInt(cr, KEY_ALWAYS_ON_LOCKDOWN, 0)
                )
                Settings.Secure.putInt(cr, KEY_ACTIVE, 1)
                refreshTile(ctx)
                ModuleLog.append(
                    ctx,
                    "takeover start, original always_on=${Settings.Secure.getString(cr, KEY_ORIGINAL_APP)}"
                )
            }

            val ok = applyAlwaysOn(ctx, vpnPackage, lockdown)
            ModuleLog.append(ctx, "enable -> $vpnPackage (lockdown=$lockdown) ok=$ok")
            ok
        } catch (t: Throwable) {
            ModuleLog.append(ctx, "enable failed: $t")
            false
        }
    }

    /**
     * 关闭 VPN：清空常驻 VPN 设置（或恢复用户原有配置）。
     * @param vpnPackage 当前配置的 VPN 应用，用于判断「恢复原值」是否等于自己
     * @return 是否执行了关闭动作
     */
    fun disable(ctx: Context, restoreOriginal: Boolean, vpnPackage: String): Boolean {
        val cr = ctx.contentResolver
        return try {
            if (!isActive(cr)) {
                // 没接管就没接管：调用方紧接着会写一行「off requested」，
                // 这里再记一遍只是噪音。只有设置还残留指着当前客户端，才是真没清干净。
                val residual = Settings.Secure.getString(cr, KEY_ALWAYS_ON_APP)
                if (residual == vpnPackage) {
                    ModuleLog.append(
                        ctx,
                        "disable skipped: not adopted, but always_on still points to $vpnPackage",
                    )
                }
                return false
            }

            // 先解除 lockdown，避免清空 VPN 时把网络也锁死
            Settings.Secure.putInt(cr, KEY_ALWAYS_ON_LOCKDOWN, 0)

            val original = Settings.Secure.getString(cr, KEY_ORIGINAL_APP)
            // 原本的常驻 VPN 就是同一个应用时，恢复等于没关，必须直接清空
            val canRestore = restoreOriginal && !original.isNullOrEmpty() && original != vpnPackage
            if (canRestore) {
                applyAlwaysOn(ctx, original, Settings.Secure.getInt(cr, KEY_ORIGINAL_LOCKDOWN, 0) == 1)
                ModuleLog.append(ctx, "disable -> restore original $original")
            } else {
                clearAlwaysOn(ctx, "disable")
            }

            Settings.Secure.putInt(cr, KEY_ACTIVE, 0)
            refreshTile(ctx)
            ModuleLog.append(
                ctx,
                "disable done, always_on now=${Settings.Secure.getString(cr, KEY_ALWAYS_ON_APP)}"
            )
            true
        } catch (t: Throwable) {
            ModuleLog.append(ctx, "disable failed: $t")
            false
        }
    }

    /**
     * 不管模块是否还持有「接管标记」，只要 always_on_vpn_app 仍指向 [pkg] 就清掉。
     *
     * 外部控制模式下我们不写这个设置，但历史版本可能留下过；如果不清理，
     * 强制停止客户端后系统会立刻又把它 bind 起来，VPN 就「关不掉」了。
     */
    fun clearIfPointsTo(ctx: Context, pkg: String): Boolean {
        if (pkg.isEmpty()) return false
        val cr = ctx.contentResolver
        return try {
            val current = Settings.Secure.getString(cr, KEY_ALWAYS_ON_APP)
            if (current != pkg) {
                false
            } else {
                Settings.Secure.putInt(cr, KEY_ALWAYS_ON_LOCKDOWN, 0)
                applyAlwaysOn(ctx, null, false)
                if (Settings.Secure.getString(cr, KEY_ALWAYS_ON_APP) == pkg) {
                    // 个别 ROM 上 putString(null) 不生效，补一次 delete
                    cr.delete(Settings.Secure.getUriFor(KEY_ALWAYS_ON_APP), null, null)
                }
                Settings.Secure.putInt(cr, KEY_ACTIVE, 0)
                refreshTile(ctx)
                ModuleLog.append(ctx, "cleared stale always_on for $pkg")
                true
            }
        } catch (t: Throwable) {
            ModuleLog.append(ctx, "clear stale always_on failed: $t")
            false
        }
    }

    // ---------------------------------------------------------------- 内部实现

    /**
     * 清空「始终开启的 VPN」，并校验是否真的清掉了。
     * 直接写 null 在个别 ROM 上不会删除设置项，所以补一次 delete。
     */
    private fun clearAlwaysOn(ctx: Context, reason: String): Boolean {
        val cr = ctx.contentResolver
        try {
            val methodOk = applyAlwaysOn(ctx, null, false)
            if (!methodOk) {
                Settings.Secure.putString(cr, KEY_ALWAYS_ON_APP, null)
            }
            val left = Settings.Secure.getString(cr, KEY_ALWAYS_ON_APP)
            if (!left.isNullOrEmpty()) {
                ModuleLog.append(ctx, "clear($reason): write null left '$left', try delete")
                try {
                    cr.delete(Settings.Secure.getUriFor(KEY_ALWAYS_ON_APP), null, null)
                } catch (t: Throwable) {
                    ModuleLog.append(ctx, "clear($reason): delete failed $t")
                }
            }
            val after = Settings.Secure.getString(cr, KEY_ALWAYS_ON_APP)
            ModuleLog.append(ctx, "clear($reason): always_on='${after.orEmpty()}'")
            return after.isNullOrEmpty()
        } catch (t: Throwable) {
            ModuleLog.append(ctx, "clear($reason) failed: $t")
            return false
        }
    }

    /**
     * 设置/清空始终开启的 VPN。
     * @param packageName null 表示清空（断开）
     */
    private fun applyAlwaysOn(ctx: Context, packageName: String?, lockdown: Boolean): Boolean {
        // 0) Android 11+ 的正主：VpnManager.setAlwaysOnVpnPackageForUser。
        //    ConnectivityManager 上那个同名方法从 API 30 起就不再是入口了，反射会
        //    一路失败落到「直接写 Settings.Secure」——那条路在新系统上只是把键写进去，
        //    VpnManagerService 不会真的去 bind，表现就是 enable 返回 true、VPN 却没连。
        run {
            try {
                val vm = ctx.getSystemService("vpn_management")
                if (vm != null) {
                    val method = vm.javaClass.getMethod(
                        "setAlwaysOnVpnPackageForUser",
                        Int::class.javaPrimitiveType,
                        String::class.java,
                        Boolean::class.javaPrimitiveType,
                        List::class.java
                    )
                    val result = method.invoke(
                        vm, currentUserId(), packageName, lockdown, emptyList<String>()
                    )
                    if (result is Boolean && result) return true
                    XposedBridge.log("[$TAG] VpnManager.setAlwaysOnVpnPackageForUser returned $result")
                }
            } catch (t: Throwable) {
                XposedBridge.log("[$TAG] VpnManager api unavailable: $t")
            }
        }

        // 1) 旧系统：和「设置 → VPN → 始终开启的 VPN」完全相同的调用
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE)
            val method = cm.javaClass.getMethod(
                "setAlwaysOnVpnPackageForUser",
                Int::class.javaPrimitiveType,
                String::class.java,
                Boolean::class.javaPrimitiveType,
                List::class.java
            )
            val result = method.invoke(
                cm, currentUserId(), packageName, lockdown, emptyList<String>()
            )
            if (result is Boolean && result) return true
            XposedBridge.log("[$TAG] setAlwaysOnVpnPackageForUser returned $result")
        } catch (t: Throwable) {
            XposedBridge.log("[$TAG] system api unavailable, fallback to settings: $t")
        }

        // 2) 退化方案：直接写 Settings.Secure，Vpn 里的 ContentObserver 会响应
        return try {
            val cr = ctx.contentResolver
            if (packageName == null) {
                Settings.Secure.putString(cr, KEY_ALWAYS_ON_APP, null)
            } else {
                Settings.Secure.putString(cr, KEY_ALWAYS_ON_APP, packageName)
            }
            Settings.Secure.putInt(cr, KEY_ALWAYS_ON_LOCKDOWN, if (lockdown) 1 else 0)
            true
        } catch (t: Throwable) {
            XposedBridge.log("[$TAG] settings fallback failed: $t")
            false
        }
    }

    private fun currentUserId(): Int = try {
        val am = Class.forName("android.app.ActivityManager")
        am.getMethod("getCurrentUser").invoke(null) as? Int ?: 0
    } catch (t: Throwable) {
        0
    }
}
