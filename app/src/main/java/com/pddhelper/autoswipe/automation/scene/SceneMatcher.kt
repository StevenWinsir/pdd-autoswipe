package com.pddhelper.autoswipe.automation.scene

import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.selector.PresetResolver
import com.pddhelper.autoswipe.automation.selector.SelectorEvaluator
import com.pddhelper.autoswipe.rules.Condition
import com.pddhelper.autoswipe.rules.Scene

/** 条件求值需要的外部信息。 */
data class MatchEnv(
    /** 本应用布尔设置（`setting` 条件）。 */
    val setting: (String) -> Boolean = { false },
    val presets: PresetResolver = PresetResolver.NONE,
    /** 本规则的节点采集限量（首次需要节点时按它采集）。 */
    val limits: CaptureLimits = CaptureLimits.DEFAULT,
)

/** 场景识别结果。[scene] 为 null = 未知场景；[ambiguous] 非空 = 同优先级有多个命中（取了第一个）。 */
data class SceneMatch(val scene: Scene?, val ambiguous: List<String> = emptyList())

/**
 * 场景识别（纯函数，交接书 2.2 第 5 步 / 2.5）：`(快照, 场景列表) → 命中的场景 | 未知`。
 *
 * 按优先级从高到低逐级求值，某一级有命中就不再看更低的级别；同一级多个命中时取先写的并报告歧义。
 * 条件是短路求值的，且节点树只在真的需要时才采集——所以"无条件"或只看设置/Activity 的场景
 * 不会触发节点遍历。
 */
object SceneMatcher {

    fun match(snapshot: ScreenSnapshot, scenes: List<Scene>, env: MatchEnv): SceneMatch {
        val levels = scenes.withIndex()
            .groupBy { it.value.priority }
            .toSortedMap(compareByDescending { it })
        for ((_, group) in levels) {
            val hits = group.sortedBy { it.index }.map { it.value }.filter { s -> s.match?.let { eval(it, snapshot, env) } ?: true }
            if (hits.isNotEmpty()) {
                return SceneMatch(hits.first(), if (hits.size > 1) hits.map { it.id } else emptyList())
            }
        }
        return SceneMatch(null)
    }

    fun eval(c: Condition, snapshot: ScreenSnapshot, env: MatchEnv): Boolean = when (c) {
        is Condition.All -> c.items.all { eval(it, snapshot, env) }
        is Condition.AnyOf -> c.items.any { eval(it, snapshot, env) }
        is Condition.Not -> !eval(c.item, snapshot, env)
        is Condition.Exists -> SelectorEvaluator.exists(c.selector, snapshot, env.limits, env.presets)
        is Condition.Activity -> snapshot.activity?.let { globMatches(c.pattern, it) } ?: false
        is Condition.Setting -> env.setting(c.name)
    }

    /** `*` 匹配任意串，其余字符按字面比较，整串匹配。 */
    fun globMatches(pattern: String, value: String): Boolean {
        val re = pattern.split('*').joinToString(".*") { Regex.escape(it) }
        return Regex(re).matches(value)
    }
}
