package com.pddhelper.autoswipe.tools

import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.rules.Condition
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.Selector
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.ceil

/**
 * 示教 → 规则草稿（第 10 轮，交接书 2.9）：
 * - 每一步 = 一个场景：`match` 取该页面**独有**的文字或 id（在其他录到的页面里都没有），动作是 `tap` 被点的控件
 *   （选择器由 [SelectorSuggester] 生成并回验）；
 * - 两步之间间隔超过 [WAIT_GAP_MS]（看广告、等倒计时），在前一步的 tap 之后加 `waitUntil`（等到下一步的页面）；
 * - 没录到点击的一步（[TeachStep.Kind.MISSED]）与找不到控件的一步只生成场景骨架，用 `_todo` 标出"请手动补规则"；
 * - 重复录了同一步（同一页面点同一个控件）只保留第一次。
 *
 * 产出的 JSON 一定能通过规则校验（有单测），但它只是草稿：选择器和 match 来自一次录制，请在编辑页里核对、
 * 补计数器与预算后再保存启用。
 */
object RuleDraftBuilder {

    const val WAIT_GAP_MS = 10_000L

    data class Draft(val json: String, val ruleId: String, val notes: List<String>)

    private data class Page(val step: TeachStep, val sceneId: String, val tap: SelectorSuggester.Suggestion?)

    fun build(
        steps: List<TeachStep>,
        pkg: String,
        appName: String? = null,
        version: String,
        limits: CaptureLimits = CaptureLimits.DEFAULT,
    ): Draft? {
        if (steps.isEmpty()) return null
        val notes = mutableListOf<String>()

        // 1) 每一步的点击选择器；同页面同控件的重复步骤去掉
        val pages = mutableListOf<Page>()
        for (s in steps) {
            val tap = if (s.kind == TeachStep.Kind.CLICK && s.snapshot != null && s.target != null) {
                SelectorSuggester.suggest(s.snapshot, s.target, limits).firstOrNull()
            } else null
            val dup = tap != null && pages.any { p ->
                p.tap?.json == tap.json && p.step.snapshot != null && s.snapshot != null &&
                    !TeachRecorder.changed(p.step.snapshot, s.snapshot)
            }
            if (dup) continue
            pages += Page(s, "step_${pages.size + 1}", tap)
        }

        // 2) 每个页面独有的特征
        val features = pages.map { p -> p.step.snapshot?.let { features(it, limits) } ?: emptyList() }
        val matches = pages.indices.map { i ->
            val others = features.filterIndexed { j, _ -> j != i }.flatten().map { it.key }.toSet()
            val unique = features[i].filter { it.key !in others }
            unique.firstOrNull()?.condition
                ?: activityCondition(pages, i)
                ?: features[i].firstOrNull()?.condition?.also { notes += "第 ${i + 1} 步：页面没有独有的文字或 id，match 用了一个其他页面也有的特征，请手动改" }
                ?: PLACEHOLDER.also { notes += "第 ${i + 1} 步：页面上没有可用的文字或 id，match 需要手动填写" }
        }

        val ruleId = "user." + pkg.replace(Regex("[^A-Za-z0-9_]"), "_").trim('_').ifEmpty { "app" }
        val scenes = pages.mapIndexed { i, p ->
            val todo = mutableListOf<String>()
            val actions = JsonArray(buildList {
                when {
                    p.step.kind == TeachStep.Kind.MISSED -> {
                        todo += "这一步没录到点击（广告 SDK / WebView 等自绘页面收不到点击事件），请手动补 tap"
                        notes += "第 ${i + 1} 步没录到点击，请手动补规则"
                    }
                    p.tap == null -> {
                        val what = p.step.click?.let { describe(it) } ?: "控件"
                        todo += "没能在页面里找回被点的控件（$what），请用节点检查器生成选择器后补 tap"
                        notes += "第 ${i + 1} 步：没找回被点的控件，请手动补 tap"
                    }
                    else -> {
                        add(buildJsonObject { put("tap", SelectorJson.encode(p.tap.selector)) })
                        if (!p.tap.kind.stable) {
                            todo += "选择器用了${p.tap.kind.label}，建议用检查器换成文字或 id"
                            notes += "第 ${i + 1} 步的选择器不稳定（${p.tap.kind.label}）"
                        }
                    }
                }
                val next = pages.getOrNull(i + 1)
                val gap = next?.let { it.step.atMs - p.step.atMs } ?: 0L
                val nextMatch = matches.getOrNull(i + 1)
                if (next != null && gap > WAIT_GAP_MS && nextMatch != null && nextMatch != PLACEHOLDER) {
                    val timeout = (ceil(gap / 1000.0 * 2)).coerceIn(30.0, 180.0)
                    add(buildJsonObject {
                        put("waitUntil", buildJsonObject {
                            put("cond", SelectorJson.encode(nextMatch))
                            put("timeoutS", SelectorJson.num(timeout))
                            put("onTimeout", "recover")
                        })
                    })
                }
                // 没有可执行的点击时给一个短等待，保证草稿能通过校验
                if (isEmpty()) add(buildJsonObject { put("wait", buildJsonArray { add(JsonPrimitive(1)); add(JsonPrimitive(2)) }) })
            })
            buildJsonObject {
                put("id", p.sceneId)
                put("_comment", "第 ${i + 1} 步：" + (p.step.click?.let { "点击 ${describe(it)}" } ?: "（未录到点击）"))
                if (todo.isNotEmpty()) put("_todo", JsonArray(todo.map { JsonPrimitive(it) }))
                put("priority", (i + 1) * 10)
                put("match", SelectorJson.encode(matches[i]))
                put("actions", actions)
            }
        }

        val rule = buildJsonObject {
            put("_comment", "示教录制生成的规则草稿：请核对每一步的 match 与 tap，补上计数（count）与预算后再保存、启用。")
            put("schema", Rule.SCHEMA)
            put("id", ruleId)
            put("name", appName?.takeIf { it.isNotBlank() } ?: pkg)
            put("version", version)
            put("packages", buildJsonArray { add(JsonPrimitive(pkg)) })
            put("appVersionHint", "示教录制 $version")
            put("tasks", buildJsonArray {
                add(buildJsonObject {
                    put("id", "main")
                    put("name", "示教任务")
                    put("_todo", "按需要加 entry（如 launch + 点进任务页）与 budget.counter/dailyMax")
                    put("budget", buildJsonObject { put("minutes", buildJsonArray { add(JsonPrimitive(20)); add(JsonPrimitive(30)) }) })
                    put("scenes", buildJsonArray { pages.reversed().forEach { add(JsonPrimitive(it.sceneId)) } })
                })
            })
            put("scenes", JsonArray(scenes))
        }
        if (notes.isEmpty()) notes += "草稿共 ${pages.size} 步，未发现需要手动补的步骤"
        return Draft(SelectorJson.toPrettyText(rule), ruleId, notes)
    }

    private data class Feature(val key: String, val condition: Condition, val score: Int)

    /** 页面特征：短文字（无数字的优先）与控件 id，按可读/稳定程度排序。 */
    private fun features(s: ScreenSnapshot, limits: CaptureLimits): List<Feature> {
        val out = LinkedHashMap<String, Feature>()
        for (n in s.allNodes(limits)) {
            if (!n.visible) continue
            n.text?.trim()?.takeIf { it.length in 2..16 }?.let { t ->
                val digits = t.any(Char::isDigit)
                val sel = SelectorSuggester.textSelector(t)
                val key = "t:" + t.replace(Regex("\\d+"), "#")
                out.putIfAbsent(key, Feature(key, Condition.Exists(sel), if (digits) 2 else 0))
            }
            n.viewId?.takeIf { it.contains(":id/") }?.let { id ->
                val p = SelectorSuggester.idPattern(id)
                out.putIfAbsent("i:$p", Feature("i:$p", Condition.Exists(Selector(id = p)), 1))
            }
        }
        return out.values.sortedBy { it.score }
    }

    private fun activityCondition(pages: List<Page>, i: Int): Condition? {
        val a = pages[i].step.snapshot?.activity ?: return null
        if (pages.filterIndexed { j, _ -> j != i }.any { it.step.snapshot?.activity == a }) return null
        return Condition.Activity("*" + a.substringAfterLast('.'))
    }

    private fun describe(c: ClickInfo): String = listOfNotNull(
        c.text?.takeIf { it.isNotBlank() }?.let { "“${it.take(16)}”" },
        c.desc?.takeIf { it.isNotBlank() }?.let { "描述“${it.take(16)}”" },
        c.viewId?.let(SelectorSuggester::idPattern),
    ).firstOrNull() ?: (c.className?.substringAfterLast('.') ?: "控件")

    /** 认不出特征时的占位 match：永远不命中（宁可认不出，也不要无条件命中）。 */
    private val PLACEHOLDER: Condition = Condition.Exists(Selector(text = "【请填写本页独有的文字】"))
}
