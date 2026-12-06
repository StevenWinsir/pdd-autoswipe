package com.pddhelper.autoswipe.automation

import com.pddhelper.autoswipe.automation.EngineTestKit.DOUYIN
import com.pddhelper.autoswipe.automation.EngineTestKit.PDD
import com.pddhelper.autoswipe.automation.action.Actuator
import com.pddhelper.autoswipe.automation.perception.SnapshotProvider
import com.pddhelper.autoswipe.engine.gesture.DoubleRange
import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParams
import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
import com.pddhelper.autoswipe.engine.scheduler.SwipeActuator
import com.pddhelper.autoswipe.engine.scheduler.SwipeKind
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 第 7 轮验收："用固定种子对比：同一组参数下，新引擎 swipeFeed 与 v1 Scheduler 产生的停留时长序列、偶发行为序列完全一致"。
 *
 * 参照物是冻结的 v1.1.0 调度器 [LegacySchedulerV1]；新引擎是 [com.pddhelper.autoswipe.automation.runner.AppRunner]
 * + APK 里真实的内置规则文件。两边在同一条虚拟时间轴上跑完整个运行（含会话/休息/总上限、手动暂停、
 * 手势失败重试、被取消后的自动暂停与恢复），逐项比较：每次手势的时刻与种类、每轮的停留时长与偶发行为、
 * 会话/休息日志、最终统计与最终状态。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EngineEquivalenceTest {

    private data class Trace(
        val calls: List<Pair<Long, SwipeKind>>,
        val timeline: List<String>,
        val stats: SchedulerStats,
        val finalState: RunState,
        val endedAtMs: Long,
    )

    /** 缩短会话/休息，30 分钟总上限：一次运行里会经历多次会话、休息，并以"到达上限"结束。 */
    private val relaxed = SchedulerParams(
        sessionMin = DoubleRange(2.0, 4.0),
        restMin = DoubleRange(0.5, 1.0),
        totalLimitMin = 30.0,
    )

    /** v1.0.6 的"快速"方案：停留 1～3 s、无长停留。 */
    private val fast = SchedulerParams(
        dwellMinS = 1.0, dwellMeanS = 2.0, dwellMaxS = 3.0,
        longDwellProb = 0.0, revisitProb = 2.0, shortSwipeProb = 3.0,
        sessionMin = DoubleRange(3.0, 5.0), restMin = DoubleRange(0.5, 1.0), totalLimitMin = 20.0,
    )

    /** 确定性的手势结果：偶尔取不到/忙（触发重试与"无法执行手势"），偶尔被取消。 */
    private fun result(n: Int): GestureResult? = when {
        n % 97 == 0 -> GestureResult.CANCELLED
        n % 41 == 0 -> null
        n % 29 == 0 -> GestureResult.BUSY
        else -> GestureResult.COMPLETED
    }

    private fun TestScope.disturb(hub: FakeHub) {
        // 任何自动暂停 5 秒后恢复（模拟守卫恢复），让运行能继续下去
        launch {
            while (true) {
                val s = hub.state.first { it is RunState.AutoPaused || it == RunState.Stopped }
                if (s == RunState.Stopped) break
                delay(5_000)
                hub.dispatch(RunEvent.AutoResume)
            }
        }
        // 第 7 分钟手动暂停 70 秒（暂停不计入会话/总上限）
        launch {
            delay(7 * 60_000L)
            hub.dispatch(RunEvent.ManualPause)
            delay(70_000)
            hub.dispatch(RunEvent.ManualResume)
        }
    }

    private fun recorder(scope: TestScope, calls: MutableList<Pair<Long, SwipeKind>>): SwipeActuator =
        SwipeActuator { kind ->
            calls += scope.testScheduler.currentTime to kind
            result(calls.size)
        }

    /** 只保留与节奏有关的日志（新引擎另有每轮的 tick 行，不参与比较）。 */
    private fun timelineOf(logs: List<Pair<Long, String>>) = logs
        .filter { (_, l) -> RHYTHM.any { l.startsWith(it) } }
        .map { (t, l) -> "$t $l" }

    private fun legacy(params: SchedulerParams, seed: Long): Trace {
        lateinit var out: Trace
        runTest {
            val hub = FakeHub()
            val calls = mutableListOf<Pair<Long, SwipeKind>>()
            val logs = mutableListOf<Pair<Long, String>>()
            val clock = MonotonicClock { testScheduler.currentTime }
            val s = LegacySchedulerV1(params, RandomSource.withSeed(seed), clock, recorder(this, calls), hub.state, hub::dispatch) {
                logs += testScheduler.currentTime to it
            }
            disturb(hub)
            launch { s.run() }
            advanceUntilIdle()
            out = Trace(calls, timelineOf(logs), s.stats.value, hub.state.value, testScheduler.currentTime)
        }
        return out
    }

    private fun engine(params: SchedulerParams, seed: Long, ignorePageType: Boolean = false, snapshots: SnapshotProvider): Trace {
        lateinit var out: Trace
        runTest {
            val hub = FakeHub()
            val calls = mutableListOf<Pair<Long, SwipeKind>>()
            val logs = mutableListOf<Pair<Long, String>>()
            val clock = MonotonicClock { testScheduler.currentTime }
            val e = EngineTestKit.Engine(
                params, seed, clock, Actuator.swipeOnly(recorder(this, calls)), hub,
                EngineTestKit.builtinRules(), snapshots, { ignorePageType },
                log = SchedulerLog { logs += testScheduler.currentTime to it },
            )
            disturb(hub)
            launch { e.runner.run() }
            advanceUntilIdle()
            out = Trace(calls, timelineOf(logs), e.stats.value, hub.state.value, testScheduler.currentTime)
        }
        return out
    }

    private fun assertSame(expected: Trace, actual: Trace) {
        assertTrue("运行应足够长才有比较意义：${expected.calls.size}", expected.calls.size > 100)
        assertEquals("最终状态", expected.finalState, actual.finalState)
        assertEquals("结束时刻", expected.endedAtMs, actual.endedAtMs)
        assertEquals("节奏日志（停留时长、偶发行为、手势结果、会话/休息）", expected.timeline, actual.timeline)
        assertEquals("手势时刻与种类", expected.calls, actual.calls)
        assertEquals("统计", expected.stats, actual.stats)
    }

    @Test
    fun `any video rule reproduces v1 exactly across seeds and profiles`() {
        for (params in listOf(relaxed, fast)) for (seed in listOf(1L, 42L, 20260101L)) {
            val v1 = legacy(params, seed)
            assertEquals("v1 以到达总上限结束", RunState.Stopped, v1.finalState)
            assertTrue("经历过休息", v1.stats.rests >= 2)
            assertTrue("覆盖了偶发行为", v1.stats.revisits + v1.stats.shortSwipes > 0)
            val now = engine(params, seed, snapshots = SnapshotProvider { EngineTestKit.snapshot(DOUYIN) })
            assertSame(v1, now)
        }
    }

    @Test
    fun `pdd rule reproduces v1 on video pages, other pages and with ignorePageType`() {
        // 视频页与直播间交替出现：直播间命中 other_page（同样是 swipeFeed，暂停仍由守卫负责，与 v1 一致）
        var n = 0
        val mixed = SnapshotProvider {
            EngineTestKit.snapshot(PDD, if (n++ % 3 == 2) EngineTestKit.pddLivePage() else EngineTestKit.pddVideoPage())
        }
        val v1 = legacy(relaxed, 7L)
        assertSame(v1, engine(relaxed, 7L, snapshots = mixed))
        assertSame(v1, engine(relaxed, 7L, ignorePageType = true, snapshots = SnapshotProvider { EngineTestKit.snapshot(PDD) }))
    }

    @Test
    fun `switching foreground app between rules mid-run does not change the rhythm`() {
        // 每 10 轮在抖音与拼多多之间切换：规则逐轮选取，但 swipeFeed 状态（停留历史、随机流）是同一份
        var n = 0
        val switching = SnapshotProvider {
            val pdd = (n++ / 10) % 2 == 1
            if (pdd) EngineTestKit.snapshot(PDD, EngineTestKit.pddVideoPage()) else EngineTestKit.snapshot(DOUYIN)
        }
        assertSame(legacy(fast, 3L), engine(fast, 3L, snapshots = switching))
    }

    private companion object {
        val RHYTHM = listOf("dwell=", "swipe ", "session start", "rest start", "total limit")
    }
}
