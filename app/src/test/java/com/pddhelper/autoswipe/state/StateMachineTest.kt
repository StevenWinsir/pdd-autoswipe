package com.pddhelper.autoswipe.state

import com.pddhelper.autoswipe.state.RunState.AutoPaused
import com.pddhelper.autoswipe.state.RunState.Error
import com.pddhelper.autoswipe.state.RunState.Idle
import com.pddhelper.autoswipe.state.RunState.ManualPaused
import com.pddhelper.autoswipe.state.RunState.Resting
import com.pddhelper.autoswipe.state.RunState.Running
import com.pddhelper.autoswipe.state.RunState.Stopped
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StateMachineTest {

    private val accErr = Error(FaultReason.ACCESSIBILITY_DISCONNECTED)
    private val ovlErr = Error(FaultReason.OVERLAY_PERMISSION_LOST)
    private val auto = AutoPaused(AutoPauseReason.LEFT_APP)

    private val allStates: List<RunState> =
        listOf(Idle, Running, auto, ManualPaused, Resting, Stopped, accErr, ovlErr)

    private val allEvents: List<RunEvent> = listOf(
        RunEvent.AccessibilityConnected, RunEvent.AccessibilityDisconnected,
        RunEvent.OverlayPermissionLost, RunEvent.OverlayPermissionRestored,
        RunEvent.Start, RunEvent.ManualPause, RunEvent.ManualResume, RunEvent.Stop, RunEvent.Reset,
        RunEvent.AutoPause(AutoPauseReason.LEFT_APP), RunEvent.AutoPause(AutoPauseReason.USER_TOUCH),
        RunEvent.AutoResume, RunEvent.RestStarted, RunEvent.RestFinished, RunEvent.LimitReached,
    )

    @Before fun reset() = RunStateHub.resetForTest()

    private fun step(s: RunState, e: RunEvent) = StateMachine.reduce(s, e)

    // ---------- 合法流转（逐条显式列出；表外的所有 状态×事件 组合必须被拒绝） ----------
    private val legal: List<Triple<RunState, RunEvent, RunState>> = buildList {
        add(Triple(accErr, RunEvent.AccessibilityConnected, Idle))
        add(Triple(ovlErr, RunEvent.OverlayPermissionRestored, Idle))
        add(Triple(Idle, RunEvent.Start, Running))
        add(Triple(Running, RunEvent.ManualPause, ManualPaused))
        add(Triple(auto, RunEvent.ManualPause, ManualPaused))
        add(Triple(Resting, RunEvent.ManualPause, ManualPaused))
        add(Triple(ManualPaused, RunEvent.ManualResume, Running))
        add(Triple(Running, RunEvent.AutoPause(AutoPauseReason.USER_TOUCH), AutoPaused(AutoPauseReason.USER_TOUCH)))
        add(Triple(Running, RunEvent.AutoPause(AutoPauseReason.LEFT_APP), auto))
        add(Triple(auto, RunEvent.AutoPause(AutoPauseReason.USER_TOUCH), AutoPaused(AutoPauseReason.USER_TOUCH)))
        add(Triple(auto, RunEvent.AutoResume, Running))
        add(Triple(Running, RunEvent.RestStarted, Resting))
        add(Triple(Resting, RunEvent.RestFinished, Running))
        for (s in listOf(Running, auto, ManualPaused, Resting)) {
            add(Triple(s, RunEvent.Stop, Stopped))
            add(Triple(s, RunEvent.LimitReached, Stopped))
        }
        add(Triple(Stopped, RunEvent.Reset, Idle))
        // 异常：任何非异常状态都可进入；无障碍断开可把悬浮窗异常升级
        for (s in allStates.filter { it !is Error }) {
            add(Triple(s, RunEvent.AccessibilityDisconnected, accErr))
            add(Triple(s, RunEvent.OverlayPermissionLost, ovlErr))
        }
        add(Triple(ovlErr, RunEvent.AccessibilityDisconnected, accErr))
    }

    @Test fun legalTransitions() {
        for ((from, ev, to) in legal) assertEquals("$from --$ev--> ?", to, step(from, ev))
    }

    @Test fun everythingNotInLegalTableIsRejected() {
        for (s in allStates) for (e in allEvents) {
            val expected = legal.firstOrNull { it.first == s && it.second == e }?.third
            assertEquals("$s --$e-->", expected, step(s, e))
        }
    }

    @Test fun invalidTransitionsAreRejected() {
        assertNull(step(Idle, RunEvent.ManualPause))
        assertNull(step(Idle, RunEvent.Stop))
        assertNull(step(Idle, RunEvent.AutoPause(AutoPauseReason.LEFT_APP)))
        assertNull(step(Idle, RunEvent.RestStarted))
        assertNull(step(Running, RunEvent.Start))
        assertNull(step(Running, RunEvent.ManualResume))
        assertNull(step(Running, RunEvent.AutoResume))
        assertNull(step(Running, RunEvent.RestFinished))
        assertNull(step(Running, RunEvent.Reset))
        assertNull(step(Stopped, RunEvent.Start))
        assertNull(step(Stopped, RunEvent.ManualResume))
        assertNull(step(Stopped, RunEvent.AutoResume))
        assertNull(step(Stopped, RunEvent.RestFinished))
        assertNull(step(Resting, RunEvent.AutoPause(AutoPauseReason.USER_TOUCH)))
        assertNull(step(auto, RunEvent.RestStarted))
        assertNull(step(auto, RunEvent.AutoPause(AutoPauseReason.LEFT_APP))) // 同原因重复，无变化
        assertNull(step(accErr, RunEvent.Start))
        assertNull(step(accErr, RunEvent.AccessibilityDisconnected))
        assertNull(step(accErr, RunEvent.OverlayPermissionLost))
        assertNull(step(accErr, RunEvent.OverlayPermissionRestored))
        assertNull(step(ovlErr, RunEvent.AccessibilityConnected))
        assertNull(step(Idle, RunEvent.AccessibilityConnected))
    }

    // ---------- 手动暂停与自动暂停必须区分（1.4） ----------
    @Test fun manualPauseIsNotAffectedByGuard() {
        assertNull(step(ManualPaused, RunEvent.AutoResume))
        assertNull(step(ManualPaused, RunEvent.AutoPause(AutoPauseReason.LEFT_APP)))
        assertNull(step(ManualPaused, RunEvent.RestFinished))
    }

    @Test fun manualPauseSurvivesLeavingAndReturningToApp() {
        RunStateHub.dispatch(RunEvent.AccessibilityConnected)
        RunStateHub.dispatch(RunEvent.Start)
        RunStateHub.dispatch(RunEvent.ManualPause)
        RunStateHub.dispatch(RunEvent.AutoPause(AutoPauseReason.LEFT_APP))
        RunStateHub.dispatch(RunEvent.AutoResume)
        assertEquals(ManualPaused, RunStateHub.state.value)
        assertTrue(RunStateHub.dispatch(RunEvent.ManualResume))
        assertEquals(Running, RunStateHub.state.value)
    }

    // ---------- 异常 ----------
    @Test fun disconnectFromAnyNonErrorStateGoesToError() {
        for (s in allStates.filter { it !is Error })
            assertEquals(accErr, step(s, RunEvent.AccessibilityDisconnected))
    }

    @Test fun overlayLossFromAnyNonErrorStateGoesToError() {
        for (s in allStates.filter { it !is Error })
            assertEquals(ovlErr, step(s, RunEvent.OverlayPermissionLost))
    }

    @Test fun recoveryNeverResumesRunning() {
        // 运行中断开 → 异常 → 重连：回到空闲，而不是运行中
        RunStateHub.dispatch(RunEvent.AccessibilityConnected)
        RunStateHub.dispatch(RunEvent.Start)
        RunStateHub.dispatch(RunEvent.AccessibilityDisconnected)
        assertEquals(accErr, RunStateHub.state.value)
        RunStateHub.dispatch(RunEvent.AccessibilityConnected)
        assertEquals(Idle, RunStateHub.state.value)
    }

    // ---------- 可达性：所有状态种类都能从初始状态到达 ----------
    @Test fun allStateKindsReachableFromInitial() {
        val seen = mutableSetOf<RunState.Kind>()
        val visited = mutableSetOf<RunState>()
        val queue = ArrayDeque<RunState>()
        val initial = RunStateHub.state.value
        queue.add(initial); visited.add(initial)
        while (queue.isNotEmpty()) {
            val s = queue.removeFirst()
            seen.add(s.kind)
            for (e in allEvents) {
                val n = step(s, e) ?: continue
                if (visited.add(n)) queue.add(n)
            }
        }
        assertEquals(RunState.Kind.values().toSet(), seen)
    }

    @Test fun initialStateIsNotReady() {
        assertEquals(accErr, RunStateHub.state.value)
        assertFalse(RunStateHub.dispatch(RunEvent.Start)) // 未连接时不能开始
    }

    @Test fun hubReportsRejection() {
        RunStateHub.dispatch(RunEvent.AccessibilityConnected)
        assertFalse(RunStateHub.dispatch(RunEvent.Stop))
        assertEquals(Idle, RunStateHub.state.value)
    }

    @Test fun displayTextForError() {
        assertEquals("异常：无障碍已断开", accErr.displayText())
    }
}
