package com.pddhelper.autoswipe.engine.gesture

/** 闭区间 [min, max]。 */
data class DoubleRange(val min: Double, val max: Double) {
    val mid get() = (min + max) / 2
    val span get() = max - min
}

enum class Handedness { RIGHT, LEFT }

/**
 * 手势参数（1.5）。所有位置均为百分比（0..100）：X 相对可用区域宽度，Y 相对高度。
 * 数值按"右手"定义；左手时生成器会自动镜像（X 中心、横向偏移、弯曲方向）。
 */
data class GestureParams(
    val startX: DoubleRange = DoubleRange(35.0, 65.0),
    /** 起点 X 的分布中心（右手偏 55%；左手镜像为 45%）。 */
    val startXCenter: Double = 55.0,
    val startY: DoubleRange = DoubleRange(65.0, 80.0),
    val endY: DoubleRange = DoubleRange(20.0, 35.0),
    /** 起终点最小垂直距离，占可用区域高度百分比。 */
    val minDistance: Double = 35.0,
    /** 终点相对起点的水平偏移，占可用区域宽度百分比（右手：负=偏左，正=偏右）。 */
    val lateralOffset: DoubleRange = DoubleRange(-6.0, 10.0),
    /** 贝塞尔控制点偏移量，占可用区域宽度百分比。 */
    val curvature: DoubleRange = DoubleRange(0.0, 8.0),
    val durationMs: DoubleRange = DoubleRange(180.0, 550.0),
    val handedness: Handedness = Handedness.RIGHT,
    /** 所有点距离可用区域边缘的最小百分比（2.1 边界保护）。 */
    val edgeMargin: Double = 5.0,
)

/** 校验错误：[field] 指明哪一项错了，供设置页高亮（第 5 轮）。 */
data class ParamError(val field: String, val message: String)

object GestureParamsValidator {
    /** @return 错误列表，空表示通过。 */
    fun validate(p: GestureParams): List<ParamError> {
        val errors = mutableListOf<ParamError>()
        val lo = p.edgeMargin
        val hi = 100.0 - p.edgeMargin

        if (p.edgeMargin !in 0.0..20.0) errors += ParamError("edgeMargin", "边缘留白需在 0%～20% 之间")

        fun range(field: String, name: String, r: DoubleRange, bound: ClosedFloatingPointRange<Double>) {
            if (r.min > r.max) errors += ParamError(field, "$name：最小值不能大于最大值")
            else if (r.min !in bound || r.max !in bound) {
                errors += ParamError(field, "$name：需在 ${bound.start}～${bound.endInclusive} 之间（已含边缘留白）")
            }
        }
        range("startX", "起点 X", p.startX, lo..hi)
        range("startY", "起点 Y", p.startY, lo..hi)
        range("endY", "终点 Y", p.endY, lo..hi)
        range("lateralOffset", "横向偏移", p.lateralOffset, -50.0..50.0)
        range("curvature", "曲线弯曲度", p.curvature, 0.0..30.0)

        if (p.durationMs.min > p.durationMs.max) errors += ParamError("durationMs", "滑动时长：最小值不能大于最大值")
        else if (p.durationMs.min < 50.0 || p.durationMs.max > 3000.0) {
            errors += ParamError("durationMs", "滑动时长需在 50～3000 ms 之间")
        }

        if (p.startXCenter !in p.startX.min..p.startX.max && p.startX.min <= p.startX.max) {
            errors += ParamError("startXCenter", "起点 X 中心必须落在起点 X 范围内")
        }

        if (p.minDistance <= 0.0 || p.minDistance > 100.0 - 2 * p.edgeMargin) {
            errors += ParamError("minDistance", "最小滑动距离不合法")
        } else if (errors.none { it.field in setOf("startY", "endY") } &&
            p.startY.max - p.endY.min < p.minDistance
        ) {
            // 滑动距离过短的组合直接拒绝：连最远的一对点也达不到下限
            errors += ParamError("minDistance", "起点 Y 与终点 Y 的最大可能距离不足 ${p.minDistance}% 屏高，滑动距离过短")
        }
        // 起点必须在终点下方，否则不是"上滑"
        if (errors.none { it.field in setOf("startY", "endY") } && p.startY.max <= p.endY.min) {
            errors += ParamError("startY", "起点必须在终点下方（上滑）")
        }
        return errors
    }
}
