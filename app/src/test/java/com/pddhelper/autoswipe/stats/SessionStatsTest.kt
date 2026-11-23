package com.pddhelper.autoswipe.stats

import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class SessionStatsTest {
    private val stats = SchedulerStats(swipes = 42, revisits = 3, longDwells = 4, shortSwipes = 2, sessions = 2, rests = 1)

    @Test fun trackerCountsAutoPauseEpisodesAndReasons() {
        val t = SessionTracker(1000, "佛系")
        assertTrue(t.onState(RunState.AutoPaused(AutoPauseReason.LEFT_APP)))
        // 暂停中原因变化：仍是同一次暂停，不重复计
        assertEquals(false, t.onState(RunState.AutoPaused(AutoPauseReason.NOT_VIDEO_PAGE)))
        t.onState(RunState.Running)
        assertTrue(t.onState(RunState.AutoPaused(AutoPauseReason.LEFT_APP)))
        t.onState(RunState.Running)
        assertTrue(t.onState(RunState.AutoPaused(AutoPauseReason.USER_TOUCH)))
        t.onState(RunState.ManualPaused) // 自动暂停 → 手动暂停
        t.onState(RunState.Running)
        t.onState(RunState.ManualPaused)
        val r = t.snapshot(stats, 5000, EndCause.USER)
        assertEquals(3, r.autoPauses)
        assertEquals(2, r.pauseReasons[AutoPauseReason.LEFT_APP])
        assertEquals(1, r.pauseReasons[AutoPauseReason.USER_TOUCH])
        assertEquals(2, r.manualPauses)
        assertEquals(42, r.swipes)
        assertEquals(4000, r.durationMs)
    }

    @Test fun gestureCancelsAreDerivedFromReasons() {
        val t = SessionTracker(0, "x")
        t.onState(RunState.AutoPaused(AutoPauseReason.GESTURE_CANCELLED)); t.onState(RunState.Running)
        t.onState(RunState.AutoPaused(AutoPauseReason.GESTURE_CANCELLED))
        assertEquals(2, t.snapshot(stats, 1, EndCause.USER).gestureCancels)
    }

    @Test fun codecRoundTripIncludingSpecialProfileName() {
        val r = SessionRecord(
            1_700_000_000_000, 1_700_000_900_000, "我的|方案 a=b,c:d",
            42, 3, 4, 2, 2, 1, 2,
            mapOf(AutoPauseReason.LEFT_APP to 3, AutoPauseReason.LIVE_ROOM to 1), EndCause.TIMER,
        )
        assertEquals(r, SessionCodec.decode(SessionCodec.encode(r)))
        val empty = r.copy(pauseReasons = emptyMap())
        assertEquals(empty, SessionCodec.decode(SessionCodec.encode(empty)))
    }

    @Test fun corruptLinesAreDroppedNotFatal() {
        val good = SessionCodec.encode(SessionRecord(1, 2, "a"))
        val text = listOf("garbage", good, "v1|1|2", "v1|x|2|a|0|0|0|0|0|0|0|USER|", "v1|1|2|a|0|0|0|0|0|0|0|NOPE|", "v1|1|2|a|0|0|0|0|0|0|0|USER|LEFT_APP:-1").joinToString("\n")
        val out = SessionCodec.decodeAll(text)
        assertEquals(1, out.size)
        assertNull(SessionCodec.decode(""))
    }

    @Test fun mergeReplacesSameRunKeepsNewestFirstAndCaps() {
        val a = SessionRecord(100, 200, "p", swipes = 1)
        val a2 = a.copy(endedAtMs = 300, swipes = 9, cause = EndCause.USER)
        val b = SessionRecord(500, 600, "p")
        var list = SessionCodec.merge(emptyList(), a)
        list = SessionCodec.merge(list, b)
        list = SessionCodec.merge(list, a2)
        assertEquals(listOf(500L, 100L), list.map { it.startedAtMs })
        assertEquals(9, list.last().swipes)
        val many = (1..250).fold(emptyList<SessionRecord>()) { acc, i -> SessionCodec.merge(acc, SessionRecord(i.toLong(), i + 1L, "p")) }
        assertEquals(SessionCodec.MAX_RECORDS, many.size)
        assertEquals(250L, many.first().startedAtMs)
    }

    @Test fun leftoverRunningRecordsBecomeInterrupted() {
        val list = listOf(SessionRecord(1, 2, "a", cause = EndCause.RUNNING), SessionRecord(3, 4, "b", cause = EndCause.USER))
        val fixed = SessionCodec.markInterrupted(list)
        assertEquals(EndCause.INTERRUPTED, fixed[0].cause)
        assertEquals(EndCause.USER, fixed[1].cause)
    }

    @Test fun tagMatchesStartTimeInGivenZone() {
        assertEquals("19700101-000000", SessionRecord.tagOf(0, ZoneId.of("UTC")))
        assertEquals("19700101-080000", SessionRecord.tagOf(0, ZoneId.of("Asia/Shanghai")))
    }

    @Test fun formatDuration() {
        assertEquals("45 秒", StatsFormat.duration(45_000))
        assertEquals("2 分 5 秒", StatsFormat.duration(125_000))
        assertEquals("1 时 2 分 3 秒", StatsFormat.duration(3_723_000))
        assertEquals("0 秒", StatsFormat.duration(-5))
    }

    @Test fun reasonSharesSortedWithPercent() {
        val r = SessionRecord(0, 1, "p", pauseReasons = mapOf(
            AutoPauseReason.LIVE_ROOM to 1, AutoPauseReason.LEFT_APP to 2, AutoPauseReason.USER_TOUCH to 1,
        ))
        val s = StatsFormat.reasonShares(r)
        assertEquals(AutoPauseReason.LEFT_APP, s[0].reason)
        assertEquals(50, s[0].percent)
        assertEquals(3, s.size)
        assertTrue(StatsFormat.reasonShares(SessionRecord(0, 1, "p")).isEmpty())
        assertNotNull(s.firstOrNull { it.reason == AutoPauseReason.LIVE_ROOM })
    }
}
