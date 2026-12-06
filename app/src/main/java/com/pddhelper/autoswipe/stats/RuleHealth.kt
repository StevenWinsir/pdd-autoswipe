package com.pddhelper.autoswipe.stats

import com.pddhelper.autoswipe.automation.runner.CounterStore
import com.pddhelper.autoswipe.automation.runner.RunObserver
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleTask
import java.time.LocalDate

/**
 * 按天、按规则累计的整数指标（规则健康度用）。键 = 日期|规则id|指标，保留 [KEEP_DAYS] 天。
 * 引擎每一轮都会 [add]，所以只改内存；[flush] 由调用方定时（每 30 秒、运行结束时）落盘。
 */
class DailyMetrics(
    private val store: CounterStore,
    private val today: () -> LocalDate = { LocalDate.now() },
) {
    private val values: MutableMap<String, Int> = HashMap(store.load())
    private var dirty = false

    @Synchronized
    fun add(ruleId: String, metric: String, n: Int = 1) {
        val k = "${today()}|$ruleId|$metric"
        values[k] = (values[k] ?: 0) + n
        dirty = true
    }

    /** 最近 [days] 天（含今天）的合计。 */
    @Synchronized
    fun sum(ruleId: String, metric: String, days: Int = KEEP_DAYS): Int {
        val d = today()
        return (0 until days).sumOf { values["${d.minusDays(it.toLong())}|$ruleId|$metric"] ?: 0 }
    }

    @Synchronized
    fun flush() {
        if (!dirty) return
        val oldest = today().minusDays(KEEP_DAYS - 1L)
        values.keys.removeAll { k -> runCatching { LocalDate.parse(k.substringBefore('|')) }.getOrNull()?.isBefore(oldest) ?: true }
        store.save(HashMap(values))
        dirty = false
    }

    companion object {
        const val KEEP_DAYS = 7
    }
}

/** 规则健康度用到的指标名。 */
object HealthMetric {
    const val TICKS = "ticks"
    const val MATCHED = "matched"
    const val EXPECT_OK = "expectOk"
    const val EXPECT_FAIL = "expectFail"
    const val L3 = "l3"
    const val L4 = "l4"
    const val UNKNOWN_POPUP = "unknownPopup"
}

/** 引擎事件 → 健康度指标（[RunObserver]）。 */
class HealthRecorder(private val metrics: DailyMetrics) : RunObserver {
    override fun onTick(rule: Rule, task: RuleTask, sceneId: String?, runningMs: Long) {
        metrics.add(rule.id, HealthMetric.TICKS)
        if (sceneId != null) metrics.add(rule.id, HealthMetric.MATCHED)
    }

    override fun onExpect(rule: Rule, ok: Boolean) = metrics.add(rule.id, if (ok) HealthMetric.EXPECT_OK else HealthMetric.EXPECT_FAIL)

    override fun onRecovery(rule: Rule, task: RuleTask, level: Int) {
        when (level) {
            3 -> metrics.add(rule.id, HealthMetric.L3)
            4 -> metrics.add(rule.id, HealthMetric.L4)
        }
    }

    override fun onUnknownPopup(rule: Rule) = metrics.add(rule.id, HealthMetric.UNKNOWN_POPUP)
}

/**
 * 一份规则最近 7 天的健康度（交接书 2.10）：场景命中率、expect 失败次数、恢复阶梯 L3/L4 次数、未知弹窗次数。
 *
 * 警告（任一条成立 = 不健康：主界面/规则管理页显示黄色警告，计划默认跳过）：
 * - `tap.expect` 至少 [MIN_EXPECTS] 次且失败率 > [MAX_EXPECT_FAIL_RATE]（点了之后经常没进入期望页面 = 规则过时的主要信号）；
 * - 场景识别至少 [MIN_TICKS] 轮且命中率 < [MIN_HIT_RATE]（经常认不出页面）；
 * - L4（放弃任务）≥ [MAX_L4] 次。
 * 未知弹窗多只提示（弹窗库可以补），不算不健康。
 */
data class RuleHealth(
    val ticks: Int = 0,
    val matched: Int = 0,
    val expectOk: Int = 0,
    val expectFail: Int = 0,
    val l3: Int = 0,
    val l4: Int = 0,
    val unknownPopups: Int = 0,
) {
    val hasData: Boolean get() = ticks > 0

    /** 场景命中率；数据太少时为 null。 */
    val hitRate: Double? get() = if (ticks >= MIN_TICKS) matched.toDouble() / ticks else null

    val expectTotal: Int get() = expectOk + expectFail

    /** expect 失败率；数据太少时为 null。 */
    val expectFailRate: Double? get() = if (expectTotal >= MIN_EXPECTS) expectFail.toDouble() / expectTotal else null

    val warnings: List<String>
        get() = buildList {
            expectFailRate?.let { if (it > MAX_EXPECT_FAIL_RATE) add("点击后经常没进入期望页面（失败 $expectFail/$expectTotal）") }
            hitRate?.let { if (it < MIN_HIT_RATE) add("经常认不出页面（命中率 ${pct(it)}）") }
            if (l4 >= MAX_L4) add("近 7 天 $l4 次放弃任务（L4）")
        }

    val healthy: Boolean get() = warnings.isEmpty()

    /** 一行摘要，如"近 7 天：命中率 96% · expect 失败 1/20 · L3 2 · L4 0 · 未知弹窗 1"。 */
    fun summary(): String {
        if (!hasData) return "近 7 天没有运行数据"
        val parts = mutableListOf<String>()
        parts += "命中率 " + (hitRate?.let(::pct) ?: "${pct(matched.toDouble() / ticks)}（样本少）")
        if (expectTotal > 0) parts += "expect 失败 $expectFail/$expectTotal"
        parts += "L3 $l3"
        parts += "L4 $l4"
        if (unknownPopups > 0) parts += "未知弹窗 $unknownPopups"
        return "近 7 天：" + parts.joinToString(" · ")
    }

    companion object {
        const val MIN_TICKS = 50
        const val MIN_HIT_RATE = 0.6
        const val MIN_EXPECTS = 5
        const val MAX_EXPECT_FAIL_RATE = 0.3
        const val MAX_L4 = 2

        fun of(metrics: DailyMetrics, ruleId: String) = RuleHealth(
            ticks = metrics.sum(ruleId, HealthMetric.TICKS),
            matched = metrics.sum(ruleId, HealthMetric.MATCHED),
            expectOk = metrics.sum(ruleId, HealthMetric.EXPECT_OK),
            expectFail = metrics.sum(ruleId, HealthMetric.EXPECT_FAIL),
            l3 = metrics.sum(ruleId, HealthMetric.L3),
            l4 = metrics.sum(ruleId, HealthMetric.L4),
            unknownPopups = metrics.sum(ruleId, HealthMetric.UNKNOWN_POPUP),
        )

        private fun pct(v: Double) = "${(v * 100).toInt()}%"
    }
}

/**
 * 目标 App 版本变化（交接书 2.10）：记住每个包名上次运行时的 versionName；变了就提示"App 已更新，规则可能需要重新采样"，
 * 直到用户确认（[acknowledge]）。另外与规则的 `appVersionHint`（如 `≥ 12.3`）比较：低于提示的最低版本也提示。纯逻辑。
 */
object AppVersionCheck {
    /** 版本提示里的最低版本：`≥ 12.3` / `>=12.3` / `12.3+` → `12.3`；写不成这种形式（如"未采样（草稿）"）为 null。 */
    fun minVersion(hint: String?): String? {
        val h = hint?.trim() ?: return null
        Regex("^(?:≥|>=)\\s*(\\d+(?:\\.\\d+)*)").find(h)?.let { return it.groupValues[1] }
        Regex("^(\\d+(?:\\.\\d+)*)\\s*\\+$").find(h)?.let { return it.groupValues[1] }
        return null
    }

    /** 逐段数值比较（`12.10 > 12.9`），段数不同时缺的段按 0；非数字后缀（如 `-beta`）忽略。 */
    fun compare(a: String, b: String): Int {
        fun parts(v: String) = v.split('.').map { seg -> seg.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    /**
     * 需要提示的话（null = 没事）。[acknowledged] = 用户已确认过的版本（确认后同一版本不再提示）；
     * [installed] = 当前安装的版本（null = 没装或读不到）。
     */
    fun notice(ruleName: String, hint: String?, acknowledged: String?, installed: String?): String? {
        installed ?: return null
        if (acknowledged != null && acknowledged != installed) {
            return "“$ruleName”的 App 已从 $acknowledged 更新到 $installed，规则可能需要重新采样"
        }
        val min = minVersion(hint)
        if (min != null && compare(installed, min) < 0 && acknowledged != installed) {
            return "“$ruleName”的 App 版本 $installed 低于规则要求的 $min，规则可能不适用"
        }
        return null
    }
}
