package com.pddhelper.autoswipe.data

import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.DwellSampler
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DwellOverrideTest {
    @Test fun fastProfileIsOneToThreeSecondsAndValid() {
        val p = ProfileTemplates.fast
        assertEquals(1.0, p.scheduler.dwellMinS, 0.0)
        assertEquals(3.0, p.scheduler.dwellMaxS, 0.0)
        assertEquals(0.0, p.scheduler.longDwellProb, 0.0) // 长停留会破坏 1～3 秒的节奏
        assertTrue(ProfileValidator.validate(p).isEmpty())
        // 抽样 5000 次：全部在 1～3 秒内，平均接近 2 秒，且互不完全相同（仍有随机性）
        val s = DwellSampler(p.scheduler, RandomSource.withSeed(11))
        val xs = List(5000) { s.next() }
        assertTrue(xs.all { it in 1000..3000 })
        assertEquals(2000.0, xs.average(), 150.0)
        assertTrue(xs.toSet().size > 500)
    }

    @Test fun overrideReplacesDwellOnly() {
        val base = SchedulerParams()
        val out = DwellOverride.apply(base, DwellOverride(true, 1.0, 3.0))
        assertEquals(1.0, out.dwellMinS, 0.0); assertEquals(2.0, out.dwellMeanS, 0.0); assertEquals(3.0, out.dwellMaxS, 0.0)
        assertEquals(base.revisitProb, out.revisitProb, 0.0)
        assertEquals(base.sessionMin, out.sessionMin)
    }

    @Test fun disabledOrInvalidOverrideDoesNothing() {
        val base = SchedulerParams()
        assertEquals(base, DwellOverride.apply(base, DwellOverride(false, 1.0, 3.0)))
        assertEquals(base, DwellOverride.apply(base, DwellOverride(true, 5.0, 2.0)))
    }

    @Test fun validation() {
        assertNull(DwellOverride.validate(DwellOverride(true, 1.0, 3.0)))
        assertNull(DwellOverride.validate(DwellOverride(true, 2.0, 2.0)))
        assertNotNull(DwellOverride.validate(DwellOverride(true, 3.0, 1.0)))
        assertNotNull(DwellOverride.validate(DwellOverride(true, 0.1, 1.0)))
        assertNotNull(DwellOverride.validate(DwellOverride(true, 1.0, 9999.0)))
        assertNotNull(DwellOverride.validate(DwellOverride(true, Double.NaN, 1.0)))
    }

    @Test fun overrideResultPassesSchedulerValidation() {
        val out = DwellOverride.apply(SchedulerParams(), DwellOverride(true, 0.3, 600.0))
        assertTrue(com.pddhelper.autoswipe.engine.scheduler.SchedulerParamsValidator.validate(out).isEmpty())
    }
}
