package com.pddhelper.autoswipe.rules

import com.pddhelper.autoswipe.automation.EngineTestKit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 第 9 轮规则字段：剩余动作、tap.expect、counter/elapsedS 条件、任务 entry/budget、场景 popups 开关。 */
class RuleParserRound9Test {

    private fun rule(scenes: String, tasks: String = """[ { "id": "t", "scenes": ["a", "b"] } ]""") = """
        { "schema": 1, "id": "r9", "name": "r9", "version": "1", "packages": ["com.example.app"],
          "tasks": $tasks, "scenes": $scenes }
    """

    private val twoScenes = """[
        { "id": "a", "priority": 10, "match": { "all": [ { "counter": { "name": "ad", "lt": 5 } }, { "elapsedS": { "gte": 2 } } ] },
          "actions": [
            { "tap": { "text": "去领取" }, "expect": ["b"], "timeoutS": 6 },
            { "swipe": { "dir": "up", "distancePct": 35 } },
            { "waitUntil": { "cond": { "exists": { "text": "完成" } }, "timeoutS": 30, "onTimeout": "continue" } },
            { "waitCountdown": { "textRegex": "(\\d+)s", "extraS": [1, 2], "maxS": 60 } },
            { "count": "ad" },
            { "ifExists": { "cond": { "exists": { "text": "x" } }, "then": [ { "back": true } ], "else": [ { "finishTask": true } ] } },
            { "repeat": { "times": 3, "do": [ { "wait": [1, 2] } ] } },
            { "repeat": { "until": { "exists": { "text": "y" } }, "do": [ { "swipe": { "dir": "left" } } ] } }
          ] },
        { "id": "b", "allowLandscape": true, "popups": false, "actions": [ { "wait": [1, 1] } ] }
    ]"""

    private fun errors(json: String): List<RuleIssue> = when (val r = RuleParser.parse(json)) {
        is RuleParseResult.Ok -> fail("应当校验失败").let { emptyList() }
        is RuleParseResult.Failed -> r.errors
    }

    private fun List<RuleIssue>.assertHas(path: String, fragment: String) =
        assertTrue("应报出 $path：…$fragment…；实际：$this", any { it.path == path && fragment in it.message })

    @Test fun `all round 9 actions and conditions parse into the model`() {
        val r = EngineTestKit.parseOk(rule(twoScenes, """[ { "id": "t", "name": "看广告",
            "entry": [ { "launch": true }, { "tap": { "text": "赚钱" }, "optional": true } ],
            "budget": { "counter": "ad", "dailyMax": 10, "minutes": [30, 40] }, "scenes": ["a", "b"] } ]"""))
        val a = r.scene("a")!!
        assertEquals(Condition.All(listOf(Condition.Counter("ad", lt = 5), Condition.ElapsedS(gte = 2.0))), a.match)
        val acts = a.actions
        assertEquals(TapExpect(listOf("b"), 6.0), (acts[0] as RuleAction.Tap).expect)
        assertEquals(RuleAction.Swipe(SwipeDir.UP, 35.0), acts[1])
        assertEquals(OnTimeout.CONTINUE, (acts[2] as RuleAction.WaitUntil).onTimeout)
        val wc = acts[3] as RuleAction.WaitCountdown
        assertEquals(60.0, wc.maxS, 0.0)
        assertEquals(1.0..2.0, wc.extraS)
        assertEquals(RuleAction.Count("ad"), acts[4])
        assertEquals(listOf(RuleAction.FinishTask), (acts[5] as RuleAction.IfExists).otherwise)
        assertEquals(3, (acts[6] as RuleAction.Repeat).times)
        assertEquals(RuleAction.Swipe(SwipeDir.LEFT, 40.0), (acts[7] as RuleAction.Repeat).body.single())
        val b = r.scene("b")!!
        assertEquals(true, b.allowLandscape)
        assertFalse(b.interceptPopups)
        val t = r.tasks.single()
        assertEquals(listOf(RuleAction.Launch, RuleAction.Tap(Selector(text = "赚钱"), optional = true)), t.entry)
        assertEquals(TaskBudget(30.0..40.0, "ad", 10), t.budget)
        assertTrue(r.canClick)
    }

    @Test fun `cross references and limits are validated`() {
        val e = errors(rule("""[
            { "id": "a", "match": { "counter": { "name": "nope", "gte": 1 } }, "actions": [
                { "tap": { "text": "x" }, "expect": ["missing"] },
                { "waitUntil": { "cond": { "exists": { "text": "x" } } } },
                { "waitCountdown": { } },
                { "repeat": { "do": [ { "wait": [1, 1] } ] } },
                { "repeat": { "times": 51, "do": [ { "wait": [1, 1] } ] } },
                { "wait": [1, 1], "timeoutS": 3 },
                { "back": true, "expect": ["a"] },
                { "swipe": { "dir": "sideways" } },
                { "count": "bad name" }
            ] },
            { "id": "b", "actions": [ { "wait": [1, 1] } ] }
        ]""", """[ { "id": "t", "entry": [ { "swipeFeed": {} } ], "budget": { "counter": "ad" }, "scenes": ["a", "b"] } ]"""))
        e.assertHas("scenes[0].match.counter.name", "没有任何 count 动作产生的计数器：nope")
        e.assertHas("scenes[0].actions[0].expect[0]", "不存在的场景：missing")
        e.assertHas("scenes[0].actions[1].waitUntil.timeoutS", "必须有超时")
        e.assertHas("scenes[0].actions[2].waitCountdown.maxS", "必须有上限")
        e.assertHas("scenes[0].actions[3].repeat", "times 与 until 必须二选一")
        e.assertHas("scenes[0].actions[4].repeat.times", "1～50")
        e.assertHas("scenes[0].actions[5].timeoutS", "只能与 expect 一起使用")
        e.assertHas("scenes[0].actions[6].expect", "只有 tap 动作可以带 expect")
        e.assertHas("scenes[0].actions[7].swipe.dir", "up / down / left / right")
        e.assertHas("scenes[0].actions[8].count", "计数器名")
        e.assertHas("tasks[0].entry[0].swipeFeed", "任务入口里不能用")
        e.assertHas("tasks[0].budget", "counter 与 dailyMax 需要同时给出")
    }

    @Test fun `wildcard rules may not click in entries either`() {
        val json = """{ "schema": 1, "id": "w", "name": "w", "version": "1", "packages": ["*"],
            "tasks": [ { "id": "t", "entry": [ { "launch": true } ], "scenes": ["s"] } ],
            "scenes": [ { "id": "s", "actions": [ { "swipeFeed": {} } ] } ] }"""
        errors(json).assertHas("packages", "通配规则")
    }

    @Test fun `built in rules are valid, swipe rules stay opt-out and click rules are opt-in`() {
        val set = EngineTestKit.builtinRules()
        assertTrue(set.failures.isEmpty())
        assertFalse(set.byId("builtin.any_video")!!.canClick)
        assertFalse(set.byId("builtin.pdd_video")!!.canClick)
        assertEquals(setOf("builtin.douyin_lite", "builtin.kuaishou_lite"), set.optIn.map { it.id }.toSet())
        // 停用时该 App 退回通配规则（v1.1 上滑）
        assertEquals("builtin.any_video", set.select("com.ss.android.ugc.aweme.lite", true) { !it.canClick }?.id)
        assertEquals("builtin.douyin_lite", set.select("com.ss.android.ugc.aweme.lite", true)?.id)
    }
}
