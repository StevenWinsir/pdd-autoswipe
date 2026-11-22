package com.pddhelper.autoswipe.engine.scheduler

import com.pddhelper.autoswipe.engine.random.RandomSource
import kotlin.math.abs

/**
 * 停留时长抽样（2.2）：截断对数正态；若最近 3 次间隔差值都小于 0.5 s
 * （即最近 4 个停留彼此过于接近），下一次强制重抽，直到与上一次相差 ≥ 0.5 s。
 */
class DwellSampler(@Volatile var p: SchedulerParams, private val random: RandomSource) {
    private val recent = ArrayDeque<Long>() // 最近 4 个停留（毫秒）

    fun next(): Long {
        var d = draw()
        if (tooRegular()) {
            val last = recent.last()
            var tries = 0
            // 范围本身窄于 0.5 s 时不可能满足，重抽有上限，最终接受
            while (abs(d - last) < SIMILAR_MS && ++tries < MAX_REDRAW) d = draw()
        }
        recent.addLast(d)
        if (recent.size > WINDOW) recent.removeFirst()
        return d
    }

    private fun draw(): Long =
        (random.truncatedLogNormal(p.dwellMinS, p.dwellMeanS, p.dwellMaxS) * 1000.0).toLong().coerceAtLeast(1L)

    private fun tooRegular(): Boolean =
        recent.size == WINDOW && recent.zipWithNext().all { (a, b) -> abs(b - a) < SIMILAR_MS }

    companion object {
        const val SIMILAR_MS = 500L
        const val WINDOW = 4
        const val MAX_REDRAW = 100
    }
}
