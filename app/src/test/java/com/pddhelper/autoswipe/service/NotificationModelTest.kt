package com.pddhelper.autoswipe.service

import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
import com.pddhelper.autoswipe.service.foreground.NotificationModel
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.FaultReason
import com.pddhelper.autoswipe.state.RunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationModelTest {
    private val stats = SchedulerStats(swipes = 42)
    private fun m(s: RunState, overlay: Boolean = true) = NotificationModel.from(s, stats, "佛系", overlay)

    @Test fun `safety blocked and click rate pauses show the blocked text, other pauses do not`() {
        val blocked = NotificationModel.from(RunState.AutoPaused(com.pddhelper.autoswipe.state.AutoPauseReason.SAFETY_BLOCKED), stats, "佛系", true, issue = "已拦截：立即支付")
        assertEquals("自动暂停：安全闸门已拦截点击", blocked.title)
        assertTrue(blocked.text, blocked.text.endsWith("原因：已拦截：立即支付"))
        val rate = NotificationModel.from(RunState.AutoPaused(com.pddhelper.autoswipe.state.AutoPauseReason.CLICK_RATE), stats, "佛系", true, issue = "已拦截：10 秒内点击超过 8 次")
        assertTrue(rate.text, "10 秒内点击超过 8 次" in rate.text)
        val other = NotificationModel.from(RunState.AutoPaused(com.pddhelper.autoswipe.state.AutoPauseReason.LEFT_APP), stats, "佛系", true, issue = "已拦截：立即支付")
        assertFalse(other.text, "已拦截" in other.text)
    }

    @Test fun `running offers pause and stop`() {
        val n = m(RunState.Running)
        assertEquals("运行中", n.title)
        assertTrue(n.text.contains("42"))
        assertTrue(n.text.contains("佛系"))
        assertEquals(NotificationModel.Action.PAUSE, n.action)
        assertTrue(n.showStop)
    }

    @Test fun `manual pause offers resume, auto pause offers pause`() {
        assertEquals(NotificationModel.Action.RESUME, m(RunState.ManualPaused).action)
        val a = m(RunState.AutoPaused(AutoPauseReason.LEFT_APP))
        assertEquals("自动暂停：已离开视频应用", a.title)
        assertEquals(NotificationModel.Action.PAUSE, a.action)
    }

    @Test fun `idle stopped and error have no actions`() {
        for (s in listOf(RunState.Idle, RunState.Stopped, RunState.Error(FaultReason.ACCESSIBILITY_DISCONNECTED))) {
            val n = m(s)
            assertNull(n.action)
            assertFalse(n.showStop)
        }
    }

    @Test fun `screen may turn off hint only when running without overlay`() {
        assertTrue(m(RunState.Running, overlay = false).text.contains("屏幕可能熄灭"))
        assertFalse(m(RunState.Running, overlay = true).text.contains("屏幕可能熄灭"))
        assertFalse(m(RunState.Idle, overlay = false).text.contains("屏幕可能熄灭"))
    }
}
