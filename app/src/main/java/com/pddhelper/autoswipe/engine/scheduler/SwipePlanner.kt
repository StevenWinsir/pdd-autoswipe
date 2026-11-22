package com.pddhelper.autoswipe.engine.scheduler

import com.pddhelper.autoswipe.engine.gesture.DoubleRange
import com.pddhelper.autoswipe.engine.gesture.ExclusionZoneProvider
import com.pddhelper.autoswipe.engine.gesture.GestureGenerator
import com.pddhelper.autoswipe.engine.gesture.GestureParams
import com.pddhelper.autoswipe.engine.gesture.GestureParamsValidator
import com.pddhelper.autoswipe.engine.gesture.ScreenArea
import com.pddhelper.autoswipe.engine.gesture.SwipePlan

enum class SwipeKind {
    /** 正常上滑，切到下一个视频。 */
    NEXT,

    /** 回看：下滑回到上一个视频。 */
    BACK,

    /** 故意滑得过短（低于翻页阈值）被弹回。 */
    SHORT,
}

/** 把"滑动种类"翻译成具体的 [SwipePlan]（纯逻辑）。无法生成时返回 null，调用方应暂停。 */
class SwipePlanner(
    private val generator: GestureGenerator,
    gestureParams: GestureParams,
    shortDistance: DoubleRange,
    private val zones: ExclusionZoneProvider = ExclusionZoneProvider.NONE,
) {
    @Volatile
    private var gestureParams: GestureParams = gestureParams

    @Volatile
    private var shortDistance: DoubleRange = shortDistance

    /** 运行中切换方案：下一次 [plan] 起按新参数。 */
    fun update(gestureParams: GestureParams, shortDistance: DoubleRange) {
        this.gestureParams = gestureParams
        this.shortDistance = shortDistance
    }

    fun plan(kind: SwipeKind, area: ScreenArea): SwipePlan? {
        if (area.isLandscape) return null
        val params = when (kind) {
            SwipeKind.NEXT, SwipeKind.BACK -> gestureParams
            SwipeKind.SHORT -> shortParams(gestureParams, shortDistance)
        }
        if (GestureParamsValidator.validate(params).isNotEmpty()) return null
        val plan = generator.generate(params, area, zones.zones()) ?: return null
        return if (kind == SwipeKind.BACK) plan.reversed() else plan
    }

    companion object {
        /**
         * 构造短滑参数：起点 Y 收窄到基础范围中心 ±1%，终点 Y 的范围保证
         * 垂直距离落在 [dist.min, dist.max]（生成器保证下限，上限由这里的终点范围保证）。
         * 横向偏移缩小到 30%，避免斜向位移把总距离撑过翻页阈值。
         */
        fun shortParams(base: GestureParams, dist: DoubleRange): GestureParams {
            val m = base.startY.mid
            val w = minOf(1.0, (dist.max - dist.min) / 2)
            val startY = DoubleRange(m - w, m + w)
            val endY = DoubleRange(startY.max - dist.max, startY.min - dist.min)
            return base.copy(
                startY = startY,
                endY = endY,
                minDistance = dist.min,
                lateralOffset = DoubleRange(base.lateralOffset.min * 0.3, base.lateralOffset.max * 0.3),
            )
        }
    }
}
