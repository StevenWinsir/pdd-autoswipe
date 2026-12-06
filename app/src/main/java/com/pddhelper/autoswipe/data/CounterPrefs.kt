package com.pddhelper.autoswipe.data

import android.content.Context
import com.pddhelper.autoswipe.automation.runner.CounterStore
import com.pddhelper.autoswipe.automation.runner.DailyCounters

/**
 * 按天计数的持久化（第 9 轮）：应用私有的 SharedPreferences，一行一个 `日期|规则id|计数器=值`。
 * 写入用 apply（异步落盘），进程被杀后当天的计数仍保留。
 */
class CounterPrefs(context: Context, file: String = FILE) : CounterStore {
    private val prefs = context.applicationContext.getSharedPreferences(file, Context.MODE_PRIVATE)

    override fun load(): Map<String, Int> = decode(prefs.getString(KEY, null))

    override fun save(values: Map<String, Int>) { prefs.edit().putString(KEY, encode(values)).apply() }

    companion object {
        private const val FILE = "daily_counters"
        private const val KEY = "v1"

        fun encode(values: Map<String, Int>): String = values.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}=${it.value}" }

        fun decode(s: String?): Map<String, Int> = s.orEmpty().lineSequence().mapNotNull { line ->
            val i = line.lastIndexOf('=')
            if (i <= 0) null else line.substring(i + 1).toIntOrNull()?.let { line.substring(0, i) to it }
        }.toMap()

        @Volatile
        private var shared: DailyCounters? = null

        @Volatile
        private var sharedPlan: com.pddhelper.autoswipe.automation.plan.PlanProgress? = null

        @Volatile
        private var sharedHealth: com.pddhelper.autoswipe.stats.DailyMetrics? = null

        /** 进程内共用一份（界面显示今日进度与运行时计数一致）。 */
        fun counters(context: Context): DailyCounters =
            shared ?: synchronized(this) { shared ?: DailyCounters(CounterPrefs(context)).also { shared = it } }

        /** 第 11 轮：每日计划的进度（按天，进程被杀后重开仍在）。 */
        fun planProgress(context: Context): com.pddhelper.autoswipe.automation.plan.PlanProgress =
            sharedPlan ?: synchronized(this) {
                sharedPlan ?: com.pddhelper.autoswipe.automation.plan.PlanProgress(CounterPrefs(context, "plan_progress")).also { sharedPlan = it }
            }

        /** 第 11 轮：规则健康度指标（按天，保留 7 天；运行中只改内存，定时落盘）。 */
        fun health(context: Context): com.pddhelper.autoswipe.stats.DailyMetrics =
            sharedHealth ?: synchronized(this) {
                sharedHealth ?: com.pddhelper.autoswipe.stats.DailyMetrics(CounterPrefs(context, "rule_health")).also { sharedHealth = it }
            }
    }
}
