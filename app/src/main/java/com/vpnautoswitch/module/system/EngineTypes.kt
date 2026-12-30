package com.vpnautoswitch.module.system


/**
 * 引擎在异步链路之间传递的小型数据对象。
 *
 * 从 [Engine] 里拆出来单独放：它们只是值，不依赖引擎状态，也不该让 Engine.kt 继续变长。
 */

/** 主链结束后接力的守卫请求 */
internal data class GuardRequest(
    val vpnPackage: String,
    val generation: Int,
    val tookOwnership: Boolean,
    val wasActive: Boolean,
    val wasUserOff: Boolean,
)

/** 主链与守卫都收尾后再预热客户端的请求 */
internal data class PrewarmRequest(
    val vpnPackage: String,
    /** 最早动手的时刻：给客户端一点时间把隧道拆干净 */
    val notBefore: Long,
)

/** 初始化未完成时按顺序缓存的事件 */
internal sealed interface PendingEvent {
    data class Foreground(val packageName: String) : PendingEvent
    data class Died(val packageName: String, val detail: String? = null) : PendingEvent
    data class TaskRemoved(val packageName: String) : PendingEvent
}
