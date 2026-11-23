package com.pddhelper.autoswipe.scheduler

import com.pddhelper.autoswipe.engine.gesture.DoubleRange
import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.Behavior
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.engine.scheduler.Scheduler
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParams
import com.pddhelper.autoswipe.engine.scheduler.SwipeActuator
import com.pddhelper.autoswipe.engine.scheduler.SwipeKind
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.StateMachine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 全部使用虚拟时间：virtual clock = 测试调度器的 currentTime。 */
@OptIn(ExperimentalCoroutinesApi::class)
class SchedulerTest {

    /** 本地状态中心：与 RunStateHub 同样用 StateMachine 裁决，但不共享全局单例。 */
    private class FakeHub {
        val state = MutableStateFlow<RunState>(RunState.Idle)
        @Synchronized
        fun dispatch(e: RunEvent): Boolean {
            val next = StateMachine.reduce(state.value, e) ?: return false
            state.value = next
            return true
        }
        init { dispatch(RunEvent.Start) }
    }

    private class Call(val atMs: Long, val kind: SwipeKind)

    private class Rig(scope: TestScope, val params: SchedulerParams, seed: Long = 1L, result: (Int, SwipeKind) -> GestureResult? = { _, _ -> GestureResult.COMPLETED }) {
        val hub = FakeHub()
        val calls = mutableListOf<Call>()
        val logs = mutableListOf<String>()
        val clock = MonotonicClock { scope.testScheduler.currentTime }
        val actuator = SwipeActuator { kind ->
            calls += Call(clock.nowMs(), kind)
            result(calls.size, kind)
        }
        val scheduler = Scheduler(params, RandomSource.withSeed(seed), clock, actuator, hub.state, hub::dispatch) { logs += it }
    }

    /** 不被会话/总上限打断的参数：用于统计偶发行为频率。 */
    private val endless = SchedulerParams(
        sessionMin = DoubleRange(1e7, 1e7),
        totalLimitMin = 1e9,
    )

    @Test
    fun `1000 rounds with fixed seed - behavior frequency within 1_5 points and never two per round`() = runTest {
        var nexts = 0
        lateinit var r: Rig
        r = Rig(this, endless, seed = 42) { _, kind ->
            if (kind == SwipeKind.NEXT && ++nexts == 1000) r.hub.dispatch(RunEvent.Stop)
            GestureResult.COMPLETED
        }
        launch { r.scheduler.run() }
        advanceUntilIdle()

        val s = r.scheduler.stats.value
        assertEquals(1000, s.swipes)
        fun pct(n: Int) = n * 100.0 / 1000
        assertEquals("回看", 3.0, pct(s.revisits), 1.5)
        assertEquals("长停留", 5.0, pct(s.longDwells), 1.5)
        assertEquals("短滑补滑", 4.0, pct(s.shortSwipes), 1.5)

        // 同一轮只有一种偶发行为：BACK/SHORT 之后必须紧跟 NEXT，二者之间不会混入另一种
        val kinds = r.calls.map { it.kind }
        for ((i, k) in kinds.withIndex()) {
            if (k != SwipeKind.NEXT) assertEquals("第 $i 次：$k 后应为 NEXT", SwipeKind.NEXT, kinds[i + 1])
        }
        assertEquals(s.revisits, kinds.count { it == SwipeKind.BACK })
        assertEquals(s.shortSwipes, kinds.count { it == SwipeKind.SHORT })
        // 日志里每个 dwell 行只带一个 behavior
        assertTrue(r.logs.filter { it.startsWith("dwell=") }.all { l -> Behavior.entries.count { l.endsWith("behavior=$it") } == 1 })
    }

    @Test
    fun `behavior roll frequencies match settings over 200k rolls`() = runTest {
        val rig = Rig(this, endless, seed = 7)
        val n = 200_000
        val counts = Behavior.entries.associateWith { 0 }.toMutableMap()
        repeat(n) { val b = rig.scheduler.rollBehavior(); counts[b] = counts.getValue(b) + 1 }
        assertEquals(3.0, counts.getValue(Behavior.REVISIT) * 100.0 / n, 0.15)
        assertEquals(5.0, counts.getValue(Behavior.LONG_DWELL) * 100.0 / n, 0.15)
        assertEquals(4.0, counts.getValue(Behavior.SHORT_SWIPE) * 100.0 / n, 0.15)
    }

    @Test
    fun `same seed gives identical timeline`() = runTest {
        fun runOnce(): List<Pair<Long, SwipeKind>> {
            val rig = Rig(this, endless, seed = 99)
            val job = launch { rig.scheduler.run() }
            // 跑 30 分钟虚拟时间后停止
            launch { delay(30 * 60_000L); rig.hub.dispatch(RunEvent.Stop) }
            testScheduler.advanceUntilIdle()
            job.cancel()
            return rig.calls.map { it.atMs to it.kind }
        }
        // 两次在同一虚拟时间轴上顺序执行：以相对起点的时间比较
        val t0 = testScheduler.currentTime
        val a = runOnce().map { it.first - t0 to it.second }
        val t1 = testScheduler.currentTime
        val b = runOnce().map { it.first - t1 to it.second }
        assertTrue(a.size > 50)
        assertEquals(a, b)
    }

    @Test
    fun `session end always rests then resumes, total limit always stops`() = runTest {
        val p = SchedulerParams(
            sessionMin = DoubleRange(2.0, 2.0),
            restMin = DoubleRange(1.0, 1.0),
            totalLimitMin = 10.0,
        )
        val rig = Rig(this, p, seed = 3)
        val transitions = mutableListOf<Pair<Long, RunState>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            rig.hub.state.collect { transitions += testScheduler.currentTime to it }
        }
        launch { rig.scheduler.run() }
        advanceUntilIdle()

        val mins = transitions.map { (t, s) -> t / 60_000.0 to s.kind }
        // 0 运行 → 2 休息 → 3 运行 → 5 休息 → 6 运行 → 8 休息 → 9 运行 → 10 已停止
        assertEquals(
            listOf(
                0.0 to RunState.Kind.RUNNING, 2.0 to RunState.Kind.RESTING, 3.0 to RunState.Kind.RUNNING,
                5.0 to RunState.Kind.RESTING, 6.0 to RunState.Kind.RUNNING, 8.0 to RunState.Kind.RESTING,
                9.0 to RunState.Kind.RUNNING, 10.0 to RunState.Kind.STOPPED,
            ),
            mins,
        )
        assertEquals(RunState.Stopped, rig.hub.state.value)
        // 休息期间不发手势
        val rests = listOf(2.0..3.0, 5.0..6.0, 8.0..9.0)
        assertTrue(rig.calls.none { c -> rests.any { c.atMs / 60_000.0 > it.start && c.atMs / 60_000.0 < it.endInclusive } })
        assertTrue(rig.calls.none { it.atMs > 10 * 60_000L })
        assertEquals(4, rig.scheduler.stats.value.sessions)
        assertEquals(3, rig.scheduler.stats.value.rests)
    }

    @Test
    fun `random session and rest lengths stay within configured ranges`() = runTest {
        val p = SchedulerParams(sessionMin = DoubleRange(15.0, 30.0), restMin = DoubleRange(2.0, 6.0), totalLimitMin = 600.0)
        val rig = Rig(this, p, seed = 11)
        val transitions = mutableListOf<Pair<Long, RunState.Kind>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            rig.hub.state.collect { transitions += testScheduler.currentTime to it.kind }
        }
        launch { rig.scheduler.run() }
        advanceUntilIdle()
        val runs = transitions.zipWithNext().filter { it.first.second == RunState.Kind.RUNNING }.dropLast(1)
            .map { (it.second.first - it.first.first) / 60_000.0 }
        val rests = transitions.zipWithNext().filter { it.first.second == RunState.Kind.RESTING }.dropLast(1) // 最后一次休息可能被总上限截断
            .map { (it.second.first - it.first.first) / 60_000.0 }
        assertTrue(runs.size >= 10 && rests.size >= 10)
        assertTrue("会话 $runs", runs.all { it in 15.0..30.0 })
        assertTrue("休息 $rests", rests.all { it in 2.0..6.0 })
        assertTrue("会话时长应有变化", runs.distinct().size > 3)
    }

    @Test
    fun `manual pause suspends swipes and does not consume total limit`() = runTest {
        val p = endless.copy(totalLimitMin = 10.0)
        val rig = Rig(this, p, seed = 5)
        launch { rig.scheduler.run() }
        launch { delay(5 * 60_000L); rig.hub.dispatch(RunEvent.ManualPause) }
        launch { delay(65 * 60_000L); rig.hub.dispatch(RunEvent.ManualResume) }
        advanceUntilIdle()
        assertEquals(RunState.Stopped, rig.hub.state.value)
        assertTrue("暂停期间不应有手势", rig.calls.none { it.atMs in (5 * 60_000L + 1)..(65 * 60_000L - 1) })
        assertTrue("恢复后应继续滑", rig.calls.any { it.atMs > 65 * 60_000L })
        assertTrue("暂停时间不计入总上限，应在约 70 分钟停止", testScheduler.currentTime in (70 * 60_000L - 1)..(70 * 60_000L + 60_000L))
    }

    @Test
    fun `stop prevents any further gestures and ends run`() = runTest {
        val rig = Rig(this, endless, seed = 8)
        val job = launch { rig.scheduler.run() }
        val stopAt = 4 * 60_000L + 123
        launch { delay(stopAt); rig.hub.dispatch(RunEvent.Stop) }
        advanceUntilIdle()
        assertTrue(job.isCompleted)
        assertTrue(rig.calls.isNotEmpty())
        assertTrue(rig.calls.all { it.atMs <= stopAt })
        // 停止瞬间就退出，不会等完当前停留（停止后虚拟时间不再前进）
        assertEquals(stopAt, testScheduler.currentTime)
    }

    @Test
    fun `cancelled gesture pauses automatically and aborts the round`() = runTest {
        val rig = Rig(this, endless, seed = 2) { n, _ -> if (n == 3) GestureResult.CANCELLED else GestureResult.COMPLETED }
        val job = launch { rig.scheduler.run() }
        testScheduler.advanceTimeBy(60 * 60_000L)
        testScheduler.runCurrent()
        assertEquals(RunState.AutoPaused(AutoPauseReason.GESTURE_CANCELLED), rig.hub.state.value)
        assertEquals(3, rig.calls.size)
        // 手动暂停再继续（自动暂停的恢复属第 4 轮守卫），调度器应接着跑
        rig.hub.dispatch(RunEvent.ManualPause)
        rig.hub.dispatch(RunEvent.ManualResume)
        testScheduler.advanceTimeBy(5 * 60_000L)
        assertTrue(rig.calls.size > 3)
        rig.hub.dispatch(RunEvent.Stop)
        advanceUntilIdle()
        assertTrue(job.isCompleted)
    }

    @Test
    fun `unavailable gesture null or rejected or busy pauses instead of swiping on`() = runTest {
        for (bad in listOf<GestureResult?>(null, GestureResult.REJECTED, GestureResult.BUSY)) {
            val rig = Rig(this, endless, seed = 4) { _, _ -> bad }
            launch { rig.scheduler.run() }
            testScheduler.advanceTimeBy(30 * 60_000L)
            assertEquals("$bad", RunState.AutoPaused(AutoPauseReason.GESTURE_UNAVAILABLE), rig.hub.state.value)
            assertEquals("$bad：瞬时失败最多重试到 3 次后才暂停", 3, rig.calls.size)
            rig.hub.dispatch(RunEvent.Stop)
            advanceUntilIdle()
        }
    }

    @Test
    fun `transient gesture failure is retried and does not pause`() = runTest {
        // 前两次发不出去（如页面切换瞬间取不到窗口），第三次成功
        val rig = Rig(this, endless, seed = 4) { n, _ -> if (n <= 2) null else GestureResult.COMPLETED }
        launch { rig.scheduler.run() }
        testScheduler.advanceTimeBy(30 * 60_000L)
        assertEquals(RunState.Running, rig.hub.state.value)
        assertTrue(rig.calls.size >= 3)
        // 重试间隔：第 1→2、2→3 次相隔 600 ms
        assertEquals(600L, rig.calls[1].atMs - rig.calls[0].atMs)
        assertEquals(600L, rig.calls[2].atMs - rig.calls[1].atMs)
        assertTrue(rig.scheduler.stats.value.swipes >= 1)
        rig.hub.dispatch(RunEvent.Stop)
        advanceUntilIdle()
    }

    @Test
    fun `retry gives up immediately when guard already changed the state`() = runTest {
        lateinit var rig: Rig
        rig = Rig(this, endless, seed = 4) { _, _ ->
            rig.hub.dispatch(RunEvent.AutoPause(AutoPauseReason.LEFT_APP)) // 守卫发前确认：已离开拼多多
            null
        }
        launch { rig.scheduler.run() }
        testScheduler.advanceTimeBy(30 * 60_000L)
        assertEquals(RunState.AutoPaused(AutoPauseReason.LEFT_APP), rig.hub.state.value)
        assertEquals(1, rig.calls.size) // 不重试，也不被覆盖成“无法执行手势”
        rig.hub.dispatch(RunEvent.Stop)
        advanceUntilIdle()
    }

    @Test
    fun `scheduler exits when state becomes error or idle`() = runTest {
        val rig = Rig(this, endless, seed = 6)
        val job = launch { rig.scheduler.run() }
        launch { delay(60_000L); rig.hub.dispatch(RunEvent.AccessibilityDisconnected) }
        advanceUntilIdle()
        assertTrue(job.isCompleted)
        assertTrue(rig.calls.all { it.atMs <= 60_000L })
    }

    @Test
    fun `revisit and short swipe sequences use configured waits`() = runTest {
        // 只有回看：概率 20%
        val rig = Rig(this, endless.copy(revisitProb = 20.0, longDwellProb = 0.0, shortSwipeProb = 0.0), seed = 1)
        launch { rig.scheduler.run() }
        launch { delay(40 * 60_000L); rig.hub.dispatch(RunEvent.Stop) }
        advanceUntilIdle()
        val backs = rig.calls.withIndex().filter { it.value.kind == SwipeKind.BACK }
        assertTrue(backs.isNotEmpty())
        for ((i, c) in backs) {
            val gap = (rig.calls[i + 1].atMs - c.atMs) / 1000.0
            assertTrue("回看停留 $gap", gap in 1.5..4.0)
        }
        // 只有短滑：概率 20%
        val rig2 = Rig(this, endless.copy(revisitProb = 0.0, longDwellProb = 0.0, shortSwipeProb = 20.0), seed = 1)
        val t0 = testScheduler.currentTime
        launch { rig2.scheduler.run() }
        launch { delay(40 * 60_000L); rig2.hub.dispatch(RunEvent.Stop) }
        advanceUntilIdle()
        val shorts = rig2.calls.withIndex().filter { it.value.kind == SwipeKind.SHORT }
        assertTrue(shorts.isNotEmpty())
        for ((i, c) in shorts) {
            val gap = (rig2.calls[i + 1].atMs - c.atMs) / 1000.0
            assertTrue("补滑间隔 $gap", gap in 0.5..1.5)
            assertEquals(SwipeKind.NEXT, rig2.calls[i + 1].kind)
        }
        assertTrue(t0 >= 0)
    }

    @Test
    fun `long dwell lasts 30 to 90 seconds`() = runTest {
        val rig = Rig(this, endless.copy(revisitProb = 0.0, longDwellProb = 20.0, shortSwipeProb = 0.0), seed = 12)
        launch { rig.scheduler.run() }
        launch { delay(120 * 60_000L); rig.hub.dispatch(RunEvent.Stop) }
        advanceUntilIdle()
        val dwells = rig.logs.filter { it.contains("behavior=LONG_DWELL") }
            .map { Regex("dwell=(\\d+)ms").find(it)!!.groupValues[1].toLong() / 1000.0 }
        assertTrue(dwells.size > 20)
        assertTrue("长停留 $dwells", dwells.all { it in 30.0..90.0 })
    }

    @Test
    fun `updateParams applies from the next round and nextSwipeAt is published`() = runTest {
        var nexts = 0
        lateinit var r: Rig
        r = Rig(this, endless.copy(dwellMinS = 2.0, dwellMeanS = 3.0, dwellMaxS = 4.0, revisitProb = 0.0, longDwellProb = 0.0, shortSwipeProb = 0.0), seed = 5) { _, kind ->
            nexts++
            if (nexts == 3) r.scheduler.updateParams(r.params.copy(dwellMinS = 20.0, dwellMeanS = 25.0, dwellMaxS = 30.0))
            if (nexts == 6) r.hub.dispatch(RunEvent.Stop)
            GestureResult.COMPLETED
        }
        launch { r.scheduler.run() }
        advanceUntilIdle()
        val gaps = r.calls.zipWithNext { a, b -> b.atMs - a.atMs }
        // 第 3 次之前（含第 3→4 次之间已按新参数抽样）：前两个间隔 2～4 s，第 3 次后的间隔 20～30 s
        assertTrue(gaps.take(2).all { it in 2000..4000 })
        assertTrue(gaps.drop(2).all { it in 20_000..30_000 })
    }
}
