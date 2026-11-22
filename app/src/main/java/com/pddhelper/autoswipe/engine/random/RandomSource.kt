package com.pddhelper.autoswipe.engine.random

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 统一随机源（1.2 / 2.2）：所有随机性都从这里取，测试时传入固定种子即可复现。
 * 正式运行用 [RandomSource.create]（无种子）。
 */
class RandomSource(private val random: Random) {

    private data class MuKey(val min: Double, val mean: Double, val max: Double, val sigma: Double)

    /** 参数反推较贵（数值积分+二分），按参数缓存；调度器每次抽样的参数基本不变。 */
    private val muCache = HashMap<MuKey, Double>()

    /** [min, max) 均匀分布；min == max 时直接返回 min。 */
    fun uniform(min: Double, max: Double): Double {
        require(min <= max) { "min > max: $min > $max" }
        return if (min == max) min else min + random.nextDouble() * (max - min)
    }

    /** 区间内均匀整数 [min, max]。 */
    fun uniformInt(min: Int, max: Int): Int {
        require(min <= max) { "min > max: $min > $max" }
        return if (min == max) min else random.nextInt(min, max + 1)
    }

    /** 标准正态 N(0,1)（Box–Muller）。 */
    fun standardNormal(): Double {
        val u1 = 1.0 - random.nextDouble() // (0,1]，避免 ln(0)
        val u2 = random.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }

    /**
     * 截断正态：超出 [min, max] 的样本重新抽样（不是硬截断，避免边界值扎堆）。
     * 重抽次数用尽（参数极端）时退化为区间内均匀分布，保证一定返回区间内的值。
     */
    fun truncatedNormal(mean: Double, stdDev: Double, min: Double, max: Double): Double {
        require(min <= max) { "min > max: $min > $max" }
        if (min == max || stdDev <= 0.0) return mean.coerceIn(min, max)
        repeat(MAX_RESAMPLE) {
            val x = mean + stdDev * standardNormal()
            if (x in min..max) return x
        }
        return uniform(min, max)
    }

    /**
     * 截断对数正态（2.2）：由最短/平均/最长三个值反推分布参数，
     * 使"截断后"的均值等于 [mean]；超出范围的样本重抽。
     */
    fun truncatedLogNormal(min: Double, mean: Double, max: Double, sigma: Double = DEFAULT_SIGMA): Double {
        require(min <= mean && mean <= max) { "需要 min <= mean <= max: $min, $mean, $max" }
        if (min == max) return min
        val mu = muCache.getOrPut(MuKey(min, mean, max, sigma)) { LogNormalSolver.solveMu(min, mean, max, sigma) }
        repeat(MAX_RESAMPLE) {
            val x = exp(mu + sigma * standardNormal())
            if (x in min..max) return x
        }
        return uniform(min, max)
    }

    /** 伯努利：以概率 [p]（0..1）返回 true。 */
    fun bernoulli(p: Double): Boolean = p > 0.0 && random.nextDouble() < p

    companion object {
        const val DEFAULT_SIGMA = 0.6
        private const val MAX_RESAMPLE = 1000

        fun create(): RandomSource = RandomSource(Random.Default)
        fun withSeed(seed: Long): RandomSource = RandomSource(Random(seed))
    }
}

/** 对数正态分布参数求解：数值积分 + 二分，使截断均值等于目标平均值。 */
internal object LogNormalSolver {
    private const val GRID = 4000 // 偶数，辛普森积分

    /** 截断在 [min,max] 上的对数正态（参数 mu、sigma）的均值；在对数域做最大值平移，避免下溢。 */
    fun truncatedMean(mu: Double, sigma: Double, min: Double, max: Double): Double {
        val lo = if (min <= 0.0) max * 1e-9 else min
        val h = (max - lo) / GRID
        val logPdf = DoubleArray(GRID + 1)
        var best = Double.NEGATIVE_INFINITY
        for (i in 0..GRID) {
            val x = lo + i * h
            val z = (ln(x) - mu) / sigma
            logPdf[i] = -0.5 * z * z - ln(x)
            if (logPdf[i] > best) best = logPdf[i]
        }
        var num = 0.0
        var den = 0.0
        for (i in 0..GRID) {
            val x = lo + i * h
            val w = when {
                i == 0 || i == GRID -> 1.0
                i % 2 == 1 -> 4.0
                else -> 2.0
            }
            val pdf = exp(logPdf[i] - best)
            num += w * pdf * x
            den += w * pdf
        }
        return num / den
    }

    /** 截断均值随 mu 单调递增，二分求解；mean 贴近边界时返回能逼近的最优 mu。 */
    fun solveMu(min: Double, mean: Double, max: Double, sigma: Double): Double {
        val lnLo = ln(if (min <= 0.0) max * 1e-9 else min)
        var lo = lnLo - 4 * sigma
        var hi = ln(max) + 4 * sigma
        repeat(80) {
            val mid = (lo + hi) / 2
            if (truncatedMean(mid, sigma, min, max) < mean) lo = mid else hi = mid
        }
        return (lo + hi) / 2
    }
}
