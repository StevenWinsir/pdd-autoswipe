package com.pddhelper.autoswipe.tools

import com.pddhelper.autoswipe.automation.EngineTestKit
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.rules.RuleAction
import com.pddhelper.autoswipe.rules.RuleParseResult
import com.pddhelper.autoswipe.rules.RuleParser
import com.pddhelper.autoswipe.rules.Selector
import org.junit.Assert.fail
import java.io.File

/** 第 10 轮工具测试的公共小工具。 */
object ToolTestKit {

    /** 把一段选择器 JSON 粘进一条最小规则的 tap 里，用真正的规则解析器读回来（= "粘进规则"）。 */
    fun parseTapSelector(json: String, pkg: String = "com.example.app"): Selector {
        val rule = """
            { "schema": 1, "id": "t.paste", "name": "t", "version": "1", "packages": ["$pkg"],
              "tasks": [ { "id": "t", "name": "t", "scenes": ["s"] } ],
              "scenes": [ { "id": "s", "actions": [ { "tap": $json } ] } ] }
        """.trimIndent()
        return when (val r = RuleParser.parse(rule)) {
            is RuleParseResult.Ok -> (r.rule.scenes[0].actions[0] as RuleAction.Tap).selector
            is RuleParseResult.Failed -> { fail("选择器粘进规则后校验失败：$json → ${r.errors}"); error("unreachable") }
        }
    }

    /** 测试资源里的全部夹具（规则 id 目录 + 弹窗目录）：(目录名, 文件名, 快照)。 */
    fun allFixtures(): List<Triple<String, String, ScreenSnapshot>> {
        val root = EngineTestKit.fixtureDir("_popups").parentFile!!
        return root.listFiles().orEmpty().filter(File::isDirectory).sortedBy { it.name }.flatMap { d ->
            d.listFiles().orEmpty().filter { it.name.endsWith(".json") }.sortedBy { it.name }
                .map { Triple(d.name, it.name, EngineTestKit.loadFixture(it)) }
        }
    }
}
