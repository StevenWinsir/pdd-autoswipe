package com.pddhelper.autoswipe.engine.gesture

/** 整数矩形（纯数据，便于不依赖 Android 测试）。 */
data class IntBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val isEmpty get() = width <= 0 || height <= 0

    fun intersect(o: IntBox) = IntBox(maxOf(left, o.left), maxOf(top, o.top), minOf(right, o.right), minOf(bottom, o.bottom))
}

/**
 * 选手势可用区域：以"活动应用窗口"为准，但页面切换瞬间/弹出子窗口时，活动窗口可能是个很小的弹窗窗口
 * （或暂时取不到），照它算会得到"无法生成手势"。守卫此前已确认前台是目标应用且竖屏，
 * 所以活动窗口明显小于可用显示区域（任一边不足 [MIN_RATIO]）时，退回整个可用显示区域。
 * 分屏时窗口约占一半且仍 ≥ MIN_RATIO 的那条边……分屏窗口高或宽至少一边接近全屏，因此不会被误退回的是合理窗口；
 * 极端分屏下可能退回整屏，属已知取舍。
 */
object AreaChooser {
    const val MIN_RATIO = 0.6

    fun choose(usable: IntBox, activeApp: IntBox?): IntBox? {
        if (usable.isEmpty) return null
        if (activeApp == null || activeApp.isEmpty) return usable
        val r = activeApp.intersect(usable)
        if (r.isEmpty) return usable
        val tooSmall = r.width < usable.width * MIN_RATIO || r.height < usable.height * MIN_RATIO
        return if (tooSmall) usable else r
    }
}
