package com.pddhelper.autoswipe.tools

import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.automation.scene.SceneMatcher
import com.pddhelper.autoswipe.rules.Rule

/**
 * 采样管理页的"夹具预检"（第 10 轮）：与 `SceneFixtureTest` 同一判断——文件名 `<场景>_<序号>` 里的场景
 * 就是期望场景（`none` = 应认不出），在该场景所属任务的场景里识别。纯函数。
 */
object SampleCheck {

    data class Result(val expected: String?, val actual: String?, val ambiguous: List<String>) {
        val pass: Boolean get() = expected == actual && ambiguous.isEmpty()
    }

    fun expectedScene(fileName: String): String? = SampleNaming.sceneOf(fileName).takeIf { it != "none" }

    fun check(rule: Rule, fileName: String, snapshot: ScreenSnapshot, env: MatchEnv): Result {
        val expected = expectedScene(fileName)
        val task = rule.tasks.firstOrNull { expected != null && expected in it.scenes } ?: rule.defaultTask
        val m = SceneMatcher.match(snapshot, rule.scenesOf(task), env)
        return Result(expected, m.scene?.id, m.ambiguous)
    }

    /** 列表里的一行说明。 */
    fun describe(rule: Rule?, fileName: String, snapshot: ScreenSnapshot, env: MatchEnv?): String {
        val pkg = snapshot.foregroundPackage ?: "?"
        if (rule == null || env == null) return "$pkg · 分组不是已加载的规则 id，改名后可预检"
        val r = check(rule, fileName, snapshot, env)
        val actual = r.actual ?: "认不出"
        return when {
            r.pass -> "引擎识别：$actual ✓"
            r.ambiguous.isNotEmpty() -> "引擎识别：$actual（歧义：${r.ambiguous.joinToString()}）✗"
            else -> "引擎识别：$actual，文件名期望：${r.expected ?: "none"} ✗"
        }
    }
}
