package com.pddhelper.autoswipe.engine

import com.pddhelper.autoswipe.engine.gesture.PixelRect
import com.pddhelper.autoswipe.engine.gesture.Pt
import com.pddhelper.autoswipe.engine.gesture.TapPlan
import com.pddhelper.autoswipe.engine.gesture.TapPlanner
import com.pddhelper.autoswipe.engine.random.RandomSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 手势点按（2.8 第 4、5 步）：区域内取点、避开悬浮窗、60～120 ms。 */
class TapPlannerTest {
    private val planner = TapPlanner(RandomSource.withSeed(11))

    @Test fun `points stay inside the area, avoid the overlay and press for 60 to 120 ms`() {
        val zone = PixelRect(100f, 100f, 150f, 200f) // 盖住区域左半边
        val ds = mutableSetOf<Int>()
        repeat(500) {
            val p = planner.plan(100f, 100f, 200f, 200f, listOf(zone))!!
            assertTrue(p.at.x in 100f..200f && p.at.y in 100f..200f)
            assertTrue("不落在悬浮窗上：$p", !zone.contains(p.at))
            assertTrue(p.durationMs in 60..120)
            ds += p.durationMs
        }
        assertTrue("时长是随机的", ds.size > 20)
    }

    @Test fun `fully covered area gives no plan, a single point area is allowed`() {
        assertNull(planner.plan(100f, 100f, 200f, 200f, listOf(PixelRect(0f, 0f, 300f, 300f))))
        assertEquals(Pt(5f, 7f), planner.plan(5f, 7f, 5f, 7f, emptyList())!!.at)
        assertNull(planner.plan(10f, 10f, 5f, 5f, emptyList()))
    }

    @Test fun `a tap is a single stroke from a point to itself`() {
        val s = TapPlan(Pt(3f, 4f), 90).toSwipePlan()
        assertEquals(1, s.segments.size)
        assertEquals(listOf(Pt(3f, 4f), Pt(3f, 4f)), s.allPoints)
        assertEquals(90, s.totalDurationMs)
    }
}
