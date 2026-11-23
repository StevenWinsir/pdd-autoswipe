package com.pddhelper.autoswipe.data

import com.pddhelper.autoswipe.engine.scheduler.SchedulerParams

/**
 * 自定义上滑间隔（主界面快捷设置）：开启后，用这里的最短/最长停留（秒）覆盖当前方案的停留设置，
 * 平均值取中点；方案里的概率、手势、会话节奏等不变。无效（最短>最长、超范围）时不生效并提示。
 */
data class DwellOverride(
    val enabled: Boolean = false,
    val minS: Double = 1.0,
    val maxS: Double = 3.0,
) {
    companion object {
        const val LOWEST_S = 0.3
        const val HIGHEST_S = 600.0

        /** @return null = 合法；否则为具体错误（界面直接展示）。 */
        fun validate(o: DwellOverride): String? = when {
            o.minS.isNaN() || o.maxS.isNaN() -> "请输入数字"
            o.minS < LOWEST_S -> "最短间隔不能小于 $LOWEST_S 秒"
            o.maxS > HIGHEST_S -> "最长间隔不能大于 ${HIGHEST_S.toInt()} 秒"
            o.minS > o.maxS -> "最短间隔不能大于最长间隔"
            else -> null
        }

        /** 把覆盖应用到调度参数；未开启或非法时原样返回。 */
        fun apply(p: SchedulerParams, o: DwellOverride): SchedulerParams =
            if (!o.enabled || validate(o) != null) p
            else p.copy(dwellMinS = o.minS, dwellMeanS = (o.minS + o.maxS) / 2.0, dwellMaxS = o.maxS)
    }
}
