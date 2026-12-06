package com.pddhelper.autoswipe.engine.gesture

import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.rules.SwipeDir

/**
 * 单次方向滑动（第 9 轮 `swipe` 动作，纯逻辑）：在可用区域中部沿 [SwipeDir] 滑过 distancePct% 的距离。
 * 起点在区域中心附近小幅随机，耗时 250～450 ms，与上滑一样分成"短-长-短"三段并避开悬浮窗禁区。
 * 只沿用 v1 已有的随机范围，不做任何"更像真人"的额外处理。
 */
class DirectionalSwipe(private val random: RandomSource) {
    fun plan(dir: SwipeDir, distancePct: Double, area: ScreenArea, zones: List<PixelRect> = emptyList()): SwipePlan? {
        if (distancePct <= 0.0 || distancePct > 90.0) return null
        repeat(MAX_TRIES) {
            val cx = random.uniform(45.0, 55.0)
            val cy = random.uniform(45.0, 55.0)
            val half = distancePct / 2
            val (sx, sy, ex, ey) = when (dir) {
                SwipeDir.UP -> listOf(cx, cy + half, cx, cy - half)
                SwipeDir.DOWN -> listOf(cx, cy - half, cx, cy + half)
                SwipeDir.LEFT -> listOf(cx + half, cy, cx - half, cy)
                SwipeDir.RIGHT -> listOf(cx - half, cy, cx + half, cy)
            }
            val start = Pt(area.x(sx.coerceIn(2.0, 98.0)), area.y(sy.coerceIn(2.0, 98.0)))
            val end = Pt(area.x(ex.coerceIn(2.0, 98.0)), area.y(ey.coerceIn(2.0, 98.0)))
            val total = random.uniformInt(MIN_MS, MAX_MS)
            val pts = (0..STEPS).map { i -> val t = i.toFloat() / STEPS; Pt(start.x + (end.x - start.x) * t, start.y + (end.y - start.y) * t) }
            if (zones.any { z -> pts.any { z.contains(it) } }) return@repeat
            val a = total / 5
            val b = total - 2 * a
            val segs = listOf(
                StrokeSegment(pts.subList(0, 3), a.coerceAtLeast(1)),
                StrokeSegment(pts.subList(2, STEPS - 1), b.coerceAtLeast(1)),
                StrokeSegment(pts.subList(STEPS - 2, STEPS + 1), a.coerceAtLeast(1)),
            )
            return SwipePlan(start, end, Pt((start.x + end.x) / 2, (start.y + end.y) / 2), segs.sumOf { it.durationMs }, segs)
        }
        return null
    }

    companion object {
        const val MIN_MS = 250
        const val MAX_MS = 450
        private const val STEPS = 10
        private const val MAX_TRIES = 12
    }
}
