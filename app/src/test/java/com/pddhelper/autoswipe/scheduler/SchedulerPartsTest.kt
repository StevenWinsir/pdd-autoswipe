package com.pddhelper.autoswipe.scheduler

import com.pddhelper.autoswipe.engine.gesture.DoubleRange
import com.pddhelper.autoswipe.engine.gesture.GestureGenerator
import com.pddhelper.autoswipe.engine.gesture.GestureParams
import com.pddhelper.autoswipe.engine.gesture.ScreenArea
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.DwellSampler
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParams
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParamsValidator
import com.pddhelper.autoswipe.engine.scheduler.SwipeKind
import com.pddhelper.autoswipe.engine.scheduler.SwipePlanner
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SchedulerPartsTest {
    private val area = ScreenArea(0f, 0f, 1080f, 2200f)

    // —— 参数校验 ——
    @Test fun `default params are valid`() = assertTrue(SchedulerParamsValidator.validate(SchedulerParams()).isEmpty())

    @Test fun `quick test params are valid`() =
        assertTrue(SchedulerParamsValidator.validate(SchedulerParams.quickTest()).isEmpty())

    @Test fun `probability sum over 20 is rejected`() {
        val e = SchedulerParamsValidator.validate(SchedulerParams(revisitProb = 10.0, longDwellProb = 8.0, shortSwipeProb = 3.0))
        assertTrue(e.any { it.field == "totalProb" })
        assertTrue(SchedulerParamsValidator.validate(SchedulerParams(revisitProb = 10.0, longDwellProb = 5.0, shortSwipeProb = 5.0)).isEmpty())
    }

    @Test fun `dwell ordering and ranges are validated`() {
        assertTrue(SchedulerParamsValidator.validate(SchedulerParams(dwellMinS = 10.0, dwellMeanS = 9.0)).isNotEmpty())
        assertTrue(SchedulerParamsValidator.validate(SchedulerParams(dwellMeanS = 50.0)).isNotEmpty())
        assertTrue(SchedulerParamsValidator.validate(SchedulerParams(dwellMinS = 0.0)).isNotEmpty())
        assertTrue(SchedulerParamsValidator.validate(SchedulerParams(sessionMin = DoubleRange(30.0, 15.0))).isNotEmpty())
        assertTrue(SchedulerParamsValidator.validate(SchedulerParams(restMin = DoubleRange(6.0, 2.0))).isNotEmpty())
        assertTrue(SchedulerParamsValidator.validate(SchedulerParams(totalLimitMin = 0.0)).isNotEmpty())
        assertTrue(SchedulerParamsValidator.validate(SchedulerParams(shortSwipeDistance = DoubleRange(10.0, 25.0))).isNotEmpty())
        assertTrue(SchedulerParamsValidator.validate(SchedulerParams(revisitProb = -1.0)).isNotEmpty())
    }

    // —— 停留抽样 ——
    @Test fun `dwell samples stay in range and mean is close to setting`() {
        val p = SchedulerParams()
        val s = DwellSampler(p, RandomSource.withSeed(1))
        val xs = List(5000) { s.next() / 1000.0 }
        assertTrue(xs.all { it in 3.0..45.0 })
        assertEquals(9.0, xs.average(), 0.9)
    }

    private fun longestCloseRun(xs: List<Long>): Int {
        var best = 0; var run = 0
        for ((a, b) in xs.zipWithNext()) {
            if (abs(b - a) < 500) { run++; best = maxOf(best, run) } else run = 0
        }
        return best
    }

    @Test fun `three similar intervals in a row force a redraw`() {
        // 窄范围让"相邻差 < 0.5 s"很常见
        val p = SchedulerParams(dwellMinS = 3.0, dwellMeanS = 3.6, dwellMaxS = 5.5)
        val raw = RandomSource.withSeed(5)
        val control = List(20000) { (raw.truncatedLogNormal(3.0, 3.6, 5.5) * 1000).toLong() }
        assertTrue("对照组应出现 ≥3 次连续相近（否则本测试没有区分度）", longestCloseRun(control) >= 3)

        val s = DwellSampler(p, RandomSource.withSeed(5))
        val xs = List(20000) { s.next() }
        assertTrue("连续相近的差值最多 3 个（第 4 个必被重抽），实际 ${longestCloseRun(xs)}", longestCloseRun(xs) <= 3)
    }

    @Test fun `default params never produce a long run of similar intervals`() {
        val s = DwellSampler(SchedulerParams(), RandomSource.withSeed(77))
        assertTrue(longestCloseRun(List(50000) { s.next() }) <= 3)
    }

    @Test fun `impossible redraw terminates`() {
        // 最短=平均=最长：永远相同，重抽有上限，不会死循环
        val s = DwellSampler(SchedulerParams(dwellMinS = 5.0, dwellMeanS = 5.0, dwellMaxS = 5.0), RandomSource.withSeed(1))
        repeat(20) { assertEquals(5000L, s.next()) }
    }

    // —— 滑动方案 ——
    private fun planner(seed: Long = 1, dist: DoubleRange = DoubleRange(8.0, 13.0), p: GestureParams = GestureParams()) =
        SwipePlanner(GestureGenerator(RandomSource.withSeed(seed)), p, dist)

    @Test fun `short swipe stays below flip threshold`() {
        val pl = planner()
        repeat(3000) {
            val plan = pl.plan(SwipeKind.SHORT, area)!!
            val dyPct = (plan.start.y - plan.end.y) / area.height * 100.0
            assertTrue("垂直距离 $dyPct%", dyPct in 7.9..13.1)
            assertTrue(dyPct < 15.0)
        }
    }

    @Test fun `short swipe works for left hand and narrow ranges`() {
        for (hand in com.pddhelper.autoswipe.engine.gesture.Handedness.entries) {
            val pl = planner(2, DoubleRange(10.0, 10.0), GestureParams(handedness = hand))
            repeat(500) {
                val plan = pl.plan(SwipeKind.SHORT, area)!!
                assertEquals(10.0, (plan.start.y - plan.end.y) / area.height * 100.0, 0.05)
            }
        }
    }

    @Test fun `next goes up, back goes down, same shape`() {
        val pl = planner()
        repeat(500) {
            val next = pl.plan(SwipeKind.NEXT, area)!!
            assertTrue(next.start.y > next.end.y)
            val back = pl.plan(SwipeKind.BACK, area)!!
            assertTrue(back.start.y < back.end.y)
            // 段间连续：前一段终点 = 后一段起点
            for ((a, b) in back.segments.zipWithNext()) assertEquals(a.points.last(), b.points.first())
            assertEquals(back.start, back.segments.first().points.first())
            assertEquals(back.end, back.segments.last().points.last())
        }
    }

    @Test fun `reverse of reverse restores plan`() {
        val plan = planner().plan(SwipeKind.NEXT, area)!!
        assertEquals(plan, plan.reversed().reversed())
    }

    @Test fun `landscape area yields no plan`() {
        assertNull(planner().plan(SwipeKind.NEXT, ScreenArea(0f, 0f, 2200f, 1080f)))
        assertNotNull(planner().plan(SwipeKind.NEXT, area))
    }

    @Test fun `invalid short distance yields no plan instead of crashing`() {
        assertNull(planner(dist = DoubleRange(60.0, 70.0)).plan(SwipeKind.SHORT, area))
    }
}
