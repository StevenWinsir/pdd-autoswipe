package com.pddhelper.autoswipe.automation.recovery

import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.rules.RecoveryConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 恢复阶梯（第 9 轮验收：每一级都有触发用例；L4 后结束任务）与看门狗。 */
class RecoveryLadderTest {
    private fun ladder(maxS: Int = 20) = RecoveryLadder(RecoveryConfig(unknownSceneMaxS = maxS), RandomSource.withSeed(1))

    @Test fun `L0 waits 2 to 4 seconds while the page may still be loading`() {
        val l = ladder()
        for (t in listOf(0L, 3_000L, 6_000L, 9_900L)) {
            val s = l.onUnknown(t)
            assertTrue("$t: $s", s is RecoveryStep.Wait && s.ms in 2_000..4_000)
        }
        assertEquals(0, l.level)
    }

    @Test fun `L1 presses back after half of unknownSceneMaxS, at most twice, spaced out`() {
        val l = ladder()
        l.onUnknown(0)
        assertEquals(RecoveryStep.Back(1), l.onUnknown(10_000))
        assertTrue("两次返回之间至少 3 秒", l.onUnknown(11_000) is RecoveryStep.Wait)
        assertEquals(RecoveryStep.Back(1), l.onUnknown(13_500))
        assertTrue("最多两次", l.onUnknown(17_000) is RecoveryStep.Wait)
        assertEquals(1, l.level)
    }

    @Test fun `L3 restarts when still unknown after unknownSceneMaxS and both backs`() {
        val l = ladder()
        l.onUnknown(0); l.onUnknown(10_000); l.onUnknown(13_500)
        assertEquals(RecoveryStep.Restart, l.onUnknown(20_000))
        assertEquals(3, l.level)
        // 重启后重新开始一段：先等
        assertTrue(l.onUnknown(22_000) is RecoveryStep.Wait)
    }

    @Test fun `stalled scenes idle normally instead of L0 waits`() {
        val l = ladder()
        assertNull(l.onUnknown(0, stalled = true))
        assertNull(l.onUnknown(5_000, stalled = true))
        assertEquals(RecoveryStep.Back(1), l.onUnknown(10_000, stalled = true))
    }

    @Test fun `progress ends the episode`() {
        val l = ladder()
        l.onUnknown(0)
        l.onProgress()
        assertTrue("新的一段从头计时", l.onUnknown(15_000) is RecoveryStep.Wait)
        assertTrue(l.onUnknown(24_000) is RecoveryStep.Wait)
        assertEquals(RecoveryStep.Back(1), l.onUnknown(25_000))
    }

    @Test fun `L2 backs twice, then launches, then restarts if the app did not come back`() {
        val l = ladder()
        assertEquals(RecoveryStep.Back(2), l.onForeign(0))
        assertEquals(RecoveryStep.Back(2), l.onForeign(1_000))
        assertEquals(RecoveryStep.Launch, l.onForeign(2_000))
        assertTrue("拉起后等一会儿", l.onForeign(4_000) is RecoveryStep.Wait)
        assertEquals(RecoveryStep.Restart, l.onForeign(2_000 + RecoveryLadder.LAUNCH_GRACE_MS))
    }

    @Test fun `three L1 or L2 in a row without progress escalate to L3`() {
        val l = ladder()
        assertEquals(RecoveryStep.Back(1), l.onNoEffect(0))
        assertEquals(RecoveryStep.Back(2), l.onForeign(1_000))
        l.onForeign(2_000); l.onForeign(3_000) // 同一段里的第二次返回与拉起不重复计数
        assertEquals(RecoveryStep.Restart, l.onNoEffect(10_000))
    }

    @Test fun `progress between anomalies resets the consecutive count`() {
        val l = ladder()
        l.onNoEffect(0); l.onProgress()
        l.onNoEffect(1_000); l.onProgress()
        assertEquals(RecoveryStep.Back(1), l.onNoEffect(2_000))
    }

    @Test fun `L4 gives up on the third restart within 10 minutes`() {
        val l = ladder()
        fun restart(at: Long): RecoveryStep { l.onNoEffect(at); l.onNoEffect(at + 1); return l.onNoEffect(at + 2) }
        assertEquals(RecoveryStep.Restart, restart(0))
        assertEquals(RecoveryStep.Restart, restart(60_000))
        assertEquals(RecoveryStep.GiveUp, restart(120_000))
        assertEquals(4, l.level)
    }

    @Test fun `restarts older than 10 minutes do not count towards L4`() {
        val l = ladder()
        fun restart(at: Long): RecoveryStep { l.onNoEffect(at); l.onNoEffect(at + 1); return l.onNoEffect(at + 2) }
        restart(0); restart(60_000)
        assertEquals(RecoveryStep.Restart, restart(11 * 60_000L))
        l.resetForTask()
        assertEquals("换任务后重新计", RecoveryStep.Restart, restart(11 * 60_000L + 10))
    }

    @Test fun `watchdog flags a clicking scene repeated with an unchanged screen`() {
        val w = ProgressWatchdog(maxRepeat = 3)
        repeat(3) { assertFalse(w.feed("ad_done", 42L, clicky = true)) }
        assertTrue("第 4 次画面不变 = 无效循环", w.feed("ad_done", 42L, clicky = true))
        assertFalse("判定后重新计数", w.feed("ad_done", 42L, clicky = true))
    }

    @Test fun `watchdog ignores non clicking scenes and changing screens`() {
        val w = ProgressWatchdog(maxRepeat = 2)
        repeat(10) { assertFalse(w.feed("video_feed", null, clicky = false)) }
        repeat(10) { assertFalse(w.feed("task_center", it.toLong(), clicky = true)) }
        repeat(10) { i -> assertFalse(w.feed(if (i % 2 == 0) "a" else "b", 1L, clicky = true)) }
    }
}
