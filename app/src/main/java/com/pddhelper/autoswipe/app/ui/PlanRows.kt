package com.pddhelper.autoswipe.app.ui

import com.pddhelper.autoswipe.automation.plan.DayPlan
import com.pddhelper.autoswipe.automation.plan.ItemProgress
import com.pddhelper.autoswipe.automation.plan.PlanCheck
import com.pddhelper.autoswipe.automation.plan.PlanItem
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleSet
import com.pddhelper.autoswipe.stats.RuleHealth
import java.util.Locale

/** 计划一项在界面上的一行（主界面"今日进度"与计划编辑页共用）。纯数据，便于单测。 */
data class PlanRow(
    val item: PlanItem,
    /** "抖音极速版 · 看广告领奖励"。 */
    val title: String,
    /** "时长 25～35 分钟 · 今日上限 10 次"。 */
    val budget: String,
    /** "ad_reward 3/10 · 已用 12 分钟"；没有可显示的为 null。 */
    val today: String?,
    /** "已完成" / "失败（规则可能失效）" / "已跳过" / "待运行" / "已停用"。 */
    val status: String,
    val done: Boolean,
    /** 不能运行的原因（红字）。 */
    val issues: List<String>,
    /** 健康度警告（黄字）。 */
    val healthWarnings: List<String>,
)

object PlanRows {
    fun of(
        plan: DayPlan,
        rules: RuleSet?,
        progress: (String) -> ItemProgress,
        counter: (ruleId: String, name: String) -> Int,
        enabled: (Rule) -> Boolean,
        health: (Rule) -> RuleHealth,
    ): List<PlanRow> = plan.items.map { item ->
        val rule = rules?.byId(item.ruleId)
        val task = rule?.tasks?.firstOrNull { it.id == item.taskId }
        val b = PlanCheck.effectiveBudget(task?.budget, item)
        val p = progress(item.id)
        val budget = listOfNotNull(
            b.minutes?.let { "时长 ${range(it)} 分钟" },
            if (b.counter != null && b.dailyMax != null) "今日上限 ${b.dailyMax} 次" else null,
        ).joinToString(" · ").ifEmpty { "未设预算" }
        val today = listOfNotNull(
            if (rule != null && b.counter != null && b.dailyMax != null) "${b.counter} ${counter(rule.id, b.counter)}/${b.dailyMax}" else null,
            if (p.usedMs >= 60_000) "已用 ${p.usedMs / 60_000} 分钟" else null,
        ).joinToString(" · ").ifEmpty { null }
        val countFull = rule != null && b.counter != null && b.dailyMax != null && counter(rule.id, b.counter) >= b.dailyMax
        PlanRow(
            item = item,
            title = if (rule == null) "${item.ruleId} · ${item.taskId}" else "${rule.name} · ${task?.name ?: item.taskId}",
            budget = budget,
            today = today,
            status = when {
                !item.enabled -> "已停用"
                p.status != null -> p.status.label
                countFull -> "今日次数已满"
                else -> "待运行"
            },
            done = p.status == com.pddhelper.autoswipe.automation.plan.ItemStatus.DONE || countFull,
            issues = PlanCheck.issues(item, rule, enabled),
            healthWarnings = rule?.let { health(it).warnings }.orEmpty(),
        )
    }

    private fun range(r: ClosedFloatingPointRange<Double>): String =
        if (r.start == r.endInclusive) num(r.start) else "${num(r.start)}～${num(r.endInclusive)}"

    private fun num(v: Double) = if (v == Math.floor(v)) v.toLong().toString() else String.format(Locale.US, "%.1f", v)
}
