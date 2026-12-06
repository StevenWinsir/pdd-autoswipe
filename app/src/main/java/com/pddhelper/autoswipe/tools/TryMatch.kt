package com.pddhelper.autoswipe.tools

import com.pddhelper.autoswipe.automation.perception.NodeIndex
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.safety.ClickSafety
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.automation.scene.SceneMatcher
import com.pddhelper.autoswipe.automation.selector.SelectorEvaluator
import com.pddhelper.autoswipe.automation.selector.TapTarget
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleAction
import com.pddhelper.autoswipe.rules.flatten

/**
 * "用当前屏幕试匹配"（第 10 轮，交接书第 5 节第 10 轮任务 5）：在一张快照上检查规则的某个场景——
 * match 是否成立、全部场景里引擎会认成哪个、场景里每个 tap 会命中哪个控件、安全闸门会不会放行。
 * **只读**：不点击、不改任何状态（安全闸门用一个独立的实例，只取结论）。纯函数，JVM 可测。
 */
object TryMatch {

    data class TapReport(
        /** 选择器 JSON（单行）。 */
        val selector: String,
        /** 命中的控件简述；null = 没找到。 */
        val hit: String?,
        /** 命中控件的屏幕矩形（检查器悬浮层画高亮框用）；坐标兜底时是点周围的小方块。 */
        val bounds: IntArray?,
        /** 安全闸门的结论：null = 放行；否则为拦截说明。 */
        val blocked: String?,
        val optional: Boolean,
    )

    data class Report(
        val sceneId: String,
        val foreground: String?,
        /** 前台是规则里的 App。 */
        val foregroundOk: Boolean,
        /** 所选场景的 match 是否成立（无 match = 恒成立）。 */
        val matched: Boolean,
        /** 引擎在全部场景里会认成哪个（null = 未知）；[ambiguous] 非空 = 同优先级多个命中。 */
        val engineScene: String?,
        val ambiguous: List<String>,
        val taps: List<TapReport>,
    ) {
        /** 一句话结论（悬浮层与编辑页显示）。 */
        fun summary(): String = buildString {
            if (!foregroundOk) append("前台是 ${foreground ?: "未知"}，不是规则里的 App。")
            append(if (matched) "场景 $sceneId：命中" else "场景 $sceneId：未命中")
            append("；引擎会认成：${engineScene ?: "未知场景"}")
            if (ambiguous.isNotEmpty()) append("（歧义：${ambiguous.joinToString()}）")
            for ((i, t) in taps.withIndex()) {
                append("\ntap ${i + 1}：")
                append(t.hit?.let { "命中 $it" } ?: if (t.optional) "没找到（optional，会跳过）" else "没找到")
                t.blocked?.let { append("；安全闸门会拦截：$it") }
            }
        }
    }

    fun run(rule: Rule, sceneId: String, snapshot: ScreenSnapshot, env: MatchEnv): Report? {
        val scene = rule.scene(sceneId) ?: return null
        val fg = snapshot.foregroundPackage
        val fgOk = fg != null && (rule.isWildcard || fg in rule.packages)
        val matched = scene.match?.let { SceneMatcher.eval(it, snapshot, env, sceneId) } ?: true
        // 引擎视角：场景所属任务（多个任务都列了它时取第一个）里的全部场景
        val task = rule.tasks.firstOrNull { sceneId in it.scenes } ?: rule.defaultTask
        val engine = SceneMatcher.match(snapshot, rule.scenesOf(task), env)
        val safety = ClickSafety(MonotonicClock { 0L })
        val index = snapshot.index(env.limits)
        val taps = scene.actions.flatten().filterIsInstance<RuleAction.Tap>().map { tap ->
            val t = SelectorEvaluator.target(tap.selector, snapshot, env.limits, env.ocrFallback)
            val entry: NodeIndex.Entry? = when (t) {
                is TapTarget.Node -> t.entry
                is TapTarget.Point -> index.deepestAt(t.x, t.y)
                is TapTarget.Visual, null -> null
            }
            val blocked = t?.let { safety.check(it, snapshot, rule, env.limits) as? ClickSafety.Verdict.Blocked }?.detail
            TapReport(
                selector = SelectorJson.toText(SelectorJson.encode(tap.selector)),
                hit = if (t is TapTarget.Visual) visualLabel(t)
                else entry?.let { SelectorSuggester.describe(it.node) + if (t is TapTarget.Point) "（坐标）" else "" },
                bounds = when (t) {
                    is TapTarget.Node -> t.entry.node.let { intArrayOf(it.left, it.top, it.right, it.bottom) }
                    is TapTarget.Point -> intArrayOf(t.x.toInt() - 12, t.y.toInt() - 12, t.x.toInt() + 12, t.y.toInt() + 12)
                    is TapTarget.Visual -> intArrayOf(t.box.left, t.box.top, t.box.right, t.box.bottom)
                    null -> null
                },
                blocked = blocked,
                optional = tap.optional,
            )
        }
        return Report(sceneId, fg, fgOk, matched, engine.scene?.id, engine.ambiguous, taps)
    }

    /** 视觉目标的简述（第 12 轮）：OCR 命中的文字，或"×"图标（截图模板）。 */
    fun visualLabel(t: TapTarget.Visual): String = when (t.source) {
        TapTarget.Visual.Source.OCR -> "OCR“${t.matched ?: t.line?.text ?: ""}”（截图识别）"
        TapTarget.Visual.Source.TEMPLATE -> "“×”图标（截图模板比对）"
    }
}
