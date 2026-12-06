package com.pddhelper.autoswipe.automation.plan

import com.pddhelper.autoswipe.automation.EngineTestKit
import com.pddhelper.autoswipe.automation.runner.CounterStore
import com.pddhelper.autoswipe.automation.runner.RunContext
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.stats.AppStat
import com.pddhelper.autoswipe.stats.AppStatCodec
import com.pddhelper.autoswipe.stats.AppStatsAggregate
import com.pddhelper.autoswipe.stats.AppStatsTracker
import com.pddhelper.autoswipe.stats.AppVersionCheck
import com.pddhelper.autoswipe.stats.DailyMetrics
import com.pddhelper.autoswipe.stats.EndCause
import com.pddhelper.autoswipe.stats.HealthMetric
import com.pddhelper.autoswipe.stats.RuleHealth
import com.pddhelper.autoswipe.stats.SessionCodec
import com.pddhelper.autoswipe.stats.SessionRecord
import com.pddhelper.autoswipe.service.foreground.PlanSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 第 11 轮：计划数据（编码/检查/派生）、计划进度、按 App 统计、规则健康度、版本提示。 */
class PlanAndStatsTest {
    private val rules = EngineTestKit.builtinRules()
    private val douyin = rules.byId("builtin.douyin_lite")!!
    private val pdd = rules.byId("builtin.pdd_video")!!

    // ------------------------------------------------------------ 计划

    @Test fun `plan codec round trip, special ids, defaults and corrupt lines`() {
        val p = DayPlan(
            listOf(
                PlanItem("p1", "builtin.douyin_lite", "reward_ads", maxCount = 5),
                PlanItem("p2", "user.a|b c", "任务 1", enabled = false, minutes = 10.0..20.5),
            ),
            gapS = 3.0..9.0, skipUnhealthy = false,
        )
        assertEquals(p, DayPlanCodec.decode(DayPlanCodec.encode(p)))
        assertEquals(DayPlan(), DayPlanCodec.decode(null))
        val text = DayPlanCodec.encode(p) + "\nitem|x|y\nitem|p3|r|t|maybe||||\nitem|p1|dup|t|true||||\ngarbage"
        assertEquals("损坏的行与重复 id 丢弃", p.items, DayPlanCodec.decode(text).items)
    }

    @Test fun `plan editing - add, move, update, remove, new ids`() {
        var p = DayPlan()
        p = p.add(PlanItem(p.newItemId(), "a", "t"))
        p = p.add(PlanItem(p.newItemId(), "b", "t"))
        p = p.add(PlanItem(p.newItemId(), "c", "t"))
        assertEquals(listOf("p1", "p2", "p3"), p.items.map { it.id })
        assertEquals(listOf("a", "c", "b"), p.move("p3", -1).items.map { it.ruleId })
        assertEquals("越界不变", p, p.move("p1", -1))
        p = p.remove("p2")
        assertEquals("p2", p.newItemId())
        assertEquals(false, p.update(p.item("p1")!!.copy(enabled = false)).item("p1")!!.enabled)
        assertEquals(listOf("p3"), p.update(p.item("p1")!!.copy(enabled = false)).enabledItems.map { it.id })
    }

    @Test fun `plan check - finite budget, counters, ranges, wildcard, disabled`() {
        val ok = { _: com.pddhelper.autoswipe.rules.Rule -> true }
        assertTrue(PlanCheck.issues(PlanItem("1", douyin.id, "reward_ads"), douyin, ok).isEmpty())
        assertTrue("上滑任务要设时长", PlanCheck.issues(PlanItem("1", pdd.id, "feed"), pdd, ok).single().contains("没有时长或次数上限"))
        assertTrue(PlanCheck.issues(PlanItem("1", pdd.id, "feed", minutes = 5.0..10.0), pdd, ok).isEmpty())
        assertTrue("没有计数器不能设次数", PlanCheck.issues(PlanItem("1", pdd.id, "feed", minutes = 5.0..10.0, maxCount = 3), pdd, ok).single().contains("没有计数器"))
        assertTrue(PlanCheck.issues(PlanItem("1", douyin.id, "reward_ads", minutes = 10.0..5.0), douyin, ok).single().contains("时长"))
        assertTrue(PlanCheck.issues(PlanItem("1", douyin.id, "reward_ads", maxCount = 0), douyin, ok).single().contains("次数上限"))
        assertTrue(PlanCheck.issues(PlanItem("1", douyin.id, "nope"), douyin, ok).single().contains("没有任务"))
        assertTrue(PlanCheck.issues(PlanItem("1", "x", "y"), null, ok).single().contains("不存在"))
        assertTrue(PlanCheck.issues(PlanItem("1", "builtin.any_video", "feed", minutes = 1.0..2.0), rules.byId("builtin.any_video"), ok).single().contains("任意视频"))
        assertTrue(PlanCheck.issues(PlanItem("1", douyin.id, "reward_ads"), douyin) { false }.single().contains("未启用"))
        assertTrue(PlanCheck.planIssues(DayPlan(gapS = 20.0..5.0)).isNotEmpty())
        assertTrue(PlanCheck.planIssues(DayPlan()).isEmpty())
    }

    @Test fun `derive - only this task, item budget overrides, used time is subtracted`() {
        val d = PlanCheck.derive(douyin, PlanItem("1", douyin.id, "reward_ads", minutes = 10.0..20.0, maxCount = 4))!!
        assertEquals(listOf("reward_ads"), d.tasks.map { it.id })
        assertEquals(10.0..20.0, d.defaultTask.budget!!.minutes)
        assertEquals("ad_reward", d.defaultTask.budget!!.counter)
        assertEquals(4, d.defaultTask.budget!!.dailyMax)
        assertEquals("场景与弹窗原样保留", douyin.scenes, d.scenes)
        // 沿用任务自己的预算
        val own = PlanCheck.derive(douyin, PlanItem("1", douyin.id, "reward_ads"))!!.defaultTask.budget!!
        assertEquals(douyin.defaultTask.budget, own)
        // 用掉 12 分钟：剩 0.5～8 分钟（下限至少半分钟）；用掉 6 分钟：剩 4～14
        assertEquals(0.5..8.0, PlanCheck.derive(douyin, PlanItem("1", douyin.id, "reward_ads", minutes = 10.0..20.0), 12 * 60_000L)!!.defaultTask.budget!!.minutes)
        assertEquals(4.0..14.0, PlanCheck.derive(douyin, PlanItem("1", douyin.id, "reward_ads", minutes = 10.0..20.0), 6 * 60_000L)!!.defaultTask.budget!!.minutes)
        assertNull("时长用完", PlanCheck.derive(douyin, PlanItem("1", douyin.id, "reward_ads", minutes = 10.0..20.0), 20 * 60_000L))
        // 剩余不足半分钟时下限 = 上限
        val tail = PlanCheck.derive(pdd, PlanItem("1", pdd.id, "feed", minutes = 1.0..1.0), 50_000L)!!.defaultTask.budget!!.minutes!!
        assertEquals(tail.start, tail.endInclusive, 1e-9)
    }

    @Test fun `plan progress is per day, survives a reload and keeps 7 days`() {
        var day = LocalDate.of(2026, 12, 6)
        val store = CounterStore.Memory()
        val p = PlanProgress(store) { day }
        p.setUsed("p1", 95_500)
        p.setStatus("p1", ItemStatus.FAILED)
        p.setStatus("p2", ItemStatus.DONE)
        assertEquals(ItemProgress(ItemStatus.FAILED, 95_000), p.get("p1"))
        assertEquals(setOf("p1", "p2"), p.todayAll().keys)
        // 进程被杀后重开：同一份持久化数据
        assertEquals(ItemStatus.DONE, PlanProgress(store) { day }.get("p2").status)
        day = day.plusDays(1)
        assertEquals("新的一天从头开始", ItemProgress(), p.get("p1"))
        assertTrue(p.todayAll().isEmpty())
        p.setStatus("p1", ItemStatus.DONE)
        p.resetToday()
        assertNull(p.get("p1").status)
        assertEquals("重置今天不影响昨天", ItemStatus.FAILED, p.get("p1", LocalDate.of(2026, 12, 6)).status)
        day = day.plusDays(10)
        p.setStatus("p9", ItemStatus.DONE)
        assertTrue("超过 7 天的清掉", store.values.keys.none { it.startsWith("2026-12-06") })
    }

    @Test fun `plan summary for the end-of-plan notification`() {
        val r = { id: String, st: ItemStatus -> PlanItemReport(PlanItem(id, "r$id", "t"), "App$id", "任务$id", st) }
        assertEquals("完成 2 项，失败 1 项（App2 · 任务2），跳过 1 项", PlanSummary.text(listOf(r("1", ItemStatus.DONE), r("2", ItemStatus.FAILED), r("3", ItemStatus.DONE), r("4", ItemStatus.SKIPPED))))
        assertEquals("没有执行任何项", PlanSummary.text(emptyList()))
    }

    @Test fun `run context shows the plan position first`() {
        assertEquals("计划 2/3 · 抖音极速版 · 看广告 3/10 · ad_playing", RunContext("r", "抖音极速版", "t", "ad_playing", "看广告", progress = "3/10", plan = "计划 2/3").describe(null))
        assertEquals("项间等待时只有计划进度", "计划 2/3", RunContext(plan = "计划 2/3").describe(null))
        assertNull(RunContext().describe(null))
    }

    // ------------------------------------------------------------ 按 App 统计

    @Test fun `app stats attribute running time, counts, recoveries and pauses to the current app and task`() {
        val t = AppStatsTracker()
        val task = douyin.defaultTask
        val ptask = pdd.defaultTask
        t.onTick(douyin, task, "center", 1_000)
        t.onTick(douyin, task, "ad", 31_000)
        t.onCount(douyin, task, "ad_reward", 8)
        t.onAutoPause(AutoPauseReason.USER_TOUCH)
        t.onRecovery(douyin, task, 1)
        t.onRecovery(douyin, task, 3)
        t.onTick(douyin, task, null, 41_000)
        t.cut() // 项间等待
        t.onTick(pdd, ptask, "video_feed", 61_000)
        t.onTick(pdd, ptask, "video_feed", 91_000)
        t.setResult(pdd.id, pdd.name, ptask.id, ptask.name, ItemStatus.DONE)
        val s = t.snapshot().associateBy { it.key }
        val a = s.getValue("${douyin.id}/reward_ads")
        assertEquals(40_000, a.runningMs)
        assertEquals(mapOf("ad_reward" to 1), a.counts)
        assertEquals(mapOf(1 to 1, 3 to 1), a.recoveries)
        assertEquals(mapOf(AutoPauseReason.USER_TOUCH to 1), a.pauses)
        val b = s.getValue("${pdd.id}/feed")
        assertEquals("项间等待不计入", 30_000, b.runningMs)
        assertEquals(ItemStatus.DONE, b.result)
    }

    @Test fun `session codec - v2 with app stats round trips, v1 lines still decode, v1 is kept when there are no app stats`() {
        val apps = listOf(
            AppStat("builtin.douyin_lite", "抖音|极速;版~", "reward_ads", "看广告:领奖励,", 123_456, mapOf("ad_reward" to 3), mapOf(1 to 2, 3 to 1), mapOf(AutoPauseReason.LEFT_APP to 1), ItemStatus.DONE),
            AppStat("builtin.pdd_video", "拼多多", "feed", "刷视频", 60_000),
        )
        val r = SessionRecord(1, 2, "方案", swipes = 5, cause = EndCause.PLAN_DONE, apps = apps, planned = true)
        val line = SessionCodec.encode(r)
        assertTrue(line.startsWith("v2|"))
        assertEquals(r, SessionCodec.decode(line))
        val plain = SessionRecord(1, 2, "方案", swipes = 5, cause = EndCause.USER)
        assertTrue("没有明细的仍写 v1（旧版本能读）", SessionCodec.encode(plain).startsWith("v1|"))
        assertEquals(plain, SessionCodec.decode(SessionCodec.encode(plain)))
        assertEquals(plain, SessionCodec.decode("v1|1|2|%E6%96%B9%E6%A1%88|5|0|0|0|0|0|0|USER|"))
        assertEquals("损坏的明细条目丢弃", listOf(apps[1]), AppStatCodec.decode("x~y;" + AppStatCodec.encode(listOf(apps[1]))))
    }

    @Test fun `aggregate by app across runs`() {
        val a = AppStat("r1", "A", "t1", "任务1", 1000, mapOf("c" to 1), mapOf(3 to 1))
        val b = AppStat("r1", "A", "t2", "任务2", 5000)
        val c = AppStat("r2", "B", "t", "任务", 3000, pauses = mapOf(AutoPauseReason.USER_TOUCH to 2))
        val recs = listOf(SessionRecord(1, 2, "p", apps = listOf(a, c)), SessionRecord(3, 4, "p", apps = listOf(a.copy(runningMs = 500), b)))
        val sum = AppStatsAggregate.byApp(recs)
        assertEquals(listOf("r1", "r2"), sum.map { it.ruleId })
        assertEquals(6500, sum[0].runningMs)
        assertEquals(mapOf("c" to 2), sum[0].counts)
        assertEquals(mapOf(3 to 2), sum[0].recoveries)
        assertEquals(listOf("t2", "t1"), sum[0].tasks.map { it.taskId })
        assertEquals(2, sum[1].pauses)
    }

    // ------------------------------------------------------------ 健康度

    @Test fun `rule health - thresholds, 7-day window, flush`() {
        var day = LocalDate.of(2026, 12, 6)
        val store = CounterStore.Memory()
        val m = DailyMetrics(store) { day }
        assertFalse(RuleHealth.of(m, "r").hasData)
        assertTrue("没有数据算健康", RuleHealth.of(m, "r").healthy)
        repeat(100) { m.add("r", HealthMetric.TICKS) }
        repeat(95) { m.add("r", HealthMetric.MATCHED) }
        repeat(8) { m.add("r", HealthMetric.EXPECT_OK) }
        repeat(2) { m.add("r", HealthMetric.EXPECT_FAIL) }
        m.add("r", HealthMetric.L3)
        m.add("r", HealthMetric.UNKNOWN_POPUP)
        val h = RuleHealth.of(m, "r")
        assertTrue(h.warnings.toString(), h.healthy)
        assertEquals("近 7 天：命中率 95% · expect 失败 2/10 · L3 1 · L4 0 · 未知弹窗 1", h.summary())
        repeat(3) { m.add("r", HealthMetric.EXPECT_FAIL) }
        assertTrue("expect 失败率 5/13 > 30%", RuleHealth.of(m, "r").warnings.single().contains("没进入期望页面"))
        assertTrue("样本少（< 5 次）不判", RuleHealth(expectFail = 4).healthy)
        assertTrue(RuleHealth(ticks = 100, matched = 50).warnings.single().contains("认不出页面"))
        assertTrue("样本少（< 50 轮）不判命中率", RuleHealth(ticks = 40, matched = 0).healthy)
        assertTrue(RuleHealth(l4 = 2).warnings.single().contains("L4"))
        assertTrue(RuleHealth(l4 = 1).healthy)
        // 落盘、重开、7 天窗口
        assertTrue(store.values.isEmpty())
        m.flush()
        assertEquals(100, DailyMetrics(store) { day }.sum("r", HealthMetric.TICKS))
        day = day.plusDays(6)
        assertEquals("第 7 天仍在窗口内", 100, m.sum("r", HealthMetric.TICKS))
        day = day.plusDays(1)
        assertEquals(0, m.sum("r", HealthMetric.TICKS))
        m.add("r", HealthMetric.TICKS)
        m.flush()
        assertTrue("过期的键落盘时清掉", store.values.keys.none { it.startsWith("2026-12-06") })
    }

    // ------------------------------------------------------------ 版本提示

    @Test fun `app version notices`() {
        assertEquals("12.3", AppVersionCheck.minVersion("≥ 12.3"))
        assertEquals("12.3.1", AppVersionCheck.minVersion(">=12.3.1"))
        assertEquals("8", AppVersionCheck.minVersion("8+"))
        assertNull(AppVersionCheck.minVersion("未采样（草稿）"))
        assertNull(AppVersionCheck.minVersion(null))
        assertTrue(AppVersionCheck.compare("12.10", "12.9") > 0)
        assertEquals(0, AppVersionCheck.compare("12.3", "12.3.0"))
        assertTrue(AppVersionCheck.compare("12.3.0-beta", "12.4") < 0)

        assertNull("第一次见到：不提示", AppVersionCheck.notice("A", null, null, "1.0"))
        assertNull("没装：不提示", AppVersionCheck.notice("A", "≥ 2.0", "1.0", null))
        assertNull("没变：不提示", AppVersionCheck.notice("A", null, "1.0", "1.0"))
        assertTrue(AppVersionCheck.notice("A", null, "1.0", "1.1")!!.contains("从 1.0 更新到 1.1"))
        assertTrue(AppVersionCheck.notice("A", "≥ 2.0", null, "1.5")!!.contains("低于规则要求的 2.0"))
        assertNull("用户确认过这个版本：不再提示", AppVersionCheck.notice("A", "≥ 2.0", "1.5", "1.5"))
        assertNull(AppVersionCheck.notice("A", "≥ 2.0", null, "2.1"))
    }

    // ------------------------------------------------------------ 今日进度（主界面/计划页）

    @Test fun `plan rows show title, budget, today's counter, status, issues and health warnings`() {
        val plan = DayPlan(listOf(
            PlanItem("p1", douyin.id, "reward_ads", maxCount = 5),
            PlanItem("p2", pdd.id, "feed", minutes = 30.0..30.0),
            PlanItem("p3", pdd.id, "feed", enabled = false),
            PlanItem("p4", "gone", "x"),
        ))
        val progress = mapOf("p2" to ItemProgress(ItemStatus.DONE, 30 * 60_000L))
        val rows = com.pddhelper.autoswipe.app.ui.PlanRows.of(
            plan, rules, { progress[it] ?: ItemProgress() }, { _, _ -> 5 }, { true },
            { if (it.id == douyin.id) RuleHealth(l4 = 3) else RuleHealth() },
        )
        assertEquals("抖音极速版 · 看广告领奖励", rows[0].title.replace(Regex("（.*）"), ""))
        assertTrue(rows[0].budget, rows[0].budget.endsWith("今日上限 5 次"))
        assertEquals("ad_reward 5/5", rows[0].today)
        assertEquals("今日次数已满", rows[0].status)
        assertTrue(rows[0].done)
        assertTrue(rows[0].healthWarnings.single().contains("L4"))
        assertEquals("时长 30 分钟", rows[1].budget)
        assertEquals("已用 30 分钟", rows[1].today)
        assertEquals("已完成", rows[1].status)
        assertEquals("已停用", rows[2].status)
        assertTrue(rows[2].issues.single().contains("没有时长"))
        assertTrue(rows[3].issues.single().contains("不存在"))
        assertFalse(rows[3].done)
    }
}
