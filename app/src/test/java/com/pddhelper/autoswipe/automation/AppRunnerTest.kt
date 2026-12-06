package com.pddhelper.autoswipe.automation

import com.pddhelper.autoswipe.automation.EngineTestKit.DOUYIN
import com.pddhelper.autoswipe.automation.EngineTestKit.HOME
import com.pddhelper.autoswipe.automation.EngineTestKit.PDD
import com.pddhelper.autoswipe.automation.action.Actuator
import com.pddhelper.autoswipe.automation.perception.SnapshotProvider
import com.pddhelper.autoswipe.engine.gesture.DoubleRange
import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParams
import com.pddhelper.autoswipe.engine.scheduler.SwipeKind
import com.pddhelper.autoswipe.rules.RuleSet
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 脚本化 AppRunner 测试（交接书第 4 节）：假快照序列 + 虚拟时间，断言动作序列、日志与状态。 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppRunnerTest {

    private val endless = SchedulerParams(sessionMin = DoubleRange(1e6, 1e6), totalLimitMin = 1e8, longDwellProb = 0.0, revisitProb = 0.0, shortSwipeProb = 0.0)

    private inner class Rig(
        scope: TestScope,
        rules: RuleSet = EngineTestKit.builtinRules(),
        params: SchedulerParams = endless,
        val backResult: () -> Boolean = { true },
        snapshots: SnapshotProvider,
    ) {
        val hub = FakeHub()
        val swipes = mutableListOf<Pair<Long, SwipeKind>>()
        val backs = mutableListOf<Long>()
        val logs = mutableListOf<String>()
        val clock = MonotonicClock { scope.testScheduler.currentTime }
        val actuator = object : Actuator {
            override suspend fun swipe(kind: SwipeKind): GestureResult? { swipes += clock.nowMs() to kind; return GestureResult.COMPLETED }
            override suspend fun back(): Boolean { backs += clock.nowMs(); return backResult() }
        }
        val engine = EngineTestKit.Engine(params, 1L, clock, actuator, hub, rules, snapshots, log = SchedulerLog { logs += it })
    }

    private fun TestScope.runFor(rig: Rig, ms: Long) {
        launch { rig.engine.runner.run() }
        launch { delay(ms); rig.hub.dispatch(RunEvent.Stop) }
        advanceUntilIdle()
    }

    @Test
    fun `no rule for the foreground means no actions, only idle ticks of 500 to 900 ms`() = runTest {
        val rig = Rig(this, snapshots = SnapshotProvider { EngineTestKit.snapshot(HOME, home = true) })
        runFor(rig, 10_000)
        assertTrue(rig.swipes.isEmpty())
        val ticks = rig.logs.filter { it.startsWith("tick ") }
        assertTrue("10 秒内应空转 11～20 轮：${ticks.size}", ticks.size in 11..20)
        assertTrue(ticks.all { "rule=- scene=-" in it && "fg=$HOME" in it })
    }

    @Test
    fun `unknown foreground package (null) is treated as no rule`() = runTest {
        val rig = Rig(this, snapshots = SnapshotProvider { EngineTestKit.snapshot(null) })
        runFor(rig, 3_000)
        assertTrue(rig.swipes.isEmpty())
        assertTrue(rig.logs.first { it.startsWith("tick") }.contains("fg=?"))
    }

    @Test
    fun `rule is chosen per tick from the foreground app, and each tick logs scene, capture time and node count`() = runTest {
        var n = 0
        val rig = Rig(this, snapshots = SnapshotProvider {
            when (n++) {
                0 -> EngineTestKit.snapshot(DOUYIN)
                1 -> EngineTestKit.snapshot(PDD, EngineTestKit.pddVideoPage())
                2 -> EngineTestKit.snapshot(PDD, EngineTestKit.pddLivePage())
                3 -> EngineTestKit.snapshot(HOME, home = true)
                else -> EngineTestKit.snapshot(DOUYIN)
            }
        })
        runFor(rig, 400_000)
        val ticks = rig.logs.filter { it.startsWith("tick ") }
        assertTrue(ticks[0], ticks[0].startsWith("tick rule=builtin.any_video scene=video_feed capture=- nodes=-"))
        assertTrue(ticks[1], ticks[1].startsWith("tick rule=builtin.pdd_video scene=video_feed capture=3ms nodes=5"))
        assertTrue(ticks[2], ticks[2].startsWith("tick rule=builtin.pdd_video scene=other_page capture=3ms nodes=2"))
        assertTrue(ticks[3], ticks[3].startsWith("tick fg=$HOME rule=- scene=-"))
        assertTrue(ticks[4], ticks[4].startsWith("tick rule=builtin.any_video"))
        assertTrue(rig.swipes.size >= 4)
        assertEquals("最后的上下文", "builtin.any_video", rig.engine.runner.context.value.ruleId)
    }

    @Test
    fun `wait and back actions run in order and back failure pauses as gesture unavailable`() = runTest {
        val rules = RuleSet(listOf(EngineTestKit.parseOk(
            """{ "schema": 1, "id": "t", "name": "t", "version": "1", "packages": ["com.example.app"],
                 "tasks": [ { "id": "t", "scenes": ["s"] } ],
                 "scenes": [ { "id": "s", "actions": [ { "wait": [2, 4] }, { "back": true } ] } ] }""",
        )))
        var calls = 0
        val rig = Rig(this, rules = rules, backResult = { ++calls < 3 }, snapshots = SnapshotProvider { EngineTestKit.snapshot("com.example.app") })
        launch { rig.engine.runner.run() }
        advanceUntilIdle()
        // 前两次返回成功，第三次失败 → 自动暂停（无法执行手势），没人恢复，运行停在暂停里
        assertEquals(3, rig.backs.size)
        assertEquals(RunState.AutoPaused(AutoPauseReason.GESTURE_UNAVAILABLE), rig.hub.state.value)
        val gaps = listOf(rig.backs[0]) + rig.backs.zipWithNext { a, b -> b - a }
        assertTrue("每次返回前等待 2～4 s：$gaps", gaps.all { it in 2_000..4_000 })
        assertTrue(rig.logs.count { it.startsWith("wait ") } == 3)
        rig.hub.dispatch(RunEvent.Stop)
    }

    @Test
    fun `total limit ends the run even while idling`() = runTest {
        val rig = Rig(this, params = endless.copy(totalLimitMin = 1.0), snapshots = SnapshotProvider { EngineTestKit.snapshot(HOME, home = true) })
        launch { rig.engine.runner.run() }
        advanceUntilIdle()
        assertEquals(RunState.Stopped, rig.hub.state.value)
        assertTrue("1 分钟到点结束：${testScheduler.currentTime}", testScheduler.currentTime in 60_000..61_000)
        assertTrue(rig.logs.contains("total limit reached"))
    }

    @Test
    fun `pause stops ticking and resumes afterwards`() = runTest {
        val rig = Rig(this, snapshots = SnapshotProvider { EngineTestKit.snapshot(HOME, home = true) })
        launch { rig.engine.runner.run() }
        launch {
            delay(2_000); rig.hub.dispatch(RunEvent.ManualPause)
            delay(60_000); rig.hub.dispatch(RunEvent.ManualResume)
            delay(2_000); rig.hub.dispatch(RunEvent.Stop)
        }
        val before = mutableListOf<Int>()
        launch { delay(30_000); before += rig.logs.size }
        advanceUntilIdle()
        val ticks = rig.logs.count { it.startsWith("tick") }
        assertTrue("暂停中不采样：前后两段各约 2 秒的空转，共 ${ticks} 轮", ticks in 4..10)
        assertTrue(before.single() <= 5)
    }
}
