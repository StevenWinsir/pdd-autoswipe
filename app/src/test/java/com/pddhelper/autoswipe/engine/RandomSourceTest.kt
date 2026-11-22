package com.pddhelper.autoswipe.engine

import com.pddhelper.autoswipe.engine.random.RandomSource
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RandomSourceTest {

    @Test
    fun `对数正态 10000 次：均值误差在 10 百分比内且不越界（默认停留 3-9-45）`() {
        val r = RandomSource.withSeed(1)
        val xs = List(10_000) { r.truncatedLogNormal(3.0, 9.0, 45.0) }
        assertTrue(xs.all { it in 3.0..45.0 })
        val mean = xs.average()
        assertTrue("样本均值 $mean", abs(mean - 9.0) / 9.0 <= 0.10)
    }

    @Test
    fun `对数正态 多组参数都满足均值与边界`() {
        listOf(
            Triple(1.0, 5.0, 60.0), Triple(3.0, 6.0, 20.0), Triple(30.0, 50.0, 90.0),
            Triple(2.0, 3.0, 100.0), Triple(3.0, 20.0, 45.0),
        ).forEachIndexed { i, (lo, avg, hi) ->
            val r = RandomSource.withSeed(100L + i)
            val xs = List(10_000) { r.truncatedLogNormal(lo, avg, hi) }
            assertTrue(xs.all { it in lo..hi })
            assertTrue("($lo,$avg,$hi) 均值 ${xs.average()}", abs(xs.average() - avg) / avg <= 0.10)
        }
    }

    @Test
    fun `对数正态 退化情形`() {
        val r = RandomSource.withSeed(2)
        assertEquals(5.0, r.truncatedLogNormal(5.0, 5.0, 5.0), 0.0)
        repeat(200) { assertTrue(r.truncatedLogNormal(3.0, 3.0, 45.0) in 3.0..45.0) }
        repeat(200) { assertTrue(r.truncatedLogNormal(3.0, 45.0, 45.0) in 3.0..45.0) }
    }

    @Test
    fun `对数正态 不是硬截断：边界处没有扎堆`() {
        val r = RandomSource.withSeed(3)
        val xs = List(10_000) { r.truncatedLogNormal(3.0, 9.0, 45.0) }
        assertTrue(xs.count { it == 3.0 || it == 45.0 } == 0)
    }

    @Test
    fun `截断正态 不越界且均值接近中心`() {
        val r = RandomSource.withSeed(4)
        val xs = List(10_000) { r.truncatedNormal(55.0, 7.5, 35.0, 65.0) }
        assertTrue(xs.all { it in 35.0..65.0 })
        assertEquals(55.0, xs.average(), 2.0) // 上下截断不对称，均值略低于中心
        // 极端参数也必须落在区间内
        repeat(100) { assertTrue(r.truncatedNormal(1000.0, 1.0, 0.0, 1.0) in 0.0..1.0) }
    }

    @Test
    fun `均匀分布与均匀整数边界`() {
        val r = RandomSource.withSeed(5)
        repeat(5000) {
            assertTrue(r.uniform(2.0, 3.0) in 2.0..3.0)
            assertTrue(r.uniformInt(3, 5) in 3..5)
        }
        assertEquals(7.0, r.uniform(7.0, 7.0), 0.0)
        assertEquals(setOf(3, 4, 5), List(500) { r.uniformInt(3, 5) }.toSet())
    }

    @Test
    fun `伯努利频率与概率 0 和 1`() {
        val r = RandomSource.withSeed(6)
        val rate = List(100_000) { r.bernoulli(0.05) }.count { it } / 100_000.0
        assertEquals(0.05, rate, 0.005)
        assertTrue(List(1000) { r.bernoulli(0.0) }.none { it })
        assertTrue(List(1000) { r.bernoulli(1.0) }.all { it })
    }

    @Test
    fun `固定种子可复现`() {
        val a = RandomSource.withSeed(42)
        val b = RandomSource.withSeed(42)
        repeat(100) { assertEquals(a.truncatedLogNormal(3.0, 9.0, 45.0), b.truncatedLogNormal(3.0, 9.0, 45.0), 0.0) }
    }
}
