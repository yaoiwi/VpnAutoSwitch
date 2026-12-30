package com.vpnautoswitch.module.ui


/**
 * 撤销移除的合并规则。
 *
 * 撤销窗口只有几秒，用户可能在窗口里连着移除好几批（甚至一批来自「目标应用」、
 * 一批来自「打开时关闭」）。早期实现每次移除都覆盖上一条，先移除的那批就永远撤不回来。
 * 这里把「被移除的包」记成 包 -> 原属列表 的映射：同一次窗口里的所有移除都并进去，
 * 点一次撤销就按各自原来的列表全部放回。
 */
object UndoPolicy {

    /** 把新移除的包并入已有记录；value 为 true 表示原来在「目标应用」列表 */
    fun merge(
        existing: Map<String, Boolean>?,
        removed: Set<String>,
        fromTargets: Boolean,
    ): Map<String, Boolean> {
        if (removed.isEmpty()) return existing ?: emptyMap()
        val merged = LinkedHashMap<String, Boolean>()
        if (existing != null) merged.putAll(existing)
        removed.forEach { merged[it] = fromTargets }
        return merged
    }

    /**
     * 撤销条文案：窗口里只移除了一项时显示应用名，多项时显示数量。
     * [singleLabel] 是本次移除调用方给的名字（单个应用名，或批量时的「N 个应用」）。
     */
    fun label(merged: Map<String, Boolean>, singleLabel: String): String =
        if (merged.size <= 1) singleLabel else Lf("%s 个应用", merged.size)
}
