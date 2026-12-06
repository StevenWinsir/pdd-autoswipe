package com.pddhelper.autoswipe.vision

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 第 12 轮测试工具：在内存里"画"灰度截图（抗锯齿线段、填充矩形/圆、伪文字），模拟缩小后的截图（宽 360，屏宽 1080 → scale 3）。
 * 不依赖 Android，JVM 直接跑。
 */
class Canvas(val w: Int = 360, val h: Int = 800, bg: Int = 60) {
    val px = IntArray(w * h) { bg }

    fun image(scale: Double = 3.0) = GrayImage(w, h, px.copyOf(), scale)

    fun rect(l: Int, t: Int, r: Int, b: Int, v: Int) {
        for (y in max(0, t) until min(h, b)) for (x in max(0, l) until min(w, r)) px[y * w + x] = v
    }

    /** 以覆盖率混合的抗锯齿粗线段。 */
    fun line(x0: Double, y0: Double, x1: Double, y1: Double, thick: Double, v: Int) {
        val minX = (min(x0, x1) - thick).toInt().coerceAtLeast(0)
        val maxX = (max(x0, x1) + thick).toInt().coerceAtMost(w - 1)
        val minY = (min(y0, y1) - thick).toInt().coerceAtLeast(0)
        val maxY = (max(y0, y1) + thick).toInt().coerceAtMost(h - 1)
        val dx = x1 - x0
        val dy = y1 - y0
        val len2 = dx * dx + dy * dy
        for (y in minY..maxY) for (x in minX..maxX) {
            val px0 = x + 0.5
            val py0 = y + 0.5
            val t = (((px0 - x0) * dx + (py0 - y0) * dy) / len2).coerceIn(0.0, 1.0)
            val d = hypot(px0 - (x0 + t * dx), py0 - (y0 + t * dy))
            val cover = (thick / 2 + 0.5 - d).coerceIn(0.0, 1.0)
            if (cover > 0) blend(x, y, v, cover)
        }
    }

    fun ring(cx: Double, cy: Double, r: Double, thick: Double, v: Int) {
        for (y in (cy - r - thick).toInt()..(cy + r + thick).toInt()) for (x in (cx - r - thick).toInt()..(cx + r + thick).toInt()) {
            if (x !in 0 until w || y !in 0 until h) continue
            val d = abs(hypot(x + 0.5 - cx, y + 0.5 - cy) - r)
            val cover = (thick / 2 + 0.5 - d).coerceIn(0.0, 1.0)
            if (cover > 0) blend(x, y, v, cover)
        }
    }

    /** "×"：中心 (cx, cy)、边长 size 的两条对角线。 */
    fun cross(cx: Double, cy: Double, size: Double, thick: Double, v: Int) {
        val r = size / 2
        line(cx - r, cy - r, cx + r, cy + r, thick, v)
        line(cx + r, cy - r, cx - r, cy + r, thick, v)
    }

    /** 一行伪文字：每个"字"是一个带交叉笔画的方块（形似"文""义"），字间距很小。 */
    fun fakeText(x: Int, y: Int, chars: Int, size: Int, v: Int) {
        for (i in 0 until chars) {
            val cx = x + i * (size * 1.1) + size / 2.0
            val cy = y + size / 2.0
            cross(cx, cy, size * 0.8, 1.6, v)
            line(cx - size * 0.4, cy - size * 0.35, cx + size * 0.4, cy - size * 0.35, 1.4, v)
            line(cx, cy - size * 0.5, cx, cy - size * 0.2, 1.4, v)
        }
    }

    private fun blend(x: Int, y: Int, v: Int, a: Double) {
        val i = y * w + x
        px[i] = (px[i] * (1 - a) + v * a).toInt()
    }
}
