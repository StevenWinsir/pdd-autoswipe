package com.pddhelper.autoswipe.rules

import com.pddhelper.autoswipe.automation.EngineTestKit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 第 12 轮规则格式：`ocr:` / `ocr` 选择器、`defaults.ocrFallback`、视觉提示。 */
class RuleParserRound12Test {

    private fun rule(tapSelector: String, match: String = "{ \"exists\": { \"preset\": \"ocr:福利\" } }", defaults: String = "{}") = """
        { "schema": 1, "id": "t.web", "name": "t", "version": "1", "packages": ["com.example.app"], "defaults": $defaults,
          "tasks": [ { "id": "t", "name": "t", "scenes": ["s"] } ],
          "scenes": [ { "id": "s", "match": $match, "actions": [ { "tap": $tapSelector } ] } ] }
    """.trimIndent()

    private fun parse(json: String): RuleParseResult = RuleParser.parse(json)

    private fun errors(json: String): List<RuleIssue> = when (val r = parse(json)) {
        is RuleParseResult.Ok -> fail("应当校验失败，却通过了").let { emptyList() }
        is RuleParseResult.Failed -> r.errors
    }

    private fun List<RuleIssue>.assertHas(path: String, fragment: String) =
        assertTrue("应报出 $path：…$fragment…；实际：$this", any { it.path == path && fragment in it.message })

    @Test fun `ocr selectors in all accepted forms`() {
        for (sel in listOf(
            "{ \"preset\": \"ocr:领取\" }",
            "{ \"preset\": \"ocr\", \"text\": \"领取\" }",
            "{ \"preset\": \"ocr\", \"textAny\": [\"领取\", \"立即领取\"] }",
            "{ \"preset\": \"ocr\", \"textRegex\": \"^领取\\\\d+金币$\", \"region\": [0, 50, 100, 100], \"index\": -1 }",
            "{ \"preset\": \"ocr:领取\", \"textContains\": \"金币\" }",
            "{ \"any\": [ { \"text\": \"领取\" }, { \"preset\": \"ocr:领取\" } ] }",
        )) {
            val r = parse(rule(sel))
            assertTrue("$sel 应通过：$r", r is RuleParseResult.Ok)
            r as RuleParseResult.Ok
            assertTrue(r.rule.usesVision)
            assertEquals("提示一次 Android 11+：${r.warnings}", 1, r.warnings.count { "Android 11" in it.message })
        }
    }

    @Test fun `ocr selectors reject fields OCR cannot answer and empty text`() {
        errors(rule("{ \"preset\": \"ocr:领取\", \"clickable\": true }")).assertHas("scenes[0].actions[0].tap.preset", "只能与")
        errors(rule("{ \"preset\": \"ocr:领取\", \"id\": \"*:id/x\" }")).assertHas("scenes[0].actions[0].tap.preset", "只能与")
        errors(rule("{ \"preset\": \"ocr:领取\", \"inside\": { \"text\": \"a\" } }")).assertHas("scenes[0].actions[0].tap.preset", "只能与")
        errors(rule("{ \"preset\": \"ocr:\" }")).assertHas("scenes[0].actions[0].tap.preset", "需要要找的文字")
        errors(rule("{ \"preset\": \"ocr\" }")).assertHas("scenes[0].actions[0].tap.preset", "至少一个文字字段")
        errors(rule("{ \"text\": \"去完成\", \"nearest\": { \"preset\": \"ocr:看广告\" } }"))
            .assertHas("scenes[0].actions[0].tap.nearest.preset", "参照控件")
        errors(rule("{ \"preset\": \"ocrx:领取\" }")).assertHas("scenes[0].actions[0].tap.preset", "未知预设")
    }

    @Test fun `ocrFallback default off, parsed, and warns once`() {
        val plain = parse(rule("{ \"text\": \"领取\" }", match = "{ \"exists\": { \"text\": \"福利\" } }")) as RuleParseResult.Ok
        assertFalse(plain.rule.defaults.ocrFallback)
        assertFalse(plain.rule.usesVision)
        assertTrue(plain.warnings.none { "Android 11" in it.message })
        val on = parse(rule("{ \"text\": \"领取\" }", defaults = "{ \"ocrFallback\": true }")) as RuleParseResult.Ok
        assertTrue(on.rule.defaults.ocrFallback)
        assertTrue(on.rule.usesVision)
        assertEquals(1, on.warnings.count { "Android 11" in it.message })
        errors(rule("{ \"text\": \"领取\" }", defaults = "{ \"ocrFallback\": \"yes\" }")).assertHas("defaults.ocrFallback", "")
    }

    @Test fun `closeIcon is unchanged and needs no vision declaration`() {
        val r = parse(rule("{ \"preset\": \"closeIcon\" }", match = "{ \"exists\": { \"text\": \"福利\" } }")) as RuleParseResult.Ok
        assertFalse("closeIcon 的截图兜底是引擎行为，不算规则用到视觉", r.rule.usesVision)
    }

    @Test fun `all builtin rules still parse without vision warnings`() {
        val set = EngineTestKit.builtinRules()
        assertTrue(set.rules.none { it.usesVision })
    }
}
