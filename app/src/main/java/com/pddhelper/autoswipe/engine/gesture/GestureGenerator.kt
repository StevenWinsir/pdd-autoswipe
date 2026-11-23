package com.pddhelper.autoswipe.engine.gesture

import com.pddhelper.autoswipe.engine.random.RandomSource
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 手势参数生成器（2.1）：从 [GestureParams] 的百分比范围抽样出一次滑动的起点、终点、
 * 弯曲度、时长，换算为 [ScreenArea] 内的像素，并生成二次贝塞尔曲线 + 分段变速路径。
 *
 * 纯逻辑，无 Android 依赖；随机性全部来自 [RandomSource]。
 */
class GestureGenerator(private val random: RandomSource) {

    /**
     * @param zones 禁区（预留给悬浮窗）；路径任何一段与禁区相交则整体重抽。
     * @return 方案；若 [MAX_TRIES] 次都避不开禁区则返回 null（调用方应"暂停"而不是硬滑）。
     */
    fun generate(
        params: GestureParams,
        area: ScreenArea,
        zones: List<PixelRect> = emptyList(),
    ): SwipePlan? {
        require(GestureParamsValidator.validate(params).isEmpty()) { "参数未通过校验" }
        repeat(MAX_TRIES) {
            val plan = generateOnce(params, area)
            if (zones.none { z -> pathHits(plan, z) }) return plan
        }
        return null
    }

    private fun generateOnce(p: GestureParams, area: ScreenArea): SwipePlan {
        val left = p.handedness == Handedness.LEFT
        val sign = if (left) -1.0 else 1.0
        val lo = p.edgeMargin
        val hi = 100.0 - p.edgeMargin

        // —— 起点 X：右手偏右、左手镜像 ——
        val xr = if (left) DoubleRange(100.0 - p.startX.max, 100.0 - p.startX.min) else p.startX
        val xc = if (left) 100.0 - p.startXCenter else p.startXCenter
        val startXPct = random.truncatedNormal(xc, xr.span / 4, xr.min, xr.max)

        // —— 起点 Y 先限制在"能保证距离下限"的子区间，再抽终点 Y ——
        val sMin = maxOf(p.startY.min, p.endY.min + p.minDistance)
        val startYPct = random.truncatedNormal((sMin + p.startY.max) / 2, (p.startY.max - sMin) / 4, sMin, p.startY.max)
        val eMax = minOf(p.endY.max, startYPct - p.minDistance)
        val endYPct = random.truncatedNormal((p.endY.min + eMax) / 2, (eMax - p.endY.min) / 4, p.endY.min, eMax)

        // —— 横向偏移（左手取反）——
        val off = if (left) DoubleRange(-p.lateralOffset.max, -p.lateralOffset.min) else p.lateralOffset
        val offPct = random.truncatedNormal(off.mid, off.span / 4, off.min, off.max)
        val endXPct = (startXPct + offPct).coerceIn(lo, hi)

        val safe = area.safeRect(p.edgeMargin)
        val start = Pt(area.x(startXPct), area.y(startYPct)).clampTo(safe)
        val end = Pt(area.x(endXPct), area.y(endYPct)).clampTo(safe)

        // —— 控制点：弦的垂直方向偏移；右手向右凸，左手向左凸 ——
        val dx = end.x - start.x
        val dy = end.y - start.y
        val len = hypot(dx, dy).coerceAtLeast(1f)
        val bend = (random.uniform(p.curvature.min, p.curvature.max) / 100.0 * area.width * sign).toFloat()
        val control = Pt(
            (start.x + end.x) / 2 + (-dy / len) * bend,
            (start.y + end.y) / 2 + (dx / len) * bend,
        ).clampTo(safe)

        // —— 时长：与距离略相关，但带独立随机 ——
        val ref = 0.45 * area.height
        val distFactor = (hypot(dx, dy) / ref - 1.0).coerceIn(-1.0, 1.0)
        val center = (p.durationMs.mid + distFactor * p.durationMs.span * 0.1)
            .coerceIn(p.durationMs.min, p.durationMs.max)
        val total = random.truncatedNormal(center, p.durationMs.span / 5, p.durationMs.min, p.durationMs.max)

        return buildPlan(start, control, end, total, safe)
    }

    /**
     * 3～5 段连续描边；时间均分（带抖动），经 [ease] 映射到曲线参数 → 起步慢、随后加速并保持速度直到抬手。
     *
     * 注意：不能用 smoothstep 那种"两头慢"的曲线——抬手瞬间速度趋近 0 时，系统的速度跟踪器测得的甩动速度≈0，
     * 视频翻页控件（ViewPager/RecyclerView 吸附）不触发 fling，只会按位移判断：滑不到一半就弹回原页。
     * 真人上滑翻页是"带速度抬手"的甩动，所以抬手速度必须不低于平均速度。
     */
    private fun buildPlan(start: Pt, control: Pt, end: Pt, totalMs: Double, safe: PixelRect): SwipePlan {
        val n = random.uniformInt(MIN_SEGMENTS, MAX_SEGMENTS)
        val weights = DoubleArray(n) { 1.0 + random.uniform(-0.12, 0.12) }
        val sum = weights.sum()
        val cum = DoubleArray(n + 1)
        for (i in 0 until n) cum[i + 1] = cum[i] + weights[i] / sum
        cum[n] = 1.0

        val segments = ArrayList<StrokeSegment>(n)
        var usedMs = 0
        for (i in 0 until n) {
            val t0 = ease(cum[i])
            val t1 = ease(cum[i + 1])
            val pts = (0..POINTS_PER_SEGMENT).map { k ->
                bezier(start, control, end, t0 + (t1 - t0) * k / POINTS_PER_SEGMENT).clampTo(safe)
            }
            val ms = if (i == n - 1) (totalMs.roundToInt() - usedMs).coerceAtLeast(1)
            else (totalMs * (cum[i + 1] - cum[i])).roundToInt().coerceAtLeast(1)
            usedMs += ms
            segments += StrokeSegment(pts, ms)
        }
        return SwipePlan(start, end, control, usedMs, segments)
    }

    private fun pathHits(plan: SwipePlan, zone: PixelRect): Boolean {
        val pts = plan.allPoints
        return pts.zipWithNext().any { (a, b) -> zone.intersectsSegment(a, b) }
    }

    companion object {
        const val MAX_TRIES = 60
        const val MIN_SEGMENTS = 3
        const val MAX_SEGMENTS = 5
        const val POINTS_PER_SEGMENT = 4

        /** 加速段占总时间的比例；之后匀速到抬手。抬手速度 = 平均速度 / (1 - ACCEL/2)（0.45 时约 1.29 倍）。 */
        internal const val ACCEL_FRACTION = 0.45

        /** 时间进度 s∈[0,1] → 路径进度：速度先线性增至 1 再保持（速度曲线末端不为 0）。 */
        internal fun ease(s: Double): Double {
            val a = ACCEL_FRACTION
            val total = 1 - a / 2
            return if (s < a) s * s / (2 * a) / total else (a / 2 + (s - a)) / total
        }

        internal fun bezier(a: Pt, c: Pt, b: Pt, t: Double): Pt {
            val u = 1 - t
            return Pt(
                (u * u * a.x + 2 * u * t * c.x + t * t * b.x).toFloat(),
                (u * u * a.y + 2 * u * t * c.y + t * t * b.y).toFloat(),
            )
        }

        private fun Pt.clampTo(r: PixelRect) = Pt(x.coerceIn(r.left, r.right), y.coerceIn(r.top, r.bottom))
    }
}
