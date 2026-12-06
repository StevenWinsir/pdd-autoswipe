package com.pddhelper.autoswipe.tools

import com.pddhelper.autoswipe.automation.EngineTestKit
import com.pddhelper.autoswipe.rules.RuleContext
import com.pddhelper.autoswipe.rules.RuleRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 规则导入导出（第 10 轮）：导入前校验、错误一次列全、同 id 版本比较、导入规则遮住内置规则。 */
class RuleLibraryTest {

    private val good = """
        { "schema": 1, "id": "user.demo", "name": "演示", "version": "2026.12.05", "packages": ["com.example.demo"],
          "tasks": [ { "id": "main", "name": "主任务", "scenes": ["home"] } ],
          "scenes": [ { "id": "home", "match": { "exists": { "text": "首页" } }, "actions": [ { "tap": { "text": "签到" } } ] } ] }
    """.trimIndent()

    @Test
    fun `a rule with three mistakes lists all three at once with field paths`() {
        val bad = good
            .replace("\"version\": \"2026.12.05\", ", "") // 1) 缺 version
            .replace("\"com.example.demo\"", "\"com.android.settings\"") // 2) 目标是系统界面
            .replace("\"scenes\": [\"home\"]", "\"scenes\": [\"home\", \"nope\"]") // 3) 引用了不存在的场景
        val r = RuleLibrary.check(bad, RuleContext(), emptyMap(), emptyMap()) as RuleLibrary.ImportCheck.Invalid
        assertEquals(r.errors.joinToString("\n"), 3, r.errors.size)
        val paths = r.errors.map { it.path }.toSet()
        assertEquals(setOf("version", "packages[0]", "tasks[0].scenes[1]"), paths)
        val text = RuleLibrary.formatIssues(r.errors)
        assertTrue(text, text.startsWith("1. ") && "\n2. " in text && "\n3. " in text)
    }

    @Test
    fun `not json at all and a utf-8 bom are handled`() {
        val r = RuleLibrary.check("这不是 JSON", RuleContext(), emptyMap(), emptyMap())
        assertTrue(r is RuleLibrary.ImportCheck.Invalid && r.errors.single().message.startsWith("不是合法的 JSON"))
        assertTrue(RuleLibrary.check("\uFEFF" + good, RuleContext(), emptyMap(), emptyMap()) is RuleLibrary.ImportCheck.Ok)
    }

    @Test
    fun `same id asks before overwriting and says whether the import is newer`() {
        val new = RuleLibrary.check(good, RuleContext(), emptyMap(), emptyMap()) as RuleLibrary.ImportCheck.Ok
        assertNull(new.existing)
        val user = RuleLibrary.check(good, RuleContext(), emptyMap(), mapOf("user.demo" to "2026.12.01")) as RuleLibrary.ImportCheck.Ok
        assertEquals(RuleLibrary.Existing(false, "2026.12.01"), user.existing)
        assertTrue(user.existing!!.describe("2026.12.05").contains("更新"))
        val older = RuleLibrary.Existing(true, "2026.12.10").describe("2026.12.05")
        assertTrue(older, older.contains("较旧") && older.contains("内置"))
        assertTrue(RuleLibrary.Existing(false, "1.0").describe("1.0.0").contains("版本相同"))
    }

    @Test
    fun `version comparison is numeric per segment`() {
        assertTrue(RuleLibrary.compareVersions("2026.12.05", "2026.12.10") < 0)
        assertTrue(RuleLibrary.compareVersions("1.10", "1.9") > 0)
        assertEquals(0, RuleLibrary.compareVersions("2.0", "2.0.0"))
        assertTrue(RuleLibrary.compareVersions("2.0.0-b", "2.0.0-a") > 0)
    }

    @Test
    fun `imported rules come first, shadow a builtin with the same id, and broken imports do not block builtins`() {
        val builtin = EngineTestKit.builtinSources()
        val douyinCopy = builtin["builtin.douyin_lite.json"]!!.replace("\"version\": \"2.0.0\"", "\"version\": \"2.0.1\"")
        val set = RuleRepository.parseLayered(
            builtin,
            mapOf("user.demo.json" to good, "builtin.douyin_lite.json" to douyinCopy, "broken.json" to "{", "_ignored.json" to "{"),
            RuleContext(),
        )
        assertEquals(listOf("builtin.douyin_lite", "user.demo"), set.rules.take(2).map { it.id }.sorted())
        assertEquals(setOf("user.demo", "builtin.douyin_lite"), set.userIds)
        assertEquals(mapOf("builtin.douyin_lite" to "2.0.0"), set.shadowed)
        assertEquals("2.0.1", set.byId("builtin.douyin_lite")!!.version)
        assertEquals(1, set.rules.count { it.id == "builtin.douyin_lite" })
        assertEquals(setOf("user/broken.json"), set.failures.keys)
        assertTrue("内置规则都在", set.byId(RuleRepository.ANY_VIDEO) != null && set.globalPopups.isNotEmpty())
        // 导入的规则一律需要手动启用（只上滑的也是）
        assertTrue(set.optIn.any { it.id == "user.demo" })
        assertTrue(set.isUser(set.byId("user.demo")!!))
        assertFalse(set.isUser(set.byId(RuleRepository.ANY_VIDEO)!!))
        // 同一个包名优先用导入的规则
        assertEquals("user.demo", set.select("com.example.demo", eligibleForWildcard = true)?.id)
    }

    @Test
    fun `swipeFeed accepts an inline dwell range from round 10`() {
        val r = RuleLibrary.check(
            good.replace("{ \"tap\": { \"text\": \"签到\" } }", "{ \"swipeFeed\": { \"dwellS\": [2, 6] } }"), RuleContext(), emptyMap(), emptyMap(),
        ) as RuleLibrary.ImportCheck.Ok
        val a = r.rule.scenes[0].actions[0] as com.pddhelper.autoswipe.rules.RuleAction.SwipeFeed
        assertEquals(2.0..6.0, a.dwellS)
        val bad = RuleLibrary.check(good.replace("{ \"tap\": { \"text\": \"签到\" } }", "{ \"swipeFeed\": { \"dwellS\": [0.1, 6] } }"), RuleContext(), emptyMap(), emptyMap())
        assertEquals("scenes[0].actions[0].swipeFeed.dwellS", (bad as RuleLibrary.ImportCheck.Invalid).errors.single().path)
    }
}
