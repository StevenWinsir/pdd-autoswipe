package com.pddhelper.autoswipe.engine.gesture

/** 屏幕坐标点（像素，显示器坐标系——手势分发使用的坐标系）。 */
data class Pt(val x: Float, val y: Float)

/** 像素矩形，left/top 含，right/bottom 含（用于禁区碰撞判断）。 */
data class PixelRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    init {
        require(left <= right && top <= bottom) { "非法矩形: $this" }
    }

    fun contains(p: Pt) = p.x in left..right && p.y in top..bottom

    fun inflate(d: Float) = PixelRect(left - d, top - d, right + d, bottom + d)

    /** 线段 a→b 是否与本矩形相交（Liang–Barsky）。 */
    fun intersectsSegment(a: Pt, b: Pt): Boolean {
        var t0 = 0f
        var t1 = 1f
        val dx = b.x - a.x
        val dy = b.y - a.y
        val p = floatArrayOf(-dx, dx, -dy, dy)
        val q = floatArrayOf(a.x - left, right - a.x, a.y - top, bottom - a.y)
        for (i in 0..3) {
            if (p[i] == 0f) {
                if (q[i] < 0f) return false
            } else {
                val r = q[i] / p[i]
                if (p[i] < 0f) {
                    if (r > t1) return false
                    if (r > t0) t0 = r
                } else {
                    if (r < t0) return false
                    if (r < t1) t1 = r
                }
            }
        }
        return true
    }
}

/**
 * 手势可用区域（2.1）：当前窗口可用区域，已扣除状态栏、导航栏、挖孔区；
 * 坐标是显示器坐标系，因此分屏、横屏下 left/top 可能不为 0。
 */
data class ScreenArea(val left: Float, val top: Float, val width: Float, val height: Float) {
    init {
        require(width > 0f && height > 0f) { "区域尺寸必须为正: $this" }
    }

    val right get() = left + width
    val bottom get() = top + height

    /** 百分比（0..100）→ 像素，X 方向。 */
    fun x(pct: Double): Float = left + (pct / 100.0 * width).toFloat()

    /** 百分比（0..100）→ 像素，Y 方向。 */
    fun y(pct: Double): Float = top + (pct / 100.0 * height).toFloat()

    /** 横屏（宽 > 高）：视频流基本只有竖屏，横屏时应暂停（2.1）。 */
    val isLandscape get() = width > height

    /** 按边缘留白百分比收缩得到的安全矩形。 */
    fun safeRect(marginPct: Double): PixelRect {
        val mx = (marginPct / 100.0 * width).toFloat()
        val my = (marginPct / 100.0 * height).toFloat()
        return PixelRect(left + mx, top + my, right - mx, bottom - my)
    }
}

/** 禁区提供者：第 5 轮由悬浮窗实现，返回悬浮窗当前所在的像素矩形（预留接口）。 */
fun interface ExclusionZoneProvider {
    fun zones(): List<PixelRect>

    companion object {
        val NONE = ExclusionZoneProvider { emptyList() }
    }
}
