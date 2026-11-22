package com.pddhelper.autoswipe.overlay

import com.pddhelper.autoswipe.data.OverlaySide
import com.pddhelper.autoswipe.engine.gesture.ExclusionZoneProvider
import com.pddhelper.autoswipe.engine.gesture.PixelRect
import com.pddhelper.autoswipe.state.RunState

/** 状态颜色（2.5）：绿运行、黄自动暂停、灰手动暂停、蓝休息、红异常；空闲/已停止用浅灰蓝以示"未运行"。 */
object OverlayColors {
    const val GREEN = 0xFF2E9E4F.toInt()
    const val YELLOW = 0xFFF5B400.toInt()
    const val GREY = 0xFF8A8A8A.toInt()
    const val BLUE = 0xFF2F7DE1.toInt()
    const val RED = 0xFFD32F2F.toInt()
    const val IDLE = 0xFFB0BEC5.toInt()

    fun forState(s: RunState): Int = when (s) {
        RunState.Running -> GREEN
        is RunState.AutoPaused -> YELLOW
        RunState.ManualPaused -> GREY
        RunState.Resting -> BLUE
        is RunState.Error -> RED
        RunState.Idle, RunState.Stopped -> IDLE
    }
}

/** 悬浮球几何：松手吸附左右边缘、位置按（边, 纵向比例）记忆，旋转屏幕后仍然合理。纯函数。 */
object OverlayGeometry {
    data class Placement(val side: OverlaySide, val yFraction: Float)

    /** 拖动结束：由球左上角位置和球尺寸算出吸附边与纵向比例。 */
    fun snap(left: Float, top: Float, size: Float, screenW: Float, screenH: Float): Placement {
        val centerX = left + size / 2f
        val side = if (centerX < screenW / 2f) OverlaySide.LEFT else OverlaySide.RIGHT
        return Placement(side, yFractionOf(top, size, screenH))
    }

    fun yFractionOf(top: Float, size: Float, screenH: Float): Float {
        val room = (screenH - size).coerceAtLeast(1f)
        return (top / room).coerceIn(0f, 1f)
    }

    fun topOf(yFraction: Float, size: Float, screenH: Float): Float =
        yFraction.coerceIn(0f, 1f) * (screenH - size).coerceAtLeast(0f)

    /** 窗口左边缘：贴左边为 0，贴右边为 screenW - 窗口宽。 */
    fun leftOf(side: OverlaySide, windowWidth: Float, screenW: Float): Float =
        if (side == OverlaySide.LEFT) 0f else (screenW - windowWidth).coerceAtLeast(0f)
}

/**
 * 悬浮窗禁区（2.5）：由悬浮窗在布局变化时更新当前占用矩形（屏幕坐标），手势生成时读取。
 * 在原矩形外再加 [PADDING_PX] 的余量，避免手指擦着悬浮窗边缘。
 */
object OverlayZones : ExclusionZoneProvider {
    const val PADDING_PX = 24f

    @Volatile
    private var rect: PixelRect? = null

    fun update(r: PixelRect?) { rect = r?.inflate(PADDING_PX) }

    override fun zones(): List<PixelRect> = rect?.let { listOf(it) } ?: emptyList()
}
