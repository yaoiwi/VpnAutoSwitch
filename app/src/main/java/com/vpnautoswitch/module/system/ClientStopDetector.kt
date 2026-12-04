package com.vpnautoswitch.module.system

import android.os.SystemClock

/**
 * 「VPN 客户端自己停掉 VpnService」的信号。
 *
 * 用户从 v2rayNG 的控制中心磁贴（或客户端界面）点断开时，客户端会主动 stop
 * 自己的 VpnService，隧道随之掉下来。但下拉控制中心不会改变前台 Activity，
 * 模块只看 lastForeground 会以为目标应用还在用、这次掉落是「客户端断流」，
 * 于是又把它重连回来——用户刚点完断开，却看到「VPN 已开启」的 toast。
 *
 * 这里只在 system_server 的 Binder 线程记一个时间戳，判定交给 EnginePolicy；
 * 只认一次，避免同一次断开影响后续几轮的掉落判定。
 */
internal object ClientStopDetector {
    /** 客户端主动停服务与隧道掉落之间的最大间隔；超过就不认作同一次操作 */
    const val STOP_SIGNAL_WINDOW_MS = 6_000L

    @Volatile
    private var pkg: String? = null

    @Volatile
    private var stoppedAt = 0L

    fun noteStop(pkg: String, now: Long = SystemClock.elapsedRealtime()) {
        if (pkg.isEmpty()) return
        synchronized(this) {
            this.pkg = pkg
            stoppedAt = now
        }
    }

    /**
     * 取走「[pkg] 最近被自己停过」这个信号，取走后即失效。
     * 原子地判断并清除，保证一次 stop 只影响一次掉落判定。
     */
    fun consumeRecent(pkg: String, now: Long, windowMs: Long = STOP_SIGNAL_WINDOW_MS): Boolean {
        if (pkg.isEmpty()) return false
        return synchronized(this) {
            val matched = this.pkg == pkg
            // 取走即清：即使这次已经过窗，留着也只会干扰下一次判定
            if (matched) {
                this.pkg = null
                val at = stoppedAt
                stoppedAt = 0L
                at > 0L && now - at in 0 until windowMs
            } else {
                false
            }
        }
    }
}
