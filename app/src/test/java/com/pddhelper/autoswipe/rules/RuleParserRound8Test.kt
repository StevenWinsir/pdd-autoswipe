package com.pddhelper.autoswipe.rules

import com.pddhelper.autoswipe.automation.EngineTestKit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 第 8 轮的规则字段：tap/home/launch/optional、popups、选择器全部字段、全局弹窗库。 */
class RuleParserRound8Test {
    private fun rule(actions: String, popups: String = "[]", packages: String = "\"com.example.app\"") = """
        { "schema": 1, "id": "r", "name": "r", "version": "1", "packages": [$packages],
          "tasks": [ { "id": "t", "scenes": ["s"] } ],
          "scenes": [ { "id": "s", "actions": $actions } ],
          "popups": $popups }
    """

    private fun errors(json: String): List<RuleIssue> = when (val r = RuleParser.parse(json)) {
        is RuleParseResult.Ok -> fail("应当校验失败，却通过了").let { emptyList() }
        is RuleParseResult.Failed -> r.errors
    }

    private fun List<RuleIssue>.assertHas(path: String, fragment: String) =
        assertTrue("应报出 $path：…$fragment…；实际：$this", any { it.path == path && fragment in it.message })

    @Test fun `tap home launch and optional parse into the model`() {
        val r = EngineTestKit.parseOk(rule("""[
            { "tap": { "text": "去完成", "nearest": { "textContains": "签到" }, "index": 0 }, "optional": true },
            { "tap": { "any": [ { "textAny": ["关闭", "跳过"] }, { "preset": "closeIcon" } ] } },
            { "tap": { "id": "*:id/close", "region": [60, 0, 100, 30], "sizeMaxPct": 12, "inside": { "cls": "Dialog" }, "hasChild": { "cls": "ImageView" } } },
            { "home": true }, { "launch": {} }
        ]"""))
        val a = r.scenes.single().actions
        val t0 = a[0] as RuleAction.Tap
        assertTrue(t0.optional)
        assertEquals("去完成", t0.selector.text)
        assertEquals("签到", t0.selector.nearest?.textContains)
        assertEquals(0, t0.selector.index)
        val t1 = a[1] as RuleAction.Tap
        assertEquals(listOf("关闭", "跳过"), t1.selector.any!![0].textAny)
        assertEquals(Selector.PRESET_CLOSE_ICON, t1.selector.any!![1].preset)
        val t2 = (a[2] as RuleAction.Tap).selector
        assertEquals(PctRect(60.0, 0.0, 100.0, 30.0), t2.region)
        assertEquals(12.0, t2.sizeMaxPct!!, 0.0)
        assertEquals("Dialog", t2.inside?.cls)
        assertEquals("ImageView", t2.hasChild?.cls)
        assertEquals(RuleAction.Home, a[3])
        assertEquals(RuleAction.Launch, a[4])
    }

    @Test fun `point is a last-resort tap target with a warning`() {
        val r = RuleParser.parse(rule("""[ { "tap": { "point": [90, 8] } } ]""")) as RuleParseResult.Ok
        assertEquals(PctPoint(90.0, 8.0), (r.rule.scenes.single().actions.single() as RuleAction.Tap).selector.point)
        assertTrue(r.warnings.any { it.path == "scenes[0].actions[0].tap.point" && "坐标兜底" in it.message })
        errors(rule("""[ { "tap": { "point": [90, 8], "text": "x" } } ]""")).assertHas("scenes[0].actions[0].tap.point", "不能与其他字段组合")
        errors(rule("""[ { "tap": { "point": [120, 8] } } ]""")).assertHas("scenes[0].actions[0].tap.point", "0～100")
        errors(rule("""[ { "tap": { "point": [1, 2, 3] } } ]""")).assertHas("scenes[0].actions[0].tap.point", "[x, y]")
        // point 不能用在条件里
        errors(rule("""[ { "back": true } ]""").replace("\"actions\"", "\"match\": { \"exists\": { \"point\": [1, 1] } }, \"actions\""))
            .assertHas("scenes[0].match.exists.point", "只能用于 tap")
    }

    @Test fun `selector field values are validated`() {
        errors(rule("""[ { "tap": { "region": [60, 0, 40, 30] } } ]""")).assertHas("scenes[0].actions[0].tap.region", "左需小于右")
        errors(rule("""[ { "tap": { "region": [0, 0, 100] } } ]""")).assertHas("scenes[0].actions[0].tap.region", "四个")
        errors(rule("""[ { "tap": { "sizeMaxPct": 0, "cls": "ImageView" } } ]""")).assertHas("scenes[0].actions[0].tap.sizeMaxPct", "0～100")
        errors(rule("""[ { "tap": { "text": "x", "index": 99 } } ]""")).assertHas("scenes[0].actions[0].tap.index", "-50～50")
        errors(rule("""[ { "tap": { "index": 1 } } ]""")).assertHas("scenes[0].actions[0].tap", "空选择器")
        errors(rule("""[ { "tap": { "any": [] } } ]""")).assertHas("scenes[0].actions[0].tap.any", "非空")
        errors(rule("""[ { "tap": { "any": [ { "text": "a" } ], "text": "b" } } ]""")).assertHas("scenes[0].actions[0].tap.any", "单独使用")
        errors(rule("""[ { "tap": { "text": "a", "inside": { "point": [1, 1] } } } ]""")).assertHas("scenes[0].actions[0].tap.inside.point", "只能用于 tap")
        errors(rule("""[ { "tap": { "text": "a", "nearest": { "preset": "closeIcon" } } } ]""")).assertHas("scenes[0].actions[0].tap.nearest.preset", "参照")
        errors(rule("""[ { "tap": { "preset": "learned:pdd_video" } } ]""")).assertHas("scenes[0].actions[0].tap.preset", "只能用在 exists")
        errors(rule("""[ { "tap": { "txt": "a" } } ]""")).assertHas("scenes[0].actions[0].tap.txt", "未知字段")
        errors(rule("""[ { "home": false } ]""")).assertHas("scenes[0].actions[0].home", "true 或 {}")
    }

    @Test fun `popups need an id, a match and exactly one of tap or back`() {
        val r = EngineTestKit.parseOk(rule("""[ { "back": true } ]""", """[
            { "id": "upgrade", "match": { "exists": { "text": "发现新版本" } }, "tap": { "textAny": ["以后再说", "暂不更新"] } },
            { "id": "teen", "match": { "exists": { "textContains": "青少年" } }, "back": true }
        ]"""))
        assertEquals(listOf("upgrade", "teen"), r.popups.map { it.id })
        assertEquals(listOf("以后再说", "暂不更新"), r.popups[0].tap?.textAny)
        assertTrue(r.popups[1].back)
        errors(rule("""[ { "back": true } ]""", """[ { "id": "x", "tap": { "text": "关闭" } } ]""")).assertHas("popups[0].match", "缺少必填字段")
        errors(rule("""[ { "back": true } ]""", """[ { "id": "x", "match": { "exists": { "text": "a" } } } ]""")).assertHas("popups[0]", "二选一")
        errors(rule("""[ { "back": true } ]""", """[ { "id": "x", "match": { "exists": { "text": "a" } }, "tap": { "text": "b" }, "back": true } ]""")).assertHas("popups[0]", "二选一")
        errors(rule("""[ { "back": true } ]""", """[ { "id": "x", "match": { "exists": { "text": "a" } }, "back": true }, { "id": "x", "match": { "exists": { "text": "a" } }, "back": true } ]"""))
            .assertHas("popups", "弹窗 id 重复")
    }

    @Test fun `wildcard rules may not tap`() {
        errors(rule("""[ { "tap": { "text": "关闭" } } ]""", packages = "\"*\"")).assertHas("packages", "通配规则")
        errors(rule("""[ { "launch": true } ]""", packages = "\"*\"")).assertHas("packages", "通配规则")
        errors(rule("""[ { "back": true } ]""", """[ { "id": "x", "match": { "exists": { "text": "a" } }, "back": true } ]""", packages = "\"*\"")).assertHas("popups", "通配规则")
    }

    @Test fun `built in global popup library is valid and covers 15 to 30 dismiss texts`() {
        val set = EngineTestKit.builtinRules()
        assertTrue(set.globalPopupIssues.toString(), set.globalPopupIssues.isEmpty())
        val texts = set.globalPopups.flatMap { p -> p.tap?.textAny.orEmpty() + p.tap?.any.orEmpty().flatMap { listOfNotNull(it.desc) } }
        assertTrue("初版收录 15～30 条以上常见按钮文字：${texts.size}", texts.size >= 15)
        assertTrue(texts.containsAll(listOf("以后再说", "我知道了", "关闭", "跳过", "不感兴趣", "取消")))
        // 全局库里的按钮文字本身不能含禁点词（否则永远会被闸门拦下）
        texts.forEach { assertEquals(it, null, com.pddhelper.autoswipe.automation.safety.ClickSafety.findForbidden(it)) }
        // 内置上滑规则关闭了全局弹窗库，保持 v1 行为（第 9 轮的任务规则会点击，使用全局弹窗库）
        assertTrue(set.rules.filter { !it.canClick }.none { it.defaults.globalPopups })
    }

    @Test fun `global popup file errors are reported, not ignored`() {
        val bad = RuleParser.parseGlobalPopups("""{ "schema": 2, "version": "1", "popups": [ { "id": "a", "tap": { } }, { "id": "b" } ] }""")
        assertTrue(bad.popups.isEmpty())
        bad.errors.assertHas("schema", "不支持的弹窗库版本")
        bad.errors.assertHas("popups[0].tap", "空选择器")
        bad.errors.assertHas("popups[1]", "二选一")
        val set = RuleRepository.parseAll(mapOf(RuleRepository.GLOBAL_POPUPS_FILE to "{ nope"))
        assertTrue(set.globalPopupIssues.single().message.startsWith("不是合法的 JSON"))
    }
}
