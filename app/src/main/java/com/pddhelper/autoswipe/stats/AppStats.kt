package com.pddhelper.autoswipe.stats

import com.pddhelper.autoswipe.automation.plan.ItemStatus
import com.pddhelper.autoswipe.automation.runner.RunObserver
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleTask
import com.pddhelper.autoswipe.state.AutoPauseReason
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 一次运行里某个 App（规则）某个任务的明细（交接书 2.11 / 第 11 轮）：运行时长、本次各计数器增加了多少、
 * 自动暂停原因、恢复阶梯各级次数、（按计划运行时）该项的结果。只有 id、名称、计数和时长，不含页面文字。
 */
data class AppStat(
    val ruleId: String,
    val ruleName: String,
    val taskId: String,
    val taskName: String,
    /** 运行中时长（不含暂停/休息）。 */
    val runningMs: Long = 0,
    /** 本次运行里各计数器 +1 的次数（今日总数看 DailyCounters）。 */
    val counts: Map<String, Int> = emptyMap(),
    /** 恢复阶梯级别（1～4）→ 次数。 */
    val recoveries: Map<Int, Int> = emptyMap(),
    val pauses: Map<AutoPauseReason, Int> = emptyMap(),
    /** 按计划运行时该项的结果；null = 不是计划项或还没结束。 */
    val result: ItemStatus? = null,
) {
    val key: String get() = "$ruleId/$taskId"
}

/**
 * 边运行边累计按 App / 按任务的明细（[RunObserver]）。时长：每一轮把"运行中累计时长"的增量记到上一轮的（规则, 任务）名下；
 * 自动暂停记到暂停时正在跑的（规则, 任务）名下。线程安全（引擎协程写、统计落盘协程读）。
 */
class AppStatsTracker : RunObserver {
    private val stats = LinkedHashMap<String, AppStat>()
    private var lastKey: String? = null
    private var lastRunningMs: Long? = null

    @Synchronized
    override fun onTick(rule: Rule, task: RuleTask, sceneId: String?, runningMs: Long) {
        val k = ensure(rule, task)
        val prevKey = lastKey
        val prevMs = lastRunningMs
        if (prevKey != null && prevMs != null && runningMs > prevMs) {
            stats[prevKey] = stats.getValue(prevKey).let { it.copy(runningMs = it.runningMs + (runningMs - prevMs)) }
        }
        lastKey = k
        lastRunningMs = runningMs
    }

    @Synchronized
    override fun onRecovery(rule: Rule, task: RuleTask, level: Int) {
        val k = ensure(rule, task)
        stats[k] = stats.getValue(k).let { it.copy(recoveries = it.recoveries + (level to (it.recoveries[level] ?: 0) + 1)) }
    }

    @Synchronized
    override fun onCount(rule: Rule, task: RuleTask, name: String, value: Int) {
        val k = ensure(rule, task)
        stats[k] = stats.getValue(k).let { it.copy(counts = it.counts + (name to (it.counts[name] ?: 0) + 1)) }
    }

    /** 新开了一次自动暂停：记到当前（规则, 任务）名下；还没进入任何规则时不记（总数在 SessionRecord 里）。 */
    @Synchronized
    fun onAutoPause(reason: AutoPauseReason) {
        val k = lastKey ?: return
        stats[k] = stats.getValue(k).let { it.copy(pauses = it.pauses + (reason to (it.pauses[reason] ?: 0) + 1)) }
    }

    /** 计划项的结果（跳过的项也记一行，时长为 0）。 */
    @Synchronized
    fun setResult(ruleId: String, ruleName: String, taskId: String, taskName: String, result: ItemStatus) {
        val k = "$ruleId/$taskId"
        stats[k] = (stats[k] ?: AppStat(ruleId, ruleName, taskId, taskName)).copy(result = result)
    }

    /** 计划进入下一项（项间等待不计入任何项的时长）。 */
    @Synchronized
    fun cut() {
        lastKey = null
        lastRunningMs = null
    }

    @Synchronized
    fun snapshot(): List<AppStat> = stats.values.toList()

    private fun ensure(rule: Rule, task: RuleTask): String {
        val k = "${rule.id}/${task.id}"
        if (k !in stats) stats[k] = AppStat(rule.id, rule.name, task.id, task.name)
        return k
    }
}

/** 按 App 汇总（统计页）：同一规则的各任务合并。 */
data class AppSummary(
    val ruleId: String,
    val ruleName: String,
    val runningMs: Long,
    val counts: Map<String, Int>,
    val recoveries: Map<Int, Int>,
    val pauses: Int,
    val tasks: List<AppStat>,
)

object AppStatsAggregate {
    /** 把多次运行的明细按（规则, 任务）合并，再按规则分组；按运行时长从多到少。 */
    fun byApp(records: List<SessionRecord>): List<AppSummary> {
        val merged = LinkedHashMap<String, AppStat>()
        for (r in records) for (a in r.apps) {
            val m = merged[a.key]
            merged[a.key] = if (m == null) a.copy(result = null) else m.copy(
                runningMs = m.runningMs + a.runningMs,
                counts = sum(m.counts, a.counts),
                recoveries = sum(m.recoveries, a.recoveries),
                pauses = sum(m.pauses, a.pauses),
            )
        }
        return merged.values.groupBy { it.ruleId }.map { (id, ts) ->
            AppSummary(
                ruleId = id,
                ruleName = ts.first().ruleName,
                runningMs = ts.sumOf { it.runningMs },
                counts = ts.fold(emptyMap()) { acc, t -> sum(acc, t.counts) },
                recoveries = ts.fold(emptyMap()) { acc, t -> sum(acc, t.recoveries) },
                pauses = ts.sumOf { it.pauses.values.sum() },
                tasks = ts.sortedByDescending { it.runningMs },
            )
        }.sortedByDescending { it.runningMs }
    }

    private fun <K> sum(a: Map<K, Int>, b: Map<K, Int>): Map<K, Int> = (a.keys + b.keys).associateWith { (a[it] ?: 0) + (b[it] ?: 0) }
}

/**
 * [AppStat] 列表的文本编码（SessionRecord 第 14 个字段）：条目用 `;` 分隔，字段用 `~` 分隔，字符串 URL 编码，
 * 映射写成 `k:v,k:v`。损坏的条目丢弃。
 */
object AppStatCodec {
    fun encode(list: List<AppStat>): String = list.joinToString(";") { a ->
        listOf(
            enc(a.ruleId), enc(a.ruleName), enc(a.taskId), enc(a.taskName), a.runningMs,
            a.counts.entries.joinToString(",") { "${enc(it.key)}:${it.value}" },
            a.recoveries.entries.joinToString(",") { "${it.key}:${it.value}" },
            a.pauses.entries.joinToString(",") { "${it.key.name}:${it.value}" },
            a.result?.name ?: "",
        ).joinToString("~")
    }

    fun decode(s: String): List<AppStat> = s.split(";").filter { it.isNotBlank() }.mapNotNull { e ->
        runCatching {
            val f = e.split("~")
            require(f.size == 9)
            AppStat(
                ruleId = dec(f[0]), ruleName = dec(f[1]), taskId = dec(f[2]), taskName = dec(f[3]),
                runningMs = f[4].toLong().also { require(it >= 0) },
                counts = map(f[5]) { dec(it) },
                recoveries = map(f[6]) { it.toInt() },
                pauses = map(f[7]) { AutoPauseReason.valueOf(it) },
                result = f[8].takeIf { it.isNotEmpty() }?.let { ItemStatus.valueOf(it) },
            )
        }.getOrNull()
    }

    private fun <K> map(s: String, key: (String) -> K): Map<K, Int> =
        if (s.isEmpty()) emptyMap() else s.split(",").associate { kv ->
            val i = kv.lastIndexOf(':')
            key(kv.substring(0, i)) to kv.substring(i + 1).toInt().also { require(it >= 0) }
        }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")
}
