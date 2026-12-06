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
    /** 今日计数器的当前值（`counter` 条件，第 9 轮）。 */
    val counter: (String) -> Int = { 0 },
    /** 场景已连续命中的秒数（`elapsedS` 条件，第 9 轮）；参数为 null = 当前场景。没在该场景里 = 0。 */
    val elapsedS: (sceneId: String?) -> Double = { 0.0 },
    /** 规则的 `defaults.allowLandscape`：场景没写 allowLandscape 时沿用。 */
    val allowLandscape: Boolean = false,
    /** 规则的 `defaults.ocrFallback`（第 12 轮）：节点树几乎没有文字时，文字类选择器改用 OCR。 */
    val ocrFallback: Boolean = false,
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
        // 横屏时只有声明了 allowLandscape 的场景能命中（激励广告常横屏播放）；其余场景横屏下视为未知，交给恢复阶梯
        val usable = if (snapshot.landscape) scenes.filter { it.allowLandscape ?: env.allowLandscape } else scenes
        val levels = usable.withIndex()
            .groupBy { it.value.priority }
            .toSortedMap(compareByDescending { it })
        for ((_, group) in levels) {
            val hits = group.sortedBy { it.index }.map { it.value }.filter { s -> s.match?.let { eval(it, snapshot, env, s.id) } ?: true }
            if (hits.isNotEmpty()) {
                return SceneMatch(hits.first(), if (hits.size > 1) hits.map { it.id } else emptyList())
            }
        }
        return SceneMatch(null)
    }

    /** @param sceneId 正在判断的场景（`elapsedS` 指它已停留多久）；null = 当前场景（动作里的条件、弹窗 match）。 */
    fun eval(c: Condition, snapshot: ScreenSnapshot, env: MatchEnv, sceneId: String? = null): Boolean = when (c) {
        is Condition.All -> c.items.all { eval(it, snapshot, env, sceneId) }
        is Condition.AnyOf -> c.items.any { eval(it, snapshot, env, sceneId) }
        is Condition.Not -> !eval(c.item, snapshot, env, sceneId)
        is Condition.Exists -> SelectorEvaluator.exists(c.selector, snapshot, env.limits, env.presets, env.ocrFallback)
        is Condition.Activity -> snapshot.activity?.let { globMatches(c.pattern, it) } ?: false
        is Condition.Setting -> env.setting(c.name)
        is Condition.Counter -> env.counter(c.name).let { v -> (c.lt == null || v < c.lt) && (c.gte == null || v >= c.gte) }
        is Condition.ElapsedS -> env.elapsedS(sceneId).let { v -> (c.gte == null || v >= c.gte) && (c.lt == null || v < c.lt) }
    }

    /** `*` 匹配任意串，其余字符按字面比较，整串匹配。 */
    fun globMatches(pattern: String, value: String): Boolean {
        val re = pattern.split('*').joinToString(".*") { Regex.escape(it) }
        return Regex(re).matches(value)
    }
}
