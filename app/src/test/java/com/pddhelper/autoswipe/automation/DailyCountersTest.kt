package com.pddhelper.autoswipe.automation

import com.pddhelper.autoswipe.automation.runner.CounterStore
import com.pddhelper.autoswipe.automation.runner.DailyCounters
import com.pddhelper.autoswipe.data.CounterPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 按天计数（第 9 轮任务 4）：跨天归零、持久化、只保留 7 天。 */
class DailyCountersTest {
    @Test fun `counters are per day, per rule, and survive a restart`() {
        var day = LocalDate.of(2026, 12, 6)
        val store = CounterStore.Memory()
        val c = DailyCounters(store) { day }
        repeat(3) { c.increment("r", "ad") }
        c.increment("other", "ad")
        assertEquals(3, c.get("r", "ad"))
        assertEquals(1, c.get("other", "ad"))
        // 进程重启：从存储读回
        assertEquals(3, DailyCounters(store) { day }.get("r", "ad"))
        // 跨午夜：新的一天从 0 开始，昨天的保留
        day = day.plusDays(1)
        assertEquals(0, c.get("r", "ad"))
        assertEquals(1, c.increment("r", "ad"))
        assertEquals(mapOf("ad" to 3), c.snapshot("r", day.minusDays(1)))
    }

    @Test fun `only the last 7 days are kept`() {
        var day = LocalDate.of(2026, 12, 1)
        val store = CounterStore.Memory()
        val c = DailyCounters(store) { day }
        repeat(10) { c.increment("r", "ad"); day = day.plusDays(1) }
        val days = store.values.keys.map { it.substringBefore('|') }.toSet()
        assertEquals(7, days.size)
        assertTrue(LocalDate.parse(days.min()) >= day.minusDays(7))
    }

    @Test fun `prefs encoding round trips`() {
        val m = mapOf("2026-12-06|builtin.douyin_lite|ad_reward" to 7, "2026-12-06|r|x" to 1)
        assertEquals(m, CounterPrefs.decode(CounterPrefs.encode(m)))
        assertEquals(emptyMap<String, Int>(), CounterPrefs.decode(null))
        assertEquals(mapOf("a|b|c" to 2), CounterPrefs.decode("a|b|c=2\nbroken\n=3"))
    }
}
