package com.pddhelper.autoswipe.data

import android.content.Context
import com.pddhelper.autoswipe.automation.runner.CounterStore
import com.pddhelper.autoswipe.automation.runner.DailyCounters

/**
 * 按天计数的持久化（第 9 轮）：应用私有的 SharedPreferences，一行一个 `日期|规则id|计数器=值`。
 * 写入用 apply（异步落盘），进程被杀后当天的计数仍保留。
 */
class CounterPrefs(context: Context) : CounterStore {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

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

        /** 进程内共用一份（界面显示今日进度与运行时计数一致）。 */
        fun counters(context: Context): DailyCounters =
            shared ?: synchronized(this) { shared ?: DailyCounters(CounterPrefs(context)).also { shared = it } }
    }
}
