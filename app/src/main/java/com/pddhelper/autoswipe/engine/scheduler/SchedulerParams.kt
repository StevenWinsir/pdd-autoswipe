package com.pddhelper.autoswipe.engine.scheduler

import com.pddhelper.autoswipe.engine.gesture.DoubleRange
import com.pddhelper.autoswipe.engine.gesture.ParamError

/**
 * 调度参数（1.5）。时间单位：停留类为秒，会话/休息/总上限为分钟，概率为百分比（0..100）。
 * 默认值取自交接书 1.5。
 */
data class SchedulerParams(
    /** 停留时长：最短 / 平均 / 最长（秒），截断对数正态。 */
    val dwellMinS: Double = 3.0,
    val dwellMeanS: Double = 9.0,
    val dwellMaxS: Double = 45.0,

    /** 偶发行为概率（%），同一轮至多触发一种；总和不超过 20%。 */
    val revisitProb: Double = 3.0,
    val longDwellProb: Double = 5.0,
    val shortSwipeProb: Double = 4.0,

    /** 长停留：停留时长直接在此区间内均匀取值（秒）。 */
    val longDwellS: DoubleRange = DoubleRange(30.0, 90.0),
    /** 回看：下滑后、再上滑前的短暂停留（秒）。 */
    val revisitPauseS: DoubleRange = DoubleRange(1.5, 4.0),
    /** 短滑补滑：被弹回后到补滑的间隔（秒），交接书 0.5～1.5 s。 */
    val shortRetryDelayS: DoubleRange = DoubleRange(0.5, 1.5),
    /**
     * 短滑的垂直距离（占可用区域高度 %）。必须低于拼多多的翻页阈值（交接书估计 15%～20%，
     * 需真机实测）；默认 8～13%，留出余量。
     */
    val shortSwipeDistance: DoubleRange = DoubleRange(8.0, 13.0),

    /** 会话时长 / 休息时长（分钟），每次重新随机；总运行上限（分钟）。 */
    val sessionMin: DoubleRange = DoubleRange(15.0, 30.0),
    val restMin: DoubleRange = DoubleRange(2.0, 6.0),
    val totalLimitMin: Double = 120.0,

    /** 调试模式固定种子；null = 正式运行用随机种子（2.2）。 */
    val debugSeed: Long? = null,
) {
    val totalProb get() = revisitProb + longDwellProb + shortSwipeProb

    companion object {
        /** 交接书 R-14 / 验收"会话时长临时设为 2 分钟"：仅用于真机验证。 */
        fun quickTest(base: SchedulerParams = SchedulerParams()) = base.copy(
            sessionMin = DoubleRange(2.0, 2.0),
            restMin = DoubleRange(1.0, 1.0),
        )
    }
}

object SchedulerParamsValidator {
    /** 上限是为挡住明显的手误（例如把"分钟"填成"秒"），不是业务规则。 */
    fun validate(p: SchedulerParams): List<ParamError> {
        val e = mutableListOf<ParamError>()
        if (p.dwellMinS <= 0.0) e += ParamError("dwellMinS", "停留最短时长必须大于 0")
        if (p.dwellMinS > p.dwellMeanS || p.dwellMeanS > p.dwellMaxS) {
            e += ParamError("dwellMeanS", "停留时长需满足：最短 ≤ 平均 ≤ 最长")
        }
        for ((f, n, v) in listOf(
            Triple("revisitProb", "回看概率", p.revisitProb),
            Triple("longDwellProb", "长停留概率", p.longDwellProb),
            Triple("shortSwipeProb", "短滑补滑概率", p.shortSwipeProb),
        )) {
            if (v < 0.0 || v > 100.0) e += ParamError(f, "$n 需在 0%～100% 之间")
        }
        if (p.totalProb > 20.0) e += ParamError("totalProb", "偶发行为概率总和不能超过 20%（当前 ${p.totalProb}%）")

        fun range(f: String, n: String, r: DoubleRange, lo: Double, hi: Double) {
            if (r.min > r.max) e += ParamError(f, "$n：最小值不能大于最大值")
            else if (r.min < lo || r.max > hi) e += ParamError(f, "$n 需在 $lo～$hi 之间")
        }
        range("longDwellS", "长停留时长(秒)", p.longDwellS, 1.0, 600.0)
        range("revisitPauseS", "回看停留(秒)", p.revisitPauseS, 0.2, 60.0)
        range("shortRetryDelayS", "补滑间隔(秒)", p.shortRetryDelayS, 0.2, 10.0)
        range("shortSwipeDistance", "短滑距离(%)", p.shortSwipeDistance, 3.0, 19.0)
        range("sessionMin", "会话时长(分钟)", p.sessionMin, 0.5, 600.0)
        range("restMin", "休息时长(分钟)", p.restMin, 0.1, 600.0)
        if (p.totalLimitMin <= 0.0) e += ParamError("totalLimitMin", "总运行上限必须大于 0")
        return e
    }
}
