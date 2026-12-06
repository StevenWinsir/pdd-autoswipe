package com.pddhelper.autoswipe.rules

import com.pddhelper.autoswipe.automation.EngineTestKit
import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 规则解析与校验（第 7 轮验收：合法样例通过；缺字段、正则错误、引用不存在的场景各报出明确错误）。 */
class RuleParserTest {

    /** 第 7 轮能力范围内的完整合法样例（覆盖全部已支持的字段）。 */
    private val valid = """
        {
          "_comment": "注释键会被忽略",
          "schema": 1,
          "id": "example.video.lite",
          "name": "示例视频极速版",
          "version": "2026.12.05",
          "packages": ["com.example.video.lite"],
          "appVersionHint": "≥ 12.3",
          "defaults": { "tickMs": [500, 900], "allowLandscape": false, "capture": { "maxDepth": 20, "maxNodes": 800 } },
          "tasks": [ { "id": "feed", "name": "刷视频", "scenes": ["ad_playing", "video_feed"] } ],
          "scenes": [
            {
              "id": "video_feed",
              "priority": 10,
              "match": { "all": [
                { "exists": { "id": "*:id/video_container" } },
                { "not": { "exists": { "editable": true } } }
              ]},
              "actions": [ { "swipeFeed": { "profile": "快速" } } ]
            },
            {
              "id": "ad_playing",
              "priority": 30,
              "allowLandscape": true,
              "match": { "any": [
                { "activity": "*RewardVideoActivity" },
                { "exists": { "textRegex": "\\d+\\s*[sS秒]", "cls": "TextView" } },
                { "exists": { "textAny": ["奖励已发放", "领取成功"], "clickable": false } },
                { "exists": { "desc": "关闭", "descRegex": "^关", "textContains": "x", "text": "x", "scrollable": false } }
              ]},
              "actions": [ { "wait": [0.8, 2.0] }, { "back": true } ]
            }
          ],
          "popups": [],
          "recovery": { "unknownSceneMaxS": 20, "sameSceneMaxRepeat": 6 }
        }
    """.trimIndent()

    private fun errors(json: String, ctx: RuleContext = RuleContext()): List<RuleIssue> = when (val r = RuleParser.parse(json, ctx)) {
        is RuleParseResult.Ok -> fail("应当校验失败，却通过了：${r.rule.id}").let { emptyList() }
        is RuleParseResult.Failed -> r.errors
    }

    private fun List<RuleIssue>.assertHas(path: String, fragment: String) {
        assertTrue("应报出 $path：…$fragment…；实际：$this", any { it.path == path && fragment in it.message })
    }

    /** 在合法样例上做一处文字替换。 */
    private fun mutate(from: String, to: String): String {
        check(from in valid) { "样例里没有：$from" }
        return valid.replace(from, to)
    }

    @Test
    fun `valid sample parses into the expected model`() {
        val r = EngineTestKit.parseOk(valid, RuleContext(knownProfiles = setOf("快速", "放松")))
        assertEquals("example.video.lite", r.id)
        assertEquals(listOf("com.example.video.lite"), r.packages)
        assertEquals(500L..900L, r.defaults.tickMs)
        assertEquals(CaptureLimits(20, 800), r.defaults.capture)
        assertEquals(listOf("ad_playing", "video_feed"), r.scenesOf(r.defaultTask).map { it.id })
        val feed = r.scene("video_feed")!!
        assertEquals(RuleAction.SwipeFeed("快速"), feed.actions.single())
        val all = feed.match as Condition.All
        assertEquals("*:id/video_container", (all.items[0] as Condition.Exists).selector.id)
        assertTrue(all.items[1] is Condition.Not)
        val ad = r.scene("ad_playing")!!
        assertEquals(true, ad.allowLandscape)
        assertEquals(listOf(RuleAction.Wait(0.8, 2.0), RuleAction.Back), ad.actions)
        assertEquals(Condition.Activity("*RewardVideoActivity"), (ad.match as Condition.AnyOf).items[0])
    }

    @Test
    fun `builtin rule files are valid`() {
        val set = RuleRepository.parseAll(EngineTestKit.builtinSources())
        assertTrue("内置规则不应有错误：${set.failures}", set.failures.isEmpty())
        val any = set.byId(RuleRepository.ANY_VIDEO)
        assertNotNull(any)
        assertTrue(any!!.isWildcard)
        val pdd = set.byId(RuleRepository.PDD_VIDEO)!!
        assertEquals(listOf(EngineTestKit.PDD), pdd.packages)
        assertEquals("拼多多规则沿用 v1 的采集限量", CaptureLimits.LEGACY.maxDepth, pdd.defaults.capture.maxDepth)
        assertEquals(CaptureLimits.LEGACY.maxNodes, pdd.defaults.capture.maxNodes)
        // 每个场景都只做 swipeFeed（第 7 轮行为不变：上滑能力全部由内置规则驱动）
        for (r in set.rules) for (s in r.scenes) assertEquals(listOf(RuleAction.SwipeFeed()), s.actions)
    }

    @Test
    fun `missing required fields are reported with their paths`() {
        val e = errors(mutate("\"id\": \"example.video.lite\",", "").replace("\"name\": \"刷视频\", ", "").replace("\"actions\": [ { \"wait\": [0.8, 2.0] }, { \"back\": true } ]", "\"x\": 1"))
        e.assertHas("id", "缺少必填字段")
        e.assertHas("scenes[1].actions", "缺少必填字段")
        e.assertHas("scenes[1].x", "未知字段")
    }

    @Test
    fun `bad regex is reported`() {
        val e = errors(mutate("\"textRegex\": \"\\\\d+\\\\s*[sS秒]\"", "\"textRegex\": \"(\\\\d+\""))
        e.assertHas("scenes[1].match.any[1].exists.textRegex", "正则表达式无法编译")
    }

    @Test
    fun `reference to a missing scene is reported`() {
        val e = errors(mutate("\"scenes\": [\"ad_playing\", \"video_feed\"]", "\"scenes\": [\"ad_playing\", \"video_fed\"]"))
        e.assertHas("tasks[0].scenes[1]", "不存在的场景：video_fed")
    }

    @Test
    fun `all errors are listed at once`() {
        val bad = mutate("\"schema\": 1", "\"schema\": 2")
            .replace("\"textRegex\": \"\\\\d+\\\\s*[sS秒]\"", "\"textRegex\": \"[\"")
            .replace("\"scenes\": [\"ad_playing\", \"video_feed\"]", "\"scenes\": [\"nope\"]")
        val e = errors(bad)
        e.assertHas("schema", "不支持的规则版本 2")
        e.assertHas("scenes[1].match.any[1].exists.textRegex", "正则")
        e.assertHas("tasks[0].scenes[0]", "不存在的场景：nope")
        assertTrue("至少 3 处：$e", e.size >= 3)
    }

    @Test
    fun `unsupported features in this round are rejected explicitly, not ignored`() {
        // 第 8 轮起 tap/popups/region 已支持（见 RuleParserRound8Test）；仍未支持的第 9/12 轮功能必须明确报错
        val e = errors(
            mutate("{ \"back\": true }", "{ \"tap\": { \"text\": \"关闭\" }, \"expect\": [\"video_feed\"] }")
                .replace("{ \"wait\": [0.8, 2.0] }", "{ \"waitCountdown\": { \"maxS\": 90 } }")
                .replace("{ \"activity\": \"*RewardVideoActivity\" }", "{ \"counter\": { \"name\": \"ad\", \"lt\": 3 } }")
                .replace("\"cls\": \"TextView\"", "\"preset\": \"ocr:领取\"")
                .replace("\"name\": \"刷视频\",", "\"name\": \"刷视频\", \"budget\": { \"minutes\": 30 }, \"entry\": [ { \"launch\": true } ],"),
        )
        e.assertHas("scenes[1].actions[1].expect", "第 9 轮")
        e.assertHas("scenes[1].actions[0].waitCountdown", "第 9 轮")
        e.assertHas("scenes[1].match.any[0].counter", "第 9 轮")
        e.assertHas("scenes[1].match.any[1].exists.preset", "第 12 轮")
        e.assertHas("tasks[0].budget", "第 9 轮")
        e.assertHas("tasks[0].entry", "第 9 轮")
    }

    @Test
    fun `packages must be present and must not target system ui, launchers or this app`() {
        errors(mutate("\"packages\": [\"com.example.video.lite\"]", "\"packages\": []")).assertHas("packages", "至少需要一个包名")
        for (sys in listOf("android", "com.android.settings", "com.android.systemui", "com.google.android.permissioncontroller", "com.miui.home", "com.pddhelper.autoswipe")) {
            errors(mutate("\"com.example.video.lite\"", "\"$sys\"")).assertHas("packages[0]", "系统界面")
        }
    }

    @Test
    fun `ids must be unique and tasks need scenes`() {
        errors(mutate("\"id\": \"ad_playing\"", "\"id\": \"video_feed\"")).assertHas("scenes", "场景 id 重复：video_feed")
        errors(mutate("\"scenes\": [\"ad_playing\", \"video_feed\"]", "\"scenes\": []")).assertHas("tasks[0].scenes", "至少需要一个场景")
    }

    @Test
    fun `selectors must not be empty and presets must be known`() {
        errors(mutate("{ \"exists\": { \"editable\": true } }", "{ \"exists\": { } }")).assertHas("scenes[0].match.all[1].not.exists", "空选择器")
        errors(mutate("{ \"exists\": { \"editable\": true } }", "{ \"exists\": { \"preset\": \"learned:douyin\" } }"))
            .assertHas("scenes[0].match.all[1].not.exists.preset", "未知预设")
        errors(mutate("{ \"exists\": { \"editable\": true } }", "{ \"exists\": { \"preset\": \"learned:pdd_video\", \"text\": \"x\" } }"))
            .assertHas("scenes[0].match.all[1].not.exists.preset", "不能与其他选择器字段组合")
        errors(mutate("{ \"exists\": { \"editable\": true } }", "{ \"exists\": { \"preset\": \"ocr:领取\" } }"))
            .assertHas("scenes[0].match.all[1].not.exists.preset", "第 12 轮")
    }

    @Test
    fun `swipeFeed profile must exist when profiles are known`() {
        errors(valid, RuleContext(knownProfiles = setOf("放松"))).assertHas("scenes[0].actions[0].swipeFeed.profile", "不存在的方案：快速")
        EngineTestKit.parseOk(valid) // 不提供方案列表时不检查
    }

    @Test
    fun `wait range, tickMs and capture limits are bounded`() {
        errors(mutate("{ \"wait\": [0.8, 2.0] }", "{ \"wait\": [3, 1] }")).assertHas("scenes[1].actions[0].wait", "最小值不能大于最大值")
        errors(mutate("{ \"wait\": [0.8, 2.0] }", "{ \"wait\": [0, 1] }")).assertHas("scenes[1].actions[0].wait", "大于 0")
        errors(mutate("\"tickMs\": [500, 900]", "\"tickMs\": [10, 900]")).assertHas("defaults.tickMs", "100～10000")
        errors(mutate("\"maxNodes\": 800", "\"maxNodes\": 99999")).assertHas("defaults.capture.maxNodes", "10～5000")
    }

    @Test
    fun `actions must have exactly one known type`() {
        errors(mutate("{ \"back\": true }", "{ \"back\": true, \"wait\": 1 }")).assertHas("scenes[1].actions[1]", "只能有一种类型")
        errors(mutate("{ \"back\": true }", "{ \"jump\": true }")).assertHas("scenes[1].actions[1].jump", "未知动作")
        errors(mutate("{ \"back\": true }", "{ \"back\": true, \"optional\": true }")).assertHas("scenes[1].actions[1].optional", "只有 tap")
    }

    @Test
    fun `invalid json and wrong types give a clear error`() {
        assertTrue(errors("{ not json").single().message.startsWith("不是合法的 JSON"))
        errors("[]").assertHas("", "应为对象")
        errors(mutate("\"priority\": 10", "\"priority\": \"high\"")).assertHas("scenes[0].priority", "应为整数")
        errors(mutate("\"id\": \"video_feed\"", "\"id\": \"video feed\"")).assertHas("scenes[0].id", "只能包含")
    }

    @Test
    fun `unreferenced scenes produce a warning only`() {
        val r = RuleParser.parse(mutate("\"scenes\": [\"ad_playing\", \"video_feed\"]", "\"scenes\": [\"video_feed\"]"))
        r as RuleParseResult.Ok
        assertTrue(r.warnings.any { it.path == "scenes[1]" && "没有被任何任务使用" in it.message })
    }

    @Test
    fun `repository keeps the first rule of a duplicated id and skips helper files`() {
        val set = RuleRepository.parseAll(mapOf("a.json" to valid, "b.json" to valid, "_global_popups.json" to "{}", "notes.txt" to "x"))
        assertEquals(1, set.rules.size)
        assertEquals(setOf("b.json"), set.failures.keys)
        assertEquals("example.video.lite", set.select("com.example.video.lite", eligibleForWildcard = false)?.id)
        assertEquals(null, set.select("com.other", eligibleForWildcard = true))
    }
}
