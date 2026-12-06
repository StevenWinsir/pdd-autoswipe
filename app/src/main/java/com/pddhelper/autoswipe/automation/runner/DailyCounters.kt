package com.pddhelper.autoswipe.automation.runner

import java.time.LocalDate

/** 计数器的持久化（Android 实现：`data/CounterPrefs`；测试用内存实现）。键形如 `2026-12-06|rule.id|ad_reward`。 */
interface CounterStore {
    fun load(): Map<String, Int>
    fun save(values: Map<String, Int>)

    /** 内存实现（测试、没有持久化时）。 */
    class Memory(initial: Map<String, Int> = emptyMap()) : CounterStore {
        var values: Map<String, Int> = initial
            private set

        override fun load() = values
        override fun save(values: Map<String, Int>) { this.values = values.toMap() }
    }
}

/**
 * 按天计数（交接书 2.11 / 第 9 轮任务 4）：键 = 日期 + 规则 id + 计数器名，跨天自动归零（新的一天是新的键），
 * 保留最近 [KEEP_DAYS] 天用于统计。日期由 [today] 给出（测试注入虚拟日历）。
 */
class DailyCounters(
    private val store: CounterStore,
    private val today: () -> LocalDate = { LocalDate.now() },
) {
    private val values: MutableMap<String, Int> = HashMap(store.load())

    @Synchronized
    fun get(ruleId: String, name: String): Int = values[key(today(), ruleId, name)] ?: 0

    /** +1 并立即持久化；返回新值。 */
    @Synchronized
    fun increment(ruleId: String, name: String): Int {
        val d = today()
        val k = key(d, ruleId, name)
        val v = (values[k] ?: 0) + 1
        values[k] = v
        prune(d)
        store.save(HashMap(values))
        return v
    }

    /** 某一天某规则的全部计数（统计/界面用）。 */
    @Synchronized
    fun snapshot(ruleId: String, day: LocalDate = today()): Map<String, Int> {
        val prefix = "$day|$ruleId|"
        return values.filterKeys { it.startsWith(prefix) }.mapKeys { it.key.removePrefix(prefix) }
    }

    private fun prune(d: LocalDate) {
        val oldest = d.minusDays(KEEP_DAYS - 1L)
        values.keys.removeAll { k -> k.substringBefore('|').let { runCatching { LocalDate.parse(it) }.getOrNull() }?.isBefore(oldest) ?: true }
    }

    companion object {
        const val KEEP_DAYS = 7
        fun key(day: LocalDate, ruleId: String, name: String) = "$day|$ruleId|$name"
    }
}
