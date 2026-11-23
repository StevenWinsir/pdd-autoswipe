package com.pddhelper.autoswipe.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class DebugLogTest {
    private val today = LocalDate.of(2026, 11, 22)

    @Test fun nameRoundTrip() {
        assertEquals("log-2026-11-22.txt", LogFiles.nameFor(today))
        assertEquals(today, LogFiles.dateOf(LogFiles.nameFor(today)))
        assertNull(LogFiles.dateOf("notes.txt"))
        assertNull(LogFiles.dateOf("log-2026-13-40.txt"))
    }

    @Test fun keepsOnlyLastSevenDaysIncludingToday() {
        val names = (0..10).map { LogFiles.nameFor(today.minusDays(it.toLong())) }
        val expired = LogFiles.expired(names, today)
        // 今天及前 6 天保留；第 7 天起（共 4 个）删除
        assertEquals(4, expired.size)
        assertTrue(LogFiles.nameFor(today.minusDays(6)) !in expired)
        assertTrue(LogFiles.nameFor(today.minusDays(7)) in expired)
    }

    @Test fun neverDeletesUnknownFiles() {
        assertTrue(LogFiles.expired(listOf("readme.txt", "log-bad.txt"), today).isEmpty())
    }

    @Test fun exportOrderIsChronological() {
        val names = listOf(today, today.minusDays(2), today.minusDays(1)).map(LogFiles::nameFor) + "other"
        assertEquals(
            listOf(today.minusDays(2), today.minusDays(1), today).map(LogFiles::nameFor),
            LogFiles.inOrder(names),
        )
    }

    @Test fun lineFormat() {
        assertEquals("00:00:01.500 hello", LogFiles.line(1500, ZoneId.of("UTC"), "hello"))
    }
}
