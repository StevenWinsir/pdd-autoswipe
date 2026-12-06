package com.pddhelper.autoswipe.engine.gesture

import com.pddhelper.autoswipe.engine.random.RandomSource

/** 一次点按：落点（像素）+ 按下时长。 */
data class TapPlan(val at: Pt, val durationMs: Int) {
    /** 转成单段"滑动方案"（起点 = 终点），与上滑共用 `GestureDispatcher` 这一个互斥出口。 */
    fun toSwipePlan(): SwipePlan = SwipePlan(at, at, at, durationMs, listOf(StrokeSegment(listOf(at, at), durationMs)))
}

/**
 * 手势点按的生成（2.8 第 4、5 步，纯逻辑）：在给定区域内随机取点，避开悬浮窗禁区；按下 60～120 ms。
 * 取不到不在禁区里的点（区域整个被悬浮窗盖住）返回 null，调用方不点。
 */
class TapPlanner(private val random: RandomSource) {
    fun plan(left: Float, top: Float, right: Float, bottom: Float, zones: List<PixelRect>): TapPlan? {
        if (right < left || bottom < top) return null
        repeat(MAX_TRIES) {
            val p = Pt(
                if (right > left) random.uniform(left.toDouble(), right.toDouble()).toFloat() else left,
                if (bottom > top) random.uniform(top.toDouble(), bottom.toDouble()).toFloat() else top,
            )
            if (zones.none { it.contains(p) }) return TapPlan(p, random.uniformInt(MIN_MS, MAX_MS))
        }
        return null
    }

    companion object {
        const val MIN_MS = 60
        const val MAX_MS = 120
        private const val MAX_TRIES = 24
    }
}
