package com.vpnautoswitch.module.system

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.widget.Toast
import com.vpnautoswitch.module.BuildConfig
import com.vpnautoswitch.module.Config
import com.vpnautoswitch.module.ModuleContract
import de.robv.android.xposed.XposedBridge

/**
 * 引擎用到的时间阈值、键名与常量。
 *
 * 从 [Engine] 里拆出来单独放：Engine.kt 只留真正会变化的运行时状态，
 * 这些不动的阈值集中在这里查起来更方便，文件也不会继续膨胀。
 */

internal const val TAG = "VpnAutoSwitch"
const val HEARTBEAT_KEY = "vpn_autoswitch_heartbeat"

/** 系统对 SSID 脱敏时返回的占位值（Android 13+ 无定位权限 / ROM 加固时常见） */

/** 当前加载进 system_server 的模块版本号，App 用它判断「是不是旧代码」 */
const val MODULE_VERSION_KEY = "vpn_autoswitch_module_version"

/** 当前 Wi-Fi 名称，写给 App 显示（App 自己没有定位权限，读不到 SSID） */
const val SSID_KEY = "vpn_autoswitch_ssid"

/**
 * SSID 的读取结果：`ok` / `off`（没连 Wi-Fi）/ `masked`（连着但系统不给名字）。
 *
 * 只有 [SSID_KEY] 是空字符串时，分不清「没连 Wi-Fi」和「读取被系统拦了」，
 * 而这两种情况的排查方向完全相反，所以单独记一份。
 */
const val SSID_STATE_KEY = "vpn_autoswitch_ssid_state"

/** App 通过这个 action 请求重启（受 signature 权限保护） */
/** App 请求清空运行日志（App 没有 WRITE_SECURE_SETTINGS，只能让 system_server 代删） */
const val ACTION_CLEAR_LOG = "com.vpnautoswitch.module.action.CLEAR_LOG"

/** App 请求导出完整日志：模块把内存里的那一份写进 [ModuleLog.FULL_KEY] */
const val ACTION_DUMP_LOG = "com.vpnautoswitch.module.action.DUMP_LOG"

internal const val RECONCILE_INTERVAL_MS = 5_000L

/**
 * 两组之间切换的最小间隔。
 *
 * 用户「返回桌面 → 点开另一个应用 → 又点回来」就能在十秒内触发三次切换，
 * 每次都要关掉重开客户端，比只用一组还慢。冷却期内保持当前这一组，
 * 等下一次心跳再决定——目标应用还开着的话，五秒后自然会切过去。
 */
internal const val SWITCH_COOLDOWN_MS = 10_000L

/**
 * 已经发起连接、隧道还没起来时的对账间隔。
 *
 * 原来固定 5 秒一拍：第一次尝试没连上，用户就要多等 5 秒才轮到第二次。
 * 连接窗口里改成 0.9 秒一拍，连上或拍数用尽后自动退回 [RECONCILE_INTERVAL_MS]。
 */
internal const val RECONCILE_CONNECTING_MS = 900L
internal const val RECONCILE_CONNECTING_TICKS = 8

/** 同一次启动会连着走几次 startActivity，同一个包在这个窗口内只提前探一次 */
internal const val PREWARM_DEDUPE_MS = 1_200L

/**
 * 目标应用冷启动的「前台尚未确立」宽限期。
 *
 * prewarm 在 startActivity 阶段就开了 VPN，但 aliveTargets 要等 foreground 回调才写入；
 * X（Twitter 包 com.twitter.android）这类启动慢、冷启动还会重建任务栈的应用，
 * 900ms 的看门狗首拍会先判「no target alive」把 VPN 关掉，foreground 到了又开，
 * 随后 task removed 又关（#30）。宽限期内只要进程还活着，就把「前台没确立」
 * 与「用户已经退出」区分开；进程真没了（点了立刻退）照常立刻收尾。
 *
 * 20 秒来自 #30 日志里最慢的一轮 prewarm 19:30:54 → foreground 19:31:08（14 秒），
 * 留 6 秒余量；真正的放行条件始终是「进程是否还活着」，不是干等满 20 秒。
 */
internal const val LAUNCH_GRACE_MS = 20_000L

/** 连接窗口 900ms 快拍时，环境状态（时段定时器 / 电量）的最小刷新间隔 */
internal const val ENV_REFRESH_MIN_MS = 2_500L

/** foreground 确立后的短稳定期：只够 absorb 冷启动重建任务栈那一两下的 task removed */
internal const val LAUNCH_STABLE_MS = 5_000L

/**
 * 实验性「退出后自动断开」的宽限期。
 *
 * 目标应用退到后台后先等这么久，期间切回前台就取消；10 秒够覆盖复制验证码、瞄一眼通知
 * 这类短暂离开，又不至于让真的离开了还长时间挂着 VPN。
 */
internal const val BACKGROUND_CLOSE_GRACE_MS = 10_000L

/** 首次重写常驻设置前的等待：给客户端一个建隧道的时间，又不至于等满 12 秒 */
internal const val REAPPLY_FIRST_MS = 4_000L

/** 关后守卫：窗口总长与最多重关次数 */
internal const val GUARD_WINDOW_MS = 8_000L
internal const val MAX_GUARD_ATTEMPTS = 2

/**
 * 守卫首拍的等待。
 *
 * 以前是 2.6 秒硬编码「猜」主链跑完，结果常常撞在主链点完磁贴、还在等生效的那一段，
 * 于是判定「又回来了」并开第二条链。现在守卫由主链结束时接力启动，首拍只需留一点余量。
 */
internal const val GUARD_FIRST_MS = 500L

/** 关闭链的兜底时长：超过这个时间还没释放 busy，就认为那条链已经哑了，守卫接管 */
internal const val CLOSE_CHAIN_MAX_MS = 15_000L

/** 锁屏计时的最大分钟数，防止配置被改坏后挂一个几小时的定时器 */
internal const val SCREEN_OFF_MAX_MINUTES = 120

/** 独立心跳：不依赖目标应用或看门狗，App 用它判断模块是否仍在运行 */
internal const val HEARTBEAT_ACTIVE_MS = 30_000L

/** 没有目标应用、也没有模块自己的会话时降频：少写一次就少唤醒一次设置观察者 */
internal const val HEARTBEAT_IDLE_MS = 60_000L

/** 版本号兜底重写的间隔（按心跳次数算）：设置被外部清掉时还能自己补回来 */
internal const val VERSION_REWRITE_TICKS = 20

/**
 * 心跳的最短写入间隔。
 *
 * 应用内换页、弹窗、从系统面板返回都会各来一次 activityResumed，
 * 每次写一遍心跳纯属浪费：SettingsProvider 每写一次就唤醒所有观察者。
 * App 的判活阈值是 90 秒，3 秒节流完全不影响判断。
 */
internal const val BEAT_MIN_INTERVAL_MS = 3_000L

/** 运行时快照内容没变时，最多每 5 秒重写一次 */
internal const val RUNTIME_REWRITE_MS = 5_000L

/**
 * 重写 always-on 设置会先清空再写回，等于让系统 unbind + rebind 一次 VpnService。
 * 客户端（尤其 Clash 系）建立隧道要好几秒，写得太频繁会一直打断它，
 * 表现就是「connected 永远 false，偶尔才成功」——所以这里给足冷却时间。
 *
 * 12 秒是按「写完只能干等」定的；现在每次启动之后都有 [EXTERNAL_INIT_GRACE_MS]
 * 的进程宽限挡着，重复打断已经由宽限负责，冷却再压 12 秒就只是白等。
 * 日志 03:11:40 → 03:11:53 那 13 秒空窗就是它。
 */
internal const val REAPPLY_GUARD_MS = 6_000L
internal const val REAPPLY_SLOW_MS = 60_000L
internal const val MAX_FAST_REAPPLY = 4
internal const val TILE_AFTER_REAPPLY = 1
internal const val TILE_COOLDOWN_MS = 12_000L
internal const val MAX_TILE_ATTEMPTS = 3

/**
 * 关闭链里两次点磁贴的最小间隔。
 *
 * 磁贴是切换：主关闭链点完还没生效，关后守卫又点一次，就会把刚断开的 VPN 重新打开。
 * 8 秒足够让第一次点击彻底生效，也够 2 秒的 tunnel 复查跑完。
 */
internal const val TILE_TOGGLE_GUARD_MS = 8_000L

/** 强停之后这段时间内不预热：客户端刚被杀掉，绑起来等于把「关掉」作废 */
internal const val PREWARM_AFTER_FORCE_STOP_MS = 10_000L

/** 关闭后至少等这么久再预热：给客户端留出拆隧道的时间 */
internal const val PREWARM_DELAY_MS = 1_500L

/**
 * 预热后复查间隔。
 *
 * 有的客户端在进程被唤醒时（onCreate / onBind）就把上次的连接恢复了，bind 一下等于替它
 * 又开了 VPN。这里要晚于 bind 的上限（[ExternalControl] 里 6 秒），
 * 否则隧道还没建起来就下结论。
 */
internal const val PREWARM_CHECK_MS = 7_000L

/**
 * 客户端不响应 always-on 时，改用它的外部控制入口（START_CLASH / STOP_CLASH）。
 *
 * 20 秒的来历是「给客户端留足建隧道的时间」，但这段时间现在由进程宽限
 * （[EXTERNAL_INIT_GRACE_MS]：进程活着就一直等、进程没了才重发）精确控制，
 * 冷却只需要防止无意义的重复请求。日志 03:11:53 → 03:12:08 → 03:12:23
 * 两次 15 秒的空等就是这么来的。
 */
internal const val EXTERNAL_COOLDOWN_MS = 8_000L
internal const val MAX_EXTERNAL_ATTEMPTS = 3

/**
 * 已经确认要用外部控制的客户端，两次动手之间的最短间隔。
 *
 * 以前是 6 秒，本意是「别把慢启动的客户端打断」——但这件事现在由
 * [EXTERNAL_INIT_GRACE_MS] 管：进程活着就一直等，进程没了才重发。
 * 冷却再压 6 秒就是重复保护，白白把重发往后推（日志里 15:14:41 冷却到点
 * 却因为宽限还在，又干等 4 秒）。3 秒足够防止抖动，也不和宽限打架。
 *
 * 这 3 秒同时是**唯一**的重发节奏。以前另有一个 1.8 秒的独立补发定时器，它比
 * 客户端进程本身的启动还早：`isProcessAlive` 那时必然读到「还没起来」，于是每次
 * 都判定「启动没生效」再补一刀。日志 02:00:37 → 02:00:39 → 02:00:43 六秒里发了
 * 三次启动，而 v2rayNG 每次 onStartCommand 都会把正在建的隧道推倒重建，
 * 表现就是「连上五秒又掉」。那条补发链已经删掉，重发只走这里。
 */
internal const val EXTERNAL_ONLY_GUARD_MS = 3_000L

/**
 * 外部控制模式下「别去打断正在建隧道」的宽限期。
 *
 * 看门狗在等隧道时每 900ms 一拍，冷却一到就会再发一次 startService；而客户端进程还活着
 * 说明上一次启动已被接受、隧道正在建，这一下再发启动，有的客户端会当成一次新连接、
 * 把正在建的那条推倒重来。所以要等。
 *
 * 但等多久不能凭感觉。日志里 v2rayNG 的所有成功案例都在 2 秒内建好
 * （15:12:58→15:13:00、15:14:52→15:14:54），而每次超过 10 秒没隧道的那一轮，
 * 等到 10 秒重发后反而 1~5 秒就通了——说明那一次启动根本没被客户端采纳。
 * 原来是 10 秒，等于每次失败都白等 8 秒，用户感知就是「划掉再打开要十几秒」。
 * 4 秒：给正常慢启动留 2 秒余量，又不让白等拖住重发。
 */
internal const val EXTERNAL_INIT_GRACE_MS = 4_000L

/** 同一个应用的 foreground 日志在这个窗口内最多记一条：应用内部换页会刷出一堆没信息量的行 */
internal const val FOREGROUND_LOG_MS = 30_000L

/**
 * 强停客户端之后，多久之内不许它被 bind / startService 拉起来。
 *
 * 覆盖两种情况：system_server 里的 Vpn 还挂着 ServiceConnection，以及客户端自己的
 * 前台服务被 START_STICKY 重启。窗口要比守卫的一次复查长（守卫首拍 0.5s、之后 2.4s），
 * 但明显短于用户「退出后又想用」的手速，中间被打断也算不清。
 */
internal const val CLIENT_START_GUARD_MS = 6_000L

/**
 * 强停前先调 `stopService` 让客户端自己断，等这么久看它断没断。
 *
 * 这个等待只是「给它一次体面退出的机会」，不能拖住关闭：被系统 bind 着的 VpnService
 * 光靠 stopService 是停不掉的（bind 连接还在，服务不会走 onDestroy），
 * 所以等满 900ms 也照样进强停。500ms 足够让响应快的客户端自己收工。
 */
internal const val STOP_SERVICE_WAIT_MS = 500L

/** 隧道状态的记忆时长：一拍看门狗里会连问好几次，超过这个时间才重新查 */
internal const val TRANSPORT_MEMO_MS = 400L

/**
 * 关闭前的去抖。
 *
 * 划掉任务、看门狗确认没有目标存活时，用户意图已经很明确，0.5 秒就够；
 * 进程死亡有可能是系统回收后立刻重启，多等一会儿免得来回抖。
 */
internal const val OFF_FAST_MS = 500L
internal const val OFF_SLOW_MS = 1_500L

/**
 * 「刚回到前台」的保护窗口：这段时间内收到该包的进程死亡，一律当成上一轮进程的
 * 残留回调，不关 VPN。
 *
 * 3 秒是按实测定的——真正的退出（划掉 / 按返回后进程被回收）不会在回到前台 3 秒内
 * 发生；而 AMS 清理残留记录恰好紧跟在 startProcessLocked 之后，也就是 launch 那一刻。
 */
internal const val DEATH_STALE_WINDOW_MS = 3_000L

/**
 * 同一个包的「残留死亡」日志，这么久之内只记一条。
 *
 * 一次切应用里 AMS 会连着回调好几次（多进程 + 上一轮 ProcessRecord），09:10:33 那次
 * com.android.vending 一口气打了 10 行、com.github.android 4 行，把紧随其后的
 * `reconcile: target process gone -> off` 全埋了。这些行内容只差 pid，留第一条就够。
 */
internal const val STALE_DEATH_LOG_MS = 1_000L

/**
 * 「任务被移除」被判定成残留之后，隔多久复查一次。
 *
 * 用户真的划掉应用时，桌面的 resume 事件一般紧跟着 removeTask 回调，
 * 这两秒足够它翻面；复查时它已经不在前台，就按正常退出处理。
 */
internal const val TASK_RECHECK_MS = 2_000L

/**
 * 「刚才那个 task removed 是我们自己造成的」的保护窗口。
 *
 * 没有外部控制入口的客户端（FlClash 改版）只能靠把界面拉到前台来触发它连接。
 * 界面一起来，正在用的目标应用就被挤到后台，系统紧接着回调 removeTask ——
 * 包名完全正确、也确实离开了前台，但用户根本没走。照单全收的结果就是
 * 「VPN 连上 1 秒就被自己关掉」（日志 02:50:48 启动 → 02:50:49 task removed → 02:50:50 vpn OFF）。
 *
 * 6 秒覆盖「界面冷启动 + 用户看清楚再切回去」，而真人在这段时间里划掉目标应用的概率可以忽略；
 * 真被误判也只是这一次不关，下次回到前台会重新拉起。
 */
internal const val UI_TASK_REMOVAL_GUARD_MS = 6_000L

/**
 * 刚连上就掉的补偿重试。
 *
 * 有的客户端先 establish 再因为「这次没连成」断开，隧道只活一秒左右。
 * 以前这被当成用户手动关闭，直接挂上 userOff，得退出应用再打开才会重连。
 * 现在自动补一次，最多 [MAX_FLAP_RETRIES] 次，且只等 [FLAP_RETRY_MS]。
 */
internal const val FLAP_RETRY_MS = 250L
internal const val MAX_FLAP_RETRIES = 2

/**
 * 客户端自己掉线（进程还活着、目标应用还在前台）时的自动恢复次数。
 *
 * 只救两次：真断了两次还没稳住，多半是网络本身有问题，继续拉只会变成
 * 「一直重连、一直掉」的耗电循环，还给用户一种模块在跟他抢控制权的感觉。
 */
internal const val MAX_CLIENT_DROP_RETRIES = 2

/**
 * 走界面兜底之前，先给静默启动几次机会。
 *
 * FlClash 这类客户端的 VpnService 一启就能连（03:28:40 → 03:28:44），
 * 界面根本不需要；而只能靠界面的客户端，静默每次都要白等一个初始化宽限。
 * 所以次数由 [ExternalControl.silentFails] 记的历史动态决定，这里是上限。
 */
internal const val SILENT_START_ATTEMPTS = 2

/**
 * [pendingExternalMode] 的有效期。
 *
 * 超过这个时间的启动请求不再用来解释「隧道怎么起来的」：45 秒是日志里见过的最慢
 * 一次（21:17:28→21:17:41 算快的，21:16 之前那轮 42.5 秒），再久就基本是
 * 「用户自己手动连的」或者「别的路径连上的」，记到刚才那次尝试头上只会记错。
 */
internal const val PENDING_MODE_TTL_MS = 45_000L

/**
 * 按固定的启动方式连了几轮都失败，就把它丢掉、换一条路。
 *
 * 固定值本来是为了「别每轮重新猜」，但客户端升级或者换了节点之后，这条路可能
 * 永远走不通。以前只会一直重试并写一条「去客户端适配测一次」的提示，用户不点
 * 就永远卡着。现在**一轮之内**试满三次还不通就当场换路：固定成 service 时，
 * 引擎根本不走外部控制入口，一直重试同一个注定失败的动作没有任何意义
 * （日志 21:34:25→21:34:33 三次 rejected 之后仍然停在原地）。
 * 丢掉固定不会丢信息——完整链路第一次试的仍是最可能的那个方式。
 */
internal const val PIN_DEMOTE_ROUNDS = 1

/**
 * 强制停止后隧道可能还要一会儿才消失：分批复查，仍连着就再停一次。
 *
 * 以前是 2s、4s、6s（乘 attempt），一次没关干净就要 10 秒以上，用户体感就是
 * 「退出应用后 VPN 还开着，下拉状态栏才看到它变灰」。现在强停后会拦住客户端自启
 * （见 [ClientStartGuard]），没有「刚杀完又被拉起来」的来回，复查就可以快：
 * 800 / 1200 / 1600ms 三次足够覆盖系统拆 transport 的时间。
 */
internal const val FORCE_STOP_RECHECK_MS = 800L
internal const val MAX_FORCE_STOP_ATTEMPTS = 3
internal const val FAILURE_HINT_AT = 5

/** 初始化重试期间最多缓存的事件数，防止异常 ROM 下无限增长 */
internal const val MAX_PENDING_EVENTS = 64

/**
 * 开机后等配置的耐心。
 *
 * 模块拿配置要查询 App 的 provider，而 App 进程可能起不来（刚装完没点开过、
 * 被 ROM 自启动管理拦住）。8 次 × 2 秒足够覆盖开机初期那段拥堵，
 * 拿到镜像也算成功，所以真正走完这 8 次的场景很少。
 */
internal const val CONFIG_WARMUP_ATTEMPTS = 8
internal const val CONFIG_WARMUP_INTERVAL_MS = 2_000L

/**
 * 设备还没解锁时，隔这么久再看一眼。
 *
 * 文件级加密（FBE）下，用户没解锁之前，App 里非 directBootAware 的组件根本起不来，
 * `startService` 会直接返回 null。日志里开机 49 秒那两次「同步服务起不来
 * （service=true, stopped=false, enabled=true）」就是撞在这上面——三种常见原因都排除了，
 * 剩下的只有「还没解锁」。这时每 2 秒重试纯属白撞，也不该在 16 秒后判定失败：
 * 用户往往过一会儿才解锁，解锁广播一到就能立刻接上。
 */
internal const val USER_LOCKED_RETRY_MS = 30_000L

/** 配置读不到时，这条提醒最多每 30 秒记一次（否则每次切换应用都刷一行） */
internal const val CONFIG_MISSING_LOG_MS = 30_000L

/**
 * 空闲时把心跳放慢一档。15 秒一次、每次写两个键，一天下来近万次设置写入，
 * 每次都会让 SettingsProvider 的观察者（系统设置、其他模块）跟着醒一次。
 */

/** 观察结果的有效期：超过十秒就是上一轮的事了，不能拿来解释现在这次失败 */
internal const val START_OUTCOME_TTL_MS = 10_000L
