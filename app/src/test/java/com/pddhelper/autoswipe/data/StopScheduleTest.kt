package com.pddhelper.autoswipe.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class StopScheduleTest {
    private val now = LocalDateTime.of(2026, 11, 22, 21, 30, 0)

    @Test fun `after minutes`() {
        assertEquals(5 * 60_000L, StopSchedule.delayMs(StopSchedule.AfterMinutes(5), now))
    }

    @Test fun `at time later today and tomorrow when passed`() {
        assertEquals(30 * 60_000L, StopSchedule.delayMs(StopSchedule.AtTime(22, 0), now))
        assertEquals((2 * 60 + 30) * 60_000L + 0, StopSchedule.delayMs(StopSchedule.AtTime(0, 0), now))
        // 恰好等于当前时刻 → 视为已过，指明天
        assertEquals(24 * 3600_000L, StopSchedule.delayMs(StopSchedule.AtTime(21, 30), now))
    }

    @Test fun `off and invalid give null`() {
        assertNull(StopSchedule.delayMs(StopSchedule.Off, now))
        assertNull(StopSchedule.delayMs(StopSchedule.AfterMinutes(0), now))
        assertNull(StopSchedule.delayMs(StopSchedule.AfterMinutes(StopSchedule.MAX_MINUTES + 1), now))
        assertNull(StopSchedule.delayMs(StopSchedule.AtTime(24, 0), now))
        assertNotNull(StopSchedule.validate(StopSchedule.AtTime(10, 60)))
    }

    @Test fun `encode decode`() {
        for (s in listOf(StopSchedule.Off, StopSchedule.AfterMinutes(45), StopSchedule.AtTime(7, 5))) {
            assertEquals(s, StopSchedule.decode(StopSchedule.encode(s)))
        }
        assertEquals(StopSchedule.Off, StopSchedule.decode("after:abc"))
        assertEquals(StopSchedule.Off, StopSchedule.decode("at:99:1"))
        assertEquals(StopSchedule.Off, StopSchedule.decode(null))
    }
}
