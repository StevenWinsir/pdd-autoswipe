package com.pddhelper.autoswipe.automation

import com.pddhelper.autoswipe.automation.UiKit.box
import com.pddhelper.autoswipe.automation.UiKit.node
import com.pddhelper.autoswipe.automation.action.ActionExecutor
import com.pddhelper.autoswipe.automation.action.Actuator
import com.pddhelper.autoswipe.automation.action.Clicker
import com.pddhelper.autoswipe.automation.action.SwipeFeed
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotProvider
import com.pddhelper.autoswipe.automation.popup.PopupHandler
import com.pddhelper.autoswipe.automation.popup.PopupSampleSink
import com.pddhelper.autoswipe.automation.runner.AppRunner
import com.pddhelper.autoswipe.automation.runner.RunBudget
import com.pddhelper.autoswipe.automation.safety.ApprovedTap
import com.pddhelper.autoswipe.automation.safety.ClickSafety
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.engine.gesture.DoubleRange
import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParams
import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
import com.pddhelper.autoswipe.engine.scheduler.SwipeKind
import com.pddhelper.autoswipe.rules.RuleSet
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 脚本化运行（第 8 轮）：tap / home / launch、optional、找不到目标、安全闸门拦截、频率上限、弹窗先于场景。 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppRunnerTapTest {
    private val endless = SchedulerParams(sessionMin = DoubleRange(1e6, 1e6), totalLimitMin = 1e8, longDwellProb = 0.0, revisitProb = 0.0, shortSwipeProb = 0.0)

    private inner class Rig(scope: TestScope, ruleJson: String, val screens: (Int) -> ScreenSnapshot) {
        val hub = FakeHub()
        val clock = MonotonicClock { scope.testScheduler.currentTime }
        val taps = mutableListOf<Pair<Long, ApprovedTap>>()
        val calls = mutableListOf<String>()
        val logs = mutableListOf<String>()
        var issue: String? = null
        var captures = 0
        val actuator = object : Actuator {
            override suspend fun swipe(kind: SwipeKind): GestureResult? { calls += "swipe"; return GestureResult.COMPLETED }
            override suspend fun back(): Boolean { calls += "back"; return true }
            override suspend fun home(): Boolean { calls += "home"; return true }
            override suspend fun launch(packages: List<String>): Boolean { calls += "launch$packages"; return true }
            override suspend fun tap(t: ApprovedTap): Boolean { calls += "tap ${t.nodePath}"; taps += clock.nowMs() to t; return true }
        }
        val log = SchedulerLog { logs += it }
        val rules = RuleSet(listOf(EngineTestKit.parseOk(ruleJson)), globalPopups = EngineTestKit.builtinRules().globalPopups)
        val stats = MutableStateFlow(SchedulerStats())
        val random = RandomSource.withSeed(3)
        val feed = SwipeFeed(endless, random, actuator, hub.state, hub::dispatch, stats, log)
        val budget = RunBudget({ feed.params }, random, clock, hub.state, hub::dispatch, stats, log)
        val clicker = Clicker(actuator, ClickSafety(clock), hub.state, hub::dispatch, log) { issue = it }
        val snapshots = SnapshotProvider { screens(captures++) }
        val runner = AppRunner(
            rules = rules, snapshots = snapshots, eligibleForWildcard = { false }, env = { MatchEnv(limits = it.defaults.capture) },
            executor = ActionExecutor({ feed }, actuator, RandomSource.withSeed(5), hub.state, hub::dispatch, log, clicker),
            budget = budget, tickRandom = RandomSource.withSeed(5), clock = clock,
            popups = PopupHandler(rules.globalPopups, clicker, actuator, PopupSampleSink.NONE, hub.state, hub::dispatch, log),
            log = log,
        )
    }

    private fun TestScope.runFor(rig: Rig, ms: Long) {
        launch { rig.runner.run() }
        launch { delay(ms); rig.hub.dispatch(RunEvent.Stop) }
        advanceUntilIdle()
    }

    private fun rule(actions: String, extra: String = "") = """
        { "schema": 1, "id": "t", "name": "t", "version": "1", "packages": ["${UiKit.APP}"] $extra,
          "tasks": [ { "id": "t", "scenes": ["center", "other"] } ],
          "scenes": [
            { "id": "center", "priority": 10, "match": { "exists": { "text": "日常任务" } }, "actions": $actions },
            { "id": "other", "actions": [ { "wait": [1, 1] } ] }
          ] }
    """

    /** 任务中心：两行任务，各有“去完成”。 */
    private fun taskCenter(second: String = "签到领金币") = UiKit.snap(node(kids = arrayOf(
        node(text = "日常任务", b = box(40, 300, 400, 380)),
        node(cls = "android.widget.LinearLayout", b = box(0, 800, 1080, 900), kids = arrayOf(
            node(text = "看广告领100金币", b = box(40, 820, 600, 880)),
            node(cls = "android.widget.Button", text = "去完成", b = box(800, 820, 1040, 880), clickable = true),
        )),
        node(cls = "android.widget.LinearLayout", b = box(0, 1000, 1080, 1100), kids = arrayOf(
            node(text = second, b = box(40, 1020, 600, 1080)),
            node(cls = "android.widget.Button", text = "去完成", b = box(800, 1020, 1040, 1080), clickable = true),
        )),
    )))

    @Test fun `tap uses the selector with nearest, then the next action runs on a fresh snapshot`() = runTest {
        val rig = Rig(this, rule("""[ { "tap": { "text": "去完成", "nearest": { "textContains": "签到" } } }, { "wait": [2, 2] }, { "home": true }, { "launch": true } ]""")) { taskCenter() }
        runFor(rig, 5_000)
        assertEquals("每轮：tap → 等 2 s → home → launch", listOf("tap 0/2/1", "home", "launch[${UiKit.APP}]"), rig.calls.take(3))
        assertTrue(rig.logs.any { it.startsWith("tap (scene)") && "0/2/1" in it })
        assertTrue("日志不含页面文字", rig.logs.none { "签到" in it || "去完成" in it })
        assertEquals(RunState.Stopped, rig.hub.state.value)
    }

    @Test fun `optional tap is skipped when missing, a required one ends the sequence and idles`() = runTest {
        val rig = Rig(this, rule("""[ { "tap": { "text": "不存在" }, "optional": true }, { "tap": { "text": "也不存在" } }, { "back": true } ]""")) { taskCenter() }
        runFor(rig, 10_000)
        assertTrue("必需的 tap 找不到：不执行后面的 back", "back" !in rig.calls)
        assertTrue(rig.taps.isEmpty())
        val ticks = rig.logs.count { it.startsWith("tick ") }
        assertTrue("找不到目标时按 tickMs 空转，不会忙等：$ticks 轮", ticks in 10..21)
        assertTrue(rig.logs.any { it == "tap target not found (optional, skipped)" })
        assertEquals(RunState.Stopped, rig.hub.state.value)
    }

    @Test fun `a forbidden target is never tapped and pauses with the blocked text`() = runTest {
        val rig = Rig(this, rule("""[ { "tap": { "text": "去完成", "nearest": { "textContains": "下载" } } } ]""")) { taskCenter(second = "下载App领金币") }
        launch { rig.runner.run() }
        advanceUntilIdle()
        assertTrue(rig.taps.isEmpty())
        assertEquals(RunState.AutoPaused(AutoPauseReason.SAFETY_BLOCKED), rig.hub.state.value)
        assertEquals("已拦截：下载App领金币", rig.issue)
        assertTrue(rig.logs.any { it.startsWith("tap BLOCKED") && "word=下载" in it && "领金币" !in it })
        rig.hub.dispatch(RunEvent.Stop)
    }

    @Test fun `a rule that taps in a tight loop is stopped by the click rate limit`() = runTest {
        val rig = Rig(this, rule("""[ { "tap": { "text": "去完成" } } ]""")) { taskCenter() }
        launch { rig.runner.run() }
        advanceUntilIdle()
        assertEquals(ClickSafety.RATE_MAX, rig.taps.size)
        assertTrue("8 次点击都在 10 秒内", rig.taps.last().first - rig.taps.first().first < ClickSafety.RATE_WINDOW_MS)
        assertEquals(RunState.AutoPaused(AutoPauseReason.CLICK_RATE), rig.hub.state.value)
        rig.hub.dispatch(RunEvent.Stop)
    }

    @Test fun `popups are handled before the scene, then the scene continues`() = runTest {
        val popup = UiKit.snap(
            UiKit.window(taskCenter().index().windows.single().root!!),
            UiKit.window(node(cls = "android.widget.FrameLayout", b = box(90, 800, 990, 1600), kids = arrayOf(
                node(text = "发现新版本", b = box(140, 840, 940, 920)),
                node(cls = "android.widget.Button", text = "以后再说", b = box(140, 1450, 520, 1550), clickable = true),
            )), id = 2, layer = 1, b = box(90, 800, 990, 1600)),
        )
        val rig = Rig(this, rule("""[ { "tap": { "text": "去完成", "index": -1 } }, { "wait": [3, 3] } ]""")) { i -> if (i == 0) popup else taskCenter() }
        runFor(rig, 5_000)
        assertEquals("先关弹窗（窗口 2 的“以后再说”），再做场景动作", listOf(2, 1), rig.taps.take(2).map { it.second.windowId })
        assertEquals("0/1", rig.taps[0].second.nodePath)
        assertEquals("0/2/1", rig.taps[1].second.nodePath)
        assertTrue("关弹窗后等一个间隔（500～900 ms）再看", rig.taps[1].first - rig.taps[0].first in 500..900)
    }
}
