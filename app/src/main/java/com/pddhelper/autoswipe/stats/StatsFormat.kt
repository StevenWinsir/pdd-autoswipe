package com.pddhelper.autoswipe.stats

import com.pddhelper.autoswipe.state.AutoPauseReason

/** 统计页的纯文本格式化（便于单元测试）。 */
object StatsFormat {
    fun duration(ms: Long): String {
        val s = (ms.coerceAtLeast(0) / 1000)
        val h = s / 3600
        val m = s / 60 % 60
        val sec = s % 60
        return when {
            h > 0 -> "${h} 时 ${m} 分 ${sec} 秒"
            m > 0 -> "${m} 分 ${sec} 秒"
            else -> "${sec} 秒"
        }
    }

    data class Share(val reason: AutoPauseReason, val count: Int, val percent: Int)

    /** 自动暂停原因分布：按次数降序，百分比取整（合计可能差 1）。无暂停返回空列表。 */
    fun reasonShares(r: SessionRecord): List<Share> {
        val total = r.pauseReasons.values.sum()
        if (total == 0) return emptyList()
        return r.pauseReasons.entries
            .sortedWith(compareByDescending<Map.Entry<AutoPauseReason, Int>> { it.value }.thenBy { it.key.ordinal })
            .map { Share(it.key, it.value, Math.round(it.value * 100.0 / total).toInt()) }
    }
}
