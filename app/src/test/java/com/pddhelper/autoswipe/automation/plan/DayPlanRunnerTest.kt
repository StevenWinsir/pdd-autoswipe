package com.pddhelper.autoswipe.automation.plan

import com.pddhelper.autoswipe.automation.EngineTestKit
import com.pddhelper.autoswipe.automation.FakeApp
import com.pddhelper.autoswipe.automation.FakeRewardApp
import com.pddhelper.autoswipe.automation.FakeTaskApp
import com.pddhelper.autoswipe.automation.perception.UiNode
import com.pddhelper.autoswipe.automation.perception.UiWindow
import com.pddhelper.autoswipe.automation.runner.CounterStore
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** 拼多多：任意页面都会被内置规则认成视频流或"其他页面"，动作都是 swipeFeed。 */
class FakePddApp : FakeApp(EngineTestKit.PDD) {
    override fun windows(): List<UiWindow> = listOf(window(EngineTestKit.pddVideoPage(), pkg))
    override fun onTap(label: String) = error("拼多多上滑规则不应点击：$label")
}

/** 一直坏掉的快手极速版：任何时候都是认不出的空白页（重启也不行）→ 恢复阶梯一路升到 L4。 */
class FakeBrokenTaskApp : FakeApp(FakeTaskApp.PKG) {
    override fun windows(): List<UiWindow> = listOf(window(page(UiNode("android.webkit.WebView", right = W, bottom = H)), pkg))
    override fun onTap(label: String) {}
}

/**
 * 第 11 轮验收：多 App 编排（[DayPlanRunner]）。真实内置规则 + 假手机（多个假 App）+ 虚拟时间。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DayPlanRunnerTest {
    private val douyin = FakeRewardApp.RULE
    private val kuaishou = FakeTaskApp.RULE
    private val pdd = "builtin.pdd_video"

    private fun item(id: String, rule: String, task: String, minutes: ClosedFloatingPointRange<Double>? = null, max: Int? = null, enabled: Boolean = true) =
        PlanItem(id, rule, task, enabled, minutes, max)

    @Test fun `three items where the second hits L4 - first and third complete, second fails, the plan ends normally`() = runTest {
        val reward = FakeRewardApp()
        val broken = FakeBrokenTaskApp()
        val video = FakePddApp()
        val plan = DayPlan(listOf(
            item("p1", douyin, "reward_ads"),
            item("p2", kuaishou, "browse"),
            item("p3", pdd, "feed", minutes = 1.0..1.0),
        ))
        val rig = PlanRig(
            MonotonicClock { testScheduler.currentTime }, listOf(reward, broken, video), plan,
            counterStore = CounterStore.Memory(mapOf("2026-12-06|$douyin|ad_reward" to 8)),
        )
        launch { rig.runner.run() }
        advanceUntilIdle()

        assertEquals(listOf(ItemStatus.DONE, ItemStatus.FAILED, ItemStatus.DONE), rig.reports.map { it.status })
        assertEquals(listOf("p1", "p2", "p3"), rig.reports.map { it.item.id })
        assertNotNull("全部处理完才算结束", rig.done)
        assertEquals("整体正常结束（任务完成 → 已停止），没有因为 L4 暂停", RunState.Stopped, rig.hub.state.value)
        // 第 1 项：领满今日 10 次
        assertEquals(10, rig.count(douyin, "ad_reward"))
        // 第 2 项：L4 放弃，记"规则可能失效"
        assertEquals(listOf(kuaishou to "browse"), rig.stale.map { it.first.id to it.second.id })
        assertTrue(rig.logs.any { it.startsWith("recovery L4 give up: rule $kuaishou task browse") })
        // 第 3 项：上滑 1 分钟
        assertTrue("拼多多上滑过", rig.device.events.count { it == "feed ${EngineTestKit.PDD}" } >= 3)
        assertTrue(rig.logs.any { it.startsWith("task feed finished (time budget)") })
        // 顺序：依次拉起三个 App（第 2 项的 L3 重启也会拉起快手），项间回桌面并等待 5～20 秒，全部完成后回桌面
        val launches = rig.device.launches().distinct()
        assertEquals(listOf(FakeRewardApp.PKG, FakeTaskApp.PKG, EngineTestKit.PDD), launches)
        val gaps = rig.logs.filter { it.startsWith("plan gap ") }.map { it.removePrefix("plan gap ").removeSuffix("ms").toLong() }
        assertEquals(2, gaps.size)
        assertTrue(gaps.toString(), gaps.all { it in 5_000..20_000 })
        assertEquals("最后回桌面", "home", rig.device.events.last())
        val firstKs = rig.device.events.indexOf("launch ${FakeTaskApp.PKG}")
        assertEquals("拉起下一项之前先回桌面", "home", rig.device.events[firstKs - 1])
        // 今日进度持久化
        assertEquals(ItemStatus.DONE, rig.progress.get("p1").status)
        assertEquals(ItemStatus.FAILED, rig.progress.get("p2").status)
        assertEquals(ItemStatus.DONE, rig.progress.get("p3").status)
        // 按 App / 按任务的统计
        val stats = rig.tracker.snapshot().associateBy { it.key }
        assertEquals(2, stats.getValue("$douyin/reward_ads").counts["ad_reward"])
        assertEquals(ItemStatus.FAILED, stats.getValue("$kuaishou/browse").result)
        assertEquals("L3 两次、L4 一次", mapOf(3 to 2, 4 to 1), stats.getValue("$kuaishou/browse").recoveries.filterKeys { it >= 3 })
        val pddMs = stats.getValue("$pdd/feed").runningMs
        assertTrue("拼多多运行约 1 分钟：$pddMs", pddMs in 50_000..70_000)
        assertTrue("快手不健康数据：L4 记入健康度", rig.health.sum(kuaishou, "l4") == 1)
        // 快手没点到"下载App领金币"
        assertTrue(broken.events.none { it == "tap 去完成" })
    }

    @Test fun `counters reset at midnight while the plan is running (virtual clock)`() = runTest {
        // 23:59:50 开始；第一次领奖在午夜之后完成 → 计入 12 月 7 日；本项今日上限 3 次 = 新的一天领 3 次
        val start = LocalDateTime.of(2026, 12, 6, 23, 59, 50)
        val today = { start.plusNanos(testScheduler.currentTime * 1_000_000).toLocalDate() }
        val store = CounterStore.Memory(mapOf("2026-12-06|$douyin|ad_reward" to 2))
        val rig = PlanRig(
            MonotonicClock { testScheduler.currentTime }, listOf(FakeRewardApp()),
            DayPlan(listOf(item("p1", douyin, "reward_ads", max = 3))),
            today = today, counterStore = store,
        )
        launch { rig.runner.run() }
        advanceUntilIdle()
        assertEquals("12 月 6 日的计数保持 2（没有被新一天的领奖加上去）", 2, store.values["2026-12-06|$douyin|ad_reward"])
        assertEquals("12 月 7 日从 0 开始，领满本项上限 3 次", 3, store.values["2026-12-07|$douyin|ad_reward"])
        assertEquals(LocalDate.of(2026, 12, 7), today())
        assertEquals(3, rig.count(douyin, "ad_reward"))
        assertEquals(ItemStatus.DONE, rig.progress.get("p1", LocalDate.of(2026, 12, 7)).status)
        assertNull(rig.progress.get("p1", LocalDate.of(2026, 12, 6)).status)
        assertEquals(RunState.Stopped, rig.hub.state.value)
    }

    @Test fun `yesterday's DONE does not skip today's item`() = runTest {
        val progress = CounterStore.Memory(mapOf(PlanProgress.key(LocalDate.of(2026, 12, 5), "p1", "status") to ItemStatus.DONE.ordinal + 1))
        val rig = PlanRig(
            MonotonicClock { testScheduler.currentTime }, listOf(FakePddApp()),
            DayPlan(listOf(item("p1", pdd, "feed", minutes = 0.5..0.5))), progressStore = progress,
        )
        launch { rig.runner.run() }
        advanceUntilIdle()
        assertEquals(listOf(EngineTestKit.PDD), rig.device.launches())
        assertEquals(ItemStatus.DONE, rig.progress.get("p1").status)
    }

    @Test fun `killed mid-plan and restarted the same day - done items are skipped, a half-done item runs only what is left, counters kept`() = runTest {
        val counters = CounterStore.Memory(mapOf("2026-12-06|$douyin|ad_reward" to 8))
        val progress = CounterStore.Memory()
        val plan = DayPlan(listOf(item("p1", douyin, "reward_ads"), item("p2", pdd, "feed", minutes = 2.0..2.0)))
        // 第一次：跑完第 1 项、第 2 项跑了约 70 秒后进程被杀（协程取消，期间每 30 秒保存一次已用时长）
        val first = PlanRig(MonotonicClock { testScheduler.currentTime }, listOf(FakeRewardApp(), FakePddApp()), plan, counterStore = counters, progressStore = progress)
        val job = launch { first.runner.run() }
        val saver = launch { while (true) { delay(30_000); first.runner.checkpoint() } }
        while (first.reports.isEmpty()) advanceTimeBy(1_000)
        while (first.device.fg != EngineTestKit.PDD) advanceTimeBy(1_000)
        advanceTimeBy(70_000)
        runCurrent()
        job.cancel(); saver.cancel()
        assertEquals(ItemStatus.DONE, first.progress.get("p1").status)
        assertNull(first.progress.get("p2").status)
        val used = first.progress.get("p2").usedMs
        assertTrue("已保存的时长：$used", used in 30_000..70_000)

        // 重开：用同一份持久化数据
        val video = FakePddApp()
        val second = PlanRig(MonotonicClock { testScheduler.currentTime }, listOf(FakeRewardApp(), video), plan, counterStore = counters, progressStore = progress)
        val t0 = testScheduler.currentTime
        launch { second.runner.run() }
        advanceUntilIdle()
        assertEquals("今日计数器保留", 10, second.count(douyin, "ad_reward"))
        assertEquals("已完成的第 1 项不再打开", listOf(EngineTestKit.PDD), second.device.launches())
        assertEquals(ItemStatus.DONE, second.reports.first().status)
        assertEquals("今日已完成", second.reports.first().note)
        val limit = second.logs.first { it.startsWith("task feed start limit=") }.removePrefix("task feed start limit=").removeSuffix("s").toLong()
        assertTrue("只跑剩下的时长：limit=$limit used=$used", kotlin.math.abs((120_000 - used) / 1000 - limit) <= 1)
        assertTrue(testScheduler.currentTime - t0 < 120_000)
        assertEquals(ItemStatus.DONE, second.progress.get("p2").status)
    }

    @Test fun `manual pause, leaving and coming back keep the plan position`() = runTest {
        val reward = FakeRewardApp()
        val rig = PlanRig(
            MonotonicClock { testScheduler.currentTime }, listOf(reward, FakePddApp()),
            DayPlan(listOf(item("p1", douyin, "reward_ads"), item("p2", pdd, "feed", minutes = 0.5..0.5))),
            counterStore = CounterStore.Memory(mapOf("2026-12-06|$douyin|ad_reward" to 7)),
        )
        launch { rig.runner.run() }
        // 第 1 项进行中：手动暂停 2 分钟（期间用户切到桌面又切回来），再继续
        while (rig.count(douyin, "ad_reward") < 8) advanceTimeBy(500)
        val launchesBefore = rig.device.launches().size
        rig.hub.dispatch(RunEvent.ManualPause)
        rig.device.fg = EngineTestKit.HOME
        advanceTimeBy(60_000)
        rig.device.fg = FakeRewardApp.PKG
        advanceTimeBy(60_000)
        rig.hub.dispatch(RunEvent.ManualResume)
        advanceUntilIdle()
        assertEquals(10, rig.count(douyin, "ad_reward"))
        // 计划拉起一次 + 任务入口自己的 launch 一次；暂停回来后不再重新拉起/重跑入口，直接到下一项
        assertEquals("第 1 项没有重新开始", listOf(EngineTestKit.PDD), rig.device.launches().drop(launchesBefore))
        assertEquals(1, rig.logs.count { it == "task reward_ads entry" })
        assertEquals(listOf(ItemStatus.DONE, ItemStatus.DONE), rig.reports.map { it.status })
        val stats = rig.tracker.snapshot().associateBy { it.key }
        assertTrue("暂停时间不计入运行时长", stats.getValue("$douyin/reward_ads").runningMs < 120_000)
    }

    @Test fun `items that cannot run are skipped with a reason, and unhealthy rules are skipped by default`() = runTest {
        val plan = DayPlan(listOf(
            item("a", "builtin.any_video", "feed", minutes = 1.0..1.0),
            item("b", pdd, "feed"), // 没有时长，会一直跑
            item("c", "nope", "x"),
            item("d", douyin, "reward_ads"),
            item("e", pdd, "feed", minutes = 0.2..0.2, enabled = false),
            item("f", kuaishou, "sign_in"),
        ))
        val rig = PlanRig(
            MonotonicClock { testScheduler.currentTime }, listOf(FakeRewardApp(), FakeTaskApp()), plan,
            healthy = { it.id != douyin },
            enabled = { it.id != kuaishou },
        )
        launch { rig.runner.run() }
        advanceUntilIdle()
        assertEquals(listOf("a", "b", "c", "d", "f"), rig.reports.map { it.item.id })
        assertTrue(rig.reports.all { it.status == ItemStatus.SKIPPED })
        val notes = rig.reports.associate { it.item.id to it.note!! }
        assertTrue(notes["a"], "任意视频" in notes.getValue("a"))
        assertTrue(notes["b"], "没有时长或次数上限" in notes.getValue("b"))
        assertTrue(notes["c"], "不存在" in notes.getValue("c"))
        assertTrue(notes["d"], "健康度" in notes.getValue("d"))
        assertTrue(notes["f"], "未启用" in notes.getValue("f"))
        assertTrue("一个都没打开", rig.device.launches().isEmpty())
        assertFalse("没打开过 App 就不回桌面", "home" in rig.device.events)
        assertEquals(RunState.Stopped, rig.hub.state.value)
    }

    @Test fun `an item whose daily count is already full is done without opening the app`() = runTest {
        val rig = PlanRig(
            MonotonicClock { testScheduler.currentTime }, listOf(FakeRewardApp(), FakePddApp()),
            DayPlan(listOf(item("p1", douyin, "reward_ads"), item("p2", pdd, "feed", minutes = 0.3..0.3)), skipUnhealthy = false),
            counterStore = CounterStore.Memory(mapOf("2026-12-06|$douyin|ad_reward" to 10)),
            healthy = { false },
        )
        launch { rig.runner.run() }
        advanceUntilIdle()
        assertEquals(listOf(ItemStatus.DONE, ItemStatus.DONE), rig.reports.map { it.status })
        assertTrue(rig.reports.first().note!!.startsWith("今日次数已满"))
        assertEquals("关闭“跳过不健康规则”时照常运行", listOf(EngineTestKit.PDD), rig.device.launches())
        assertTrue("第一个打开的 App 前面不等", rig.logs.none { it.startsWith("plan gap") })
    }

    @Test fun `a failed launch tells the user to open the app manually and continues once it is in front`() = runTest {
        val video = FakePddApp()
        val rig = PlanRig(MonotonicClock { testScheduler.currentTime }, listOf(video), DayPlan(listOf(item("p1", pdd, "feed", minutes = 0.3..0.3))), launchWorks = false)
        val runner = rig.runner
        launch { runner.run() }
        advanceTimeBy(10_000)
        assertNotNull(rig.issue)
        assertTrue(rig.issue!!.contains("请手动打开"))
        assertTrue("前台不是目标 App 时只空转", rig.device.events.none { it.startsWith("feed") })
        rig.device.fg = EngineTestKit.PDD // 用户手动打开
        advanceUntilIdle()
        assertTrue(rig.device.events.any { it.startsWith("feed") })
        assertEquals(ItemStatus.DONE, rig.progress.get("p1").status)
    }
}
