package com.pddhelper.autoswipe.automation.plan

import com.pddhelper.autoswipe.automation.runner.CounterStore
import java.time.LocalDate

/** 计划项今天的结果。 */
enum class ItemStatus(val label: String) {
    DONE("已完成"),
    FAILED("失败（规则可能失效）"),
    SKIPPED("已跳过"),
}

/** 一项今天的进度：结果（null = 还没跑完）、已用的运行时长。 */
data class ItemProgress(val status: ItemStatus? = null, val usedMs: Long = 0)

/**
 * 计划进度按天持久化（第 11 轮）：键 = 日期 + 计划项 id，跨天自然归零，保留 7 天。
 * 与按天计数共用 [CounterStore]（Android 上是单独一个 SharedPreferences 文件），值是整数：
 * `日期|项id|status` = 结果序号 + 1，`日期|项id|usedS` = 已用运行时长（秒）。
 *
 * 用途：运行中暂停/切走/切回不丢进度（内存里本来就在）；**进程被杀后重开**、或当天再点一次"按计划运行"时，
 * 已完成的项直接跳过，做到一半的项只跑剩下的时长。失败/跳过的项重新开始时会再试一次（可能用户已经修好了规则）。
 */
class PlanProgress(
    private val store: CounterStore,
    private val today: () -> LocalDate = { LocalDate.now() },
) {
    private val values: MutableMap<String, Int> = HashMap(store.load())

    @Synchronized
    fun get(itemId: String, day: LocalDate = today()): ItemProgress {
        val st = values[key(day, itemId, STATUS)]?.let { ItemStatus.entries.getOrNull(it - 1) }
        val used = (values[key(day, itemId, USED)] ?: 0) * 1000L
        return ItemProgress(st, used)
    }

    @Synchronized
    fun setStatus(itemId: String, status: ItemStatus) = put(itemId, STATUS, status.ordinal + 1)

    @Synchronized
    fun setUsed(itemId: String, usedMs: Long) = put(itemId, USED, (usedMs / 1000).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())

    /** 今天全部项的进度（主界面"今日进度"）。 */
    @Synchronized
    fun todayAll(): Map<String, ItemProgress> {
        val d = today()
        val prefix = "$d|"
        return values.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix).substringBeforeLast('|') }.toSet()
            .associateWith { get(it, d) }
    }

    /** 清空今天的计划进度（"重新开始今天的计划"）；不影响按天计数器。 */
    @Synchronized
    fun resetToday() {
        val prefix = "${today()}|"
        values.keys.removeAll { it.startsWith(prefix) }
        store.save(HashMap(values))
    }

    private fun put(itemId: String, field: String, v: Int) {
        val d = today()
        values[key(d, itemId, field)] = v
        val oldest = d.minusDays(KEEP_DAYS - 1L)
        values.keys.removeAll { k -> runCatching { LocalDate.parse(k.substringBefore('|')) }.getOrNull()?.isBefore(oldest) ?: true }
        store.save(HashMap(values))
    }

    companion object {
        const val KEEP_DAYS = 7
        private const val STATUS = "status"
        private const val USED = "usedS"
        fun key(day: LocalDate, itemId: String, field: String) = "$day|$itemId|$field"
    }
}
