package com.pddhelper.autoswipe.guard

import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.StateMachine
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 第 9 轮守卫调整：跳到别的 App 不暂停（交给恢复阶梯）、回到桌面/本应用仍暂停；
 * 前台规则允许横屏时横屏不暂停；L3 回桌面重启期间不按"离开 App"暂停。
 */
class GuardRound9Test {
    private val ad = "com.ss.android.ugc.aweme.lite"
    private val config = GuardConfig()

    private class Rig(landscapeOk: (String?) -> Boolean) {
        var now = 0L
        var snapshot = GuardSnapshot(true, false, false, "com.ss.android.ugc.aweme.lite", null)
        val state = MutableStateFlow<RunState>(RunState.Idle)
        fun dispatch(e: RunEvent): Boolean {
            val next = StateMachine.reduce(state.value, e) ?: return false
            state.value = next
            return true
        }
        val guard = GuardController(GuardConfig(), { snapshot }, MonotonicClock { now }, RandomSource.withSeed(1), state, ::dispatch, landscapeAllowed = landscapeOk)
        init { dispatch(RunEvent.Start) }
    }

    @Test fun `another app is not a pause - the recovery ladder handles it - but home and this app are`() {
        fun v(pkg: String, home: Boolean = false) = GuardEvaluator.evaluate(GuardSnapshot(true, false, false, pkg, null, foregroundIsHome = home), config)
        assertEquals(GuardVerdict.Ok, v("com.android.vending"))
        assertEquals(GuardVerdict.Ok, v("com.some.store"))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.LEFT_APP), v("com.miui.home"))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.LEFT_APP), v("com.custom.launcher", home = true))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.LEFT_APP), v("com.pddhelper.autoswipe"))
    }

    @Test fun `landscape pauses unless the foreground rule allows it`() {
        val s = GuardSnapshot(true, false, true, ad, null)
        assertEquals(GuardVerdict.Pause(AutoPauseReason.LANDSCAPE), GuardEvaluator.evaluate(s, config))
        assertEquals(GuardVerdict.Ok, GuardEvaluator.evaluate(s.copy(landscapeAllowed = true), config))

        val allowed = Rig { it == ad }
        allowed.snapshot = s
        assertTrue(allowed.guard.preSwipeCheck())
        allowed.guard.tick()
        assertEquals(RunState.Running, allowed.state.value)

        val other = Rig { false }
        other.snapshot = s
        assertFalse(other.guard.preSwipeCheck())
        assertEquals(RunState.AutoPaused(AutoPauseReason.LANDSCAPE), other.state.value)
    }

    @Test fun `going home during an L3 restart is expected for a short window only`() {
        val r = Rig { false }
        r.snapshot = GuardSnapshot(true, false, false, "com.miui.home", null, foregroundIsHome = true)
        r.guard.expectLeave(8_000)
        r.now = 1_000; r.guard.tick()
        assertEquals("重启窗口内：桌面不算离开", RunState.Running, r.state.value)
        assertTrue(r.guard.preSwipeCheck())
        r.now = 9_000; r.guard.tick()
        assertEquals("窗口过后仍在桌面：用户离开，暂停", RunState.AutoPaused(AutoPauseReason.LEFT_APP), r.state.value)
    }

    @Test fun `rule stale is a sticky pause`() {
        assertTrue(AutoPauseReason.RULE_STALE.sticky)
        assertTrue(AutoPauseReason.RULE_STALE.showsDetail)
    }
}
