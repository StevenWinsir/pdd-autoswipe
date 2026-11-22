package com.pddhelper.autoswipe.engine.gesture

/** 一段连续描边：折线点序列 + 该段耗时。段内按路径匀速，因此"短-长-长-短"的分段近似加速→匀速→减速。 */
data class StrokeSegment(val points: List<Pt>, val durationMs: Int) {
    init {
        require(points.size >= 2 && durationMs >= 1)
    }
}

/** 一次滑动的完整方案（纯数据，便于单元测试和调试日志）。 */
data class SwipePlan(
    val start: Pt,
    val end: Pt,
    /** 二次贝塞尔控制点。 */
    val control: Pt,
    val totalDurationMs: Int,
    val segments: List<StrokeSegment>,
) {
    /** 全部采样点（段与段之间的衔接点只算一次）。 */
    val allPoints: List<Pt>
        get() = segments.flatMapIndexed { i, s -> if (i == 0) s.points else s.points.drop(1) }

    /** 反向方案（起终点互换、段序与点序反转），用于"回看"的下滑。 */
    fun reversed(): SwipePlan = SwipePlan(
        start = end,
        end = start,
        control = control,
        totalDurationMs = totalDurationMs,
        segments = segments.asReversed().map { StrokeSegment(it.points.asReversed(), it.durationMs) },
    )
}
