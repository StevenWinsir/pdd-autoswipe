package com.pddhelper.autoswipe.engine.gesture

import kotlin.math.sqrt

/** 起点散点的统计（占区域宽/高的百分比），测试页用来判断"团状分布而非规则网格"。 */
data class ScatterSummary(
    val count: Int,
    val meanXPct: Double,
    val meanYPct: Double,
    val sdXPct: Double,
    val sdYPct: Double,
    /** 去重后的"不同位置数"（按 1% 网格量化），越接近 count 说明越不重复。 */
    val distinctCells: Int,
)

object ScatterStats {
    fun summarize(points: List<Pt>, area: ScreenArea): ScatterSummary? {
        if (points.isEmpty()) return null
        val xs = points.map { (it.x - area.left) / area.width * 100.0 }
        val ys = points.map { (it.y - area.top) / area.height * 100.0 }
        fun mean(v: List<Double>) = v.average()
        fun sd(v: List<Double>): Double {
            val m = mean(v)
            return sqrt(v.sumOf { (it - m) * (it - m) } / v.size)
        }
        val cells = xs.zip(ys).map { (x, y) -> x.toInt() to y.toInt() }.toSet().size
        return ScatterSummary(points.size, mean(xs), mean(ys), sd(xs), sd(ys), cells)
    }
}
