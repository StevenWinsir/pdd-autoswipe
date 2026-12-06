package com.pddhelper.autoswipe.automation.plan

import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleSet
import com.pddhelper.autoswipe.rules.TaskBudget
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 每日计划里的一项（交接书 2.11 / 第 11 轮）：一个 App（规则）的一个任务 + 本项预算。
 *
 * - [minutes]：本项时长区间（分钟，只计运行中时间，开始时随机取值）；null = 沿用任务自己的 `budget.minutes`。
 * - [maxCount]：今日次数上限，覆盖任务的 `budget.dailyMax`（计数器仍是任务的 `budget.counter`）；null = 沿用任务的。
 *
 * 一项至少要有一个"会结束"的预算（时长或次数），否则后面的项永远轮不到（[PlanCheck] 检查）。
 */
data class PlanItem(
    val id: String,
    val ruleId: String,
    val taskId: String,
    val enabled: Boolean = true,
    val minutes: ClosedFloatingPointRange<Double>? = null,
    val maxCount: Int? = null,
)

/**
 * 每日计划：按顺序执行的项 + 项间等待（回桌面后随机等 [gapS] 秒再拉起下一项）。
 * [skipUnhealthy] = 规则健康度有警告（2.10）的项默认跳过。
 */
data class DayPlan(
    val items: List<PlanItem> = emptyList(),
    val gapS: ClosedFloatingPointRange<Double> = DEFAULT_GAP_S,
    val skipUnhealthy: Boolean = true,
) {
    val enabledItems: List<PlanItem> get() = items.filter { it.enabled }

    fun item(id: String): PlanItem? = items.firstOrNull { it.id == id }

    fun add(item: PlanItem) = copy(items = items + item)

    fun remove(id: String) = copy(items = items.filterNot { it.id == id })

    fun update(item: PlanItem) = copy(items = items.map { if (it.id == item.id) item else it })

    /** 上移（[delta] = -1）/ 下移（+1）；越界时不变。 */
    fun move(id: String, delta: Int): DayPlan {
        val i = items.indexOfFirst { it.id == id }
        val j = i + delta
        if (i < 0 || j !in items.indices) return this
        val l = items.toMutableList()
        l.add(j, l.removeAt(i))
        return copy(items = l)
    }

    /** 新项的 id：`p1`、`p2`……取未用过的最小值（今日进度按 id 记录，删掉再加不会继承旧进度以外的东西）。 */
    fun newItemId(): String = generateSequence(1) { it + 1 }.map { "p$it" }.first { id -> items.none { it.id == id } }

    companion object {
        val DEFAULT_GAP_S = 5.0..20.0
    }
}

/** 计划项的检查与"派生规则"（只含这一项的任务、预算按本项覆盖）。纯逻辑，JVM 可测。 */
object PlanCheck {
    const val MAX_MINUTES = 600.0
    const val MAX_COUNT = 500
    const val MAX_GAP_S = 600.0

    /** 剩余时长至少给这么多（分钟）：进程被杀后重开、用掉的时长超过了区间下限时，仍让任务跑一小会儿收尾。 */
    const val MIN_LEFT_MINUTES = 0.5

    /** 计划本身的问题（项间等待）。 */
    fun planIssues(plan: DayPlan): List<String> = buildList {
        val g = plan.gapS
        if (g.start < 0 || g.endInclusive > MAX_GAP_S || g.start > g.endInclusive) add("项间等待应在 0～${MAX_GAP_S.toInt()} 秒之间，且最短不大于最长")
    }

    /**
     * 一项能不能跑；空列表 = 可以。[rule] 为 null = 规则不存在（被删除了）。
     * 只检查数据，不检查健康度（那是运行时的选择，见 [DayPlan.skipUnhealthy]）。
     */
    fun issues(item: PlanItem, rule: Rule?, enabled: (Rule) -> Boolean): List<String> = buildList {
        if (rule == null) { add("规则 ${item.ruleId} 不存在（可能已删除）"); return@buildList }
        if (rule.isWildcard) { add("“${rule.name}”适用于任意视频 App，不知道该打开哪个，不能放进计划"); return@buildList }
        if (!enabled(rule)) add("规则“${rule.name}”未启用（在“任务规则”或“规则管理”里打开）")
        val task = rule.tasks.firstOrNull { it.id == item.taskId }
        if (task == null) { add("规则“${rule.name}”里没有任务 ${item.taskId}"); return@buildList }
        item.minutes?.let { m ->
            if (m.start <= 0 || m.endInclusive > MAX_MINUTES || m.start > m.endInclusive) add("时长应在 0～${MAX_MINUTES.toInt()} 分钟之间，且最短不大于最长")
        }
        item.maxCount?.let { c ->
            if (c !in 1..MAX_COUNT) add("次数上限应在 1～$MAX_COUNT 之间")
            if (task.budget?.counter == null) add("任务“${task.name}”没有计数器，不能设次数上限（请改用时长）")
        }
        val b = effectiveBudget(task.budget, item)
        val finite = b.minutes != null || (b.counter != null && b.dailyMax != null)
        if (!finite) add("任务“${task.name}”没有时长或次数上限，会一直跑下去，后面的项轮不到：请设置时长")
    }

    /** 本项生效的预算：本项的时长/次数覆盖任务自己的。 */
    fun effectiveBudget(task: TaskBudget?, item: PlanItem): TaskBudget = TaskBudget(
        minutes = item.minutes ?: task?.minutes,
        counter = task?.counter,
        dailyMax = item.maxCount ?: task?.dailyMax,
    )

    /**
     * 派生规则：只含本项的任务，预算按本项覆盖，时长扣掉今天已经用掉的 [usedMs]（进程被杀后重开、暂停后继续都不重跑整段）。
     * @return null = 今天的时长已经用完（本项视为完成）。调用前应先用 [issues] 确认可以跑。
     */
    fun derive(rule: Rule, item: PlanItem, usedMs: Long = 0): Rule? {
        val task = rule.tasks.first { it.id == item.taskId }
        val b = effectiveBudget(task.budget, item)
        val usedMin = usedMs / 60_000.0
        val minutes = b.minutes?.let { m ->
            if (usedMin >= m.endInclusive) return null
            val end = m.endInclusive - usedMin
            val start = (m.start - usedMin).coerceAtLeast(MIN_LEFT_MINUTES).coerceAtMost(end)
            start..end
        }
        return rule.copy(tasks = listOf(task.copy(budget = b.copy(minutes = minutes))))
    }

    /** 计划里每一项的问题（编辑页显示）。 */
    fun allIssues(plan: DayPlan, rules: RuleSet?, enabled: (Rule) -> Boolean): Map<String, List<String>> =
        plan.items.associate { it.id to issues(it, rules?.byId(it.ruleId), enabled) }
}

/**
 * 计划的文本编码（存 DataStore 的一个字符串）：第一行是计划设置，之后一行一项；字段 `|` 分隔、id 做 URL 编码。
 * 损坏的项行直接丢弃，不影响其他项。
 */
object DayPlanCodec {
    private const val HEAD = "plan"
    private const val ITEM = "item"
    private const val VERSION = "v1"

    fun encode(p: DayPlan): String = buildList {
        add(listOf(HEAD, VERSION, p.gapS.start, p.gapS.endInclusive, p.skipUnhealthy).joinToString("|"))
        for (i in p.items) {
            add(
                listOf(
                    ITEM, enc(i.id), enc(i.ruleId), enc(i.taskId), i.enabled,
                    i.minutes?.start ?: "", i.minutes?.endInclusive ?: "", i.maxCount ?: "",
                ).joinToString("|"),
            )
        }
    }.joinToString("\n")

    fun decode(text: String?): DayPlan {
        var plan = DayPlan()
        val items = mutableListOf<PlanItem>()
        for (line in text.orEmpty().lineSequence()) {
            val f = line.split("|")
            when {
                f.size == 5 && f[0] == HEAD && f[1] == VERSION -> {
                    val a = f[2].toDoubleOrNull()
                    val b = f[3].toDoubleOrNull()
                    plan = plan.copy(
                        gapS = if (a != null && b != null && a <= b) a..b else DayPlan.DEFAULT_GAP_S,
                        skipUnhealthy = f[4].toBooleanStrictOrNull() ?: true,
                    )
                }
                f.size == 8 && f[0] == ITEM -> runCatching {
                    val mn = f[5].takeIf { it.isNotEmpty() }?.toDouble()
                    val mx = f[6].takeIf { it.isNotEmpty() }?.toDouble()
                    require((mn == null) == (mx == null))
                    PlanItem(
                        id = dec(f[1]), ruleId = dec(f[2]), taskId = dec(f[3]),
                        enabled = f[4].toBooleanStrict(),
                        minutes = if (mn != null && mx != null) mn..mx else null,
                        maxCount = f[7].takeIf { it.isNotEmpty() }?.toInt(),
                    )
                }.getOrNull()?.let { i -> if (items.none { it.id == i.id }) items += i }
            }
        }
        return plan.copy(items = items)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")
}
