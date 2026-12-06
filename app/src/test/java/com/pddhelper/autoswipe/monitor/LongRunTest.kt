package com.pddhelper.autoswipe.monitor

import android.app.ApplicationExitInfo
import com.pddhelper.autoswipe.automation.EngineTestKit
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 第 13 轮：设备保护、长稳报告、退出原因、崩溃摘要、本机自检。 */
class LongRunTest {
    private fun s(min: Double, memMb: Int = 100, batt: Int = 80, chg: Boolean = false, temp: Int? = 350, threads: Int = 40, fds: Int = 120) =
        DeviceSample((min * 60_000).toLong(), heapKb = 20L * 1024, nativeKb = 30L * 1024, pssKb = memMb * 1024L,
            threads = threads, fds = fds, batteryPct = batt, charging = chg, tempDeciC = temp)

    // ------------------------------------------------------------ 设备保护

    @Test fun `overheat pauses only from running or non-sticky auto pause`() {
        val p = DeviceProtection { DeviceGuardConfig(15, 45) }
        assertEquals(DeviceAction.None, p.evaluate(s(0.0, temp = 449), RunState.Running))
        assertEquals(DeviceAction.PauseOverheat(450), p.evaluate(s(0.5, temp = 450), RunState.Running))
        val q = DeviceProtection { DeviceGuardConfig(15, 45) }
        assertTrue(q.evaluate(s(0.0, temp = 470), RunState.AutoPaused(AutoPauseReason.USER_TOUCH)) is DeviceAction.PauseOverheat)
        // 安全闸门的暂停不被覆盖；手动暂停/休息不动
        for (st in listOf(RunState.AutoPaused(AutoPauseReason.SAFETY_BLOCKED), RunState.ManualPaused, RunState.Resting, RunState.Idle, RunState.Stopped)) {
            assertEquals("$st", DeviceAction.None, DeviceProtection { DeviceGuardConfig(15, 45) }.evaluate(s(0.0, temp = 480), st))
        }
        // 关闭 / 读不到温度
        assertEquals(DeviceAction.None, DeviceProtection { DeviceGuardConfig(15, 0) }.evaluate(s(0.0, temp = 520), RunState.Running))
        assertEquals(DeviceAction.None, DeviceProtection { DeviceGuardConfig(15, 45) }.evaluate(s(0.0, temp = null), RunState.Running))
    }

    @Test fun `overheat resumes only after cooling below threshold minus 3 for at least 3 minutes`() {
        val p = DeviceProtection { DeviceGuardConfig(15, 45) }
        val paused = RunState.AutoPaused(AutoPauseReason.OVERHEAT)
        assertTrue(p.evaluate(s(0.0, temp = 460), RunState.Running) is DeviceAction.PauseOverheat)
        assertEquals("刚降到 42 ℃，不到 3 分钟", DeviceAction.None, p.evaluate(s(1.0, temp = 420), paused))
        assertEquals("3 分钟了但还有 43 ℃", DeviceAction.None, p.evaluate(s(3.5, temp = 430), paused))
        assertEquals(DeviceAction.ResumeCooled(420), p.evaluate(s(4.0, temp = 420), paused))
        // 读不到温度时不恢复
        val r = DeviceProtection { DeviceGuardConfig(15, 45) }
        r.evaluate(s(0.0, temp = 460), RunState.Running)
        assertEquals(DeviceAction.None, r.evaluate(s(10.0, temp = null), paused))
        // 用户把过热保护关掉：降温条件视为满足，等够时间后恢复
        var cfg = DeviceGuardConfig(15, 45)
        val t = DeviceProtection { cfg }
        t.evaluate(s(0.0, temp = 460), RunState.Running)
        cfg = DeviceGuardConfig(15, 0)
        assertTrue(t.evaluate(s(3.0, temp = 460), paused) is DeviceAction.ResumeCooled)
    }

    @Test fun `low battery stops after two consecutive samples and never while charging`() {
        val p = DeviceProtection { DeviceGuardConfig(15, 45) }
        assertEquals(DeviceAction.None, p.evaluate(s(0.0, batt = 15), RunState.Running))
        assertEquals(DeviceAction.StopLowBattery(14), p.evaluate(s(0.5, batt = 14), RunState.ManualPaused))
        val q = DeviceProtection { DeviceGuardConfig(15, 45) }
        q.evaluate(s(0.0, batt = 10), RunState.Running)
        assertEquals("中间回升：重新计数", DeviceAction.None, q.evaluate(s(0.5, batt = 16), RunState.Running))
        assertEquals(DeviceAction.None, q.evaluate(s(1.0, batt = 10), RunState.Running))
        val c = DeviceProtection { DeviceGuardConfig(15, 45) }
        repeat(5) { assertEquals(DeviceAction.None, c.evaluate(s(it.toDouble(), batt = 5, chg = true), RunState.Running)) }
        val off = DeviceProtection { DeviceGuardConfig(0, 45) }
        repeat(3) { assertEquals(DeviceAction.None, off.evaluate(s(it.toDouble(), batt = 3), RunState.Running)) }
        val unknown = DeviceProtection { DeviceGuardConfig(15, 45) }
        repeat(3) { assertEquals(DeviceAction.None, unknown.evaluate(s(it.toDouble(), batt = -1), RunState.Running)) }
    }

    @Test fun `config validation`() {
        assertNull(DeviceGuardConfig.validate(DeviceGuardConfig()))
        assertNull(DeviceGuardConfig.validate(DeviceGuardConfig(0, 0)))
        assertNotNull(DeviceGuardConfig.validate(DeviceGuardConfig(3, 45)))
        assertNotNull(DeviceGuardConfig.validate(DeviceGuardConfig(15, 60)))
        assertTrue("关闭" in DeviceGuardConfig.describe(DeviceGuardConfig(0, 0)))
    }

    // ------------------------------------------------------------ 长稳报告

    @Test fun `stable two hour run`() {
        // 2 小时、30 秒一次；内存在 100～104 MB 之间小幅波动，电量 90 → 70，温度最高 39 ℃
        val samples = (0..240).map { i -> s(i * 0.5, memMb = 100 + (i % 5), batt = 90 - i / 12, temp = 350 + (i % 40)) }
        val r = LongRunReport.of(1_000, 2 * 3_600_000L, samples)!!
        assertEquals(241, r.samples)
        assertTrue("斜率接近 0：${r.memSlopeMbPerH}", kotlin.math.abs(r.memSlopeMbPerH!!) < 2.0)
        assertEquals(10.0, r.drainPctPerH!!, 0.1)
        assertEquals(389, r.maxTempDeciC)
        assertTrue(r.warnings.toString(), r.stable)
        assertTrue(r.logLine().startsWith("LONGRUN durMin=120 samples=241 memMb=100/104/"))
        assertTrue(r.logLine().endsWith("verdict=STABLE"))
    }

    @Test fun `leaking run is flagged and warmup is excluded`() {
        // 前 10 分钟从 60 涨到 100（预热，不算）；之后每小时涨 30 MB
        val samples = (0..240).map { i ->
            val min = i * 0.5
            val mem = if (min < 10) 60 + (min * 4).toInt() else 100 + ((min - 10) / 2).toInt()
            s(min, memMb = mem, threads = 40 + i / 4, fds = 120)
        }
        val r = LongRunReport.of(0, 2 * 3_600_000L, samples)!!
        assertEquals(30.0, r.memSlopeMbPerH!!, 1.0)
        assertTrue(r.warnings.toString(), r.warnings.any { "内存持续上涨" in it })
        assertTrue(r.warnings.any { "线程数上涨" in it })
        assertFalse(r.stable)
    }

    @Test fun `charging segments are excluded from drain and short runs give no trend`() {
        val samples = (0..60).map { i -> s(i * 0.5, batt = if (i < 40) 80 - i / 4 else 70 + (i - 40) / 4, chg = i >= 40) }
        val r = LongRunReport.of(0, 30 * 60_000L, samples)!!
        assertNull("预热后只剩 20 分钟、刚好够；不到时为 null", LongRunReport.of(0, 25 * 60_000L, samples.take(50))!!.memSlopeMbPerH)
        assertEquals(39 * 30_000L, r.dischargeMs)
        assertEquals(9 * 3_600_000.0 / (39 * 30_000), r.drainPctPerH!!, 0.01)
        val short = LongRunReport.of(0, 5 * 60_000L, (0..10).map { s(it * 0.5) })!!
        assertNull(short.memSlopeMbPerH); assertNull(short.drainPctPerH)
        assertNull(LongRunReport.of(0, 0, emptyList()))
    }

    @Test fun `overheat and low battery are reported`() {
        val r = LongRunReport.of(0, 60_000, listOf(s(0.0, temp = 470)), overheatPauses = 2, lowBatteryStop = true)!!
        assertTrue(r.warnings.any { "过热暂停 2 次" in it })
        assertTrue(r.warnings.any { "低电量" in it })
        assertTrue(r.warnings.any { "最高温度 47.0" in it })
    }

    @Test fun `codec round trip keeps newest twenty and drops bad lines`() {
        val r = LongRunReport.of(5, 3_600_000, (0..120).map { s(it * 0.5, memMb = 100 + it / 10) })!!
        val back = LongRunCodec.decode(LongRunCodec.encode(r))!!
        assertEquals(r.copy(memSlopeMbPerH = back.memSlopeMbPerH, drainPctPerH = back.drainPctPerH), back)
        assertEquals(r.memSlopeMbPerH!!, back.memSlopeMbPerH!!, 0.05)
        var text: String? = "garbage\nr1|1|2"
        repeat(25) { i -> text = LongRunCodec.prepend(text, r.copy(startedAtWall = i.toLong())) }
        val all = LongRunCodec.decodeAll(text)
        assertEquals(LongRunCodec.KEEP, all.size)
        assertEquals(24L, all.first().startedAtWall)
        val noTemp = LongRunReport.of(0, 60_000, listOf(s(0.0, temp = null, batt = -1)))!!
        assertEquals(noTemp, LongRunCodec.decode(LongRunCodec.encode(noTemp)))
    }

    @Test fun `sample buffer is bounded and keeps the last sample`() {
        val b = SampleBuffer()
        repeat(5000) { b.add(s(it * 0.5)) }
        val all = b.all()
        assertTrue(all.size <= SampleBuffer.MAX)
        assertEquals(0L, all.first().atMs)
        assertEquals(4999 * 30_000L, all.last().atMs)
        assertTrue(all.zipWithNext().all { (a, c) -> a.atMs < c.atMs })
    }

    @Test fun `health log line has numbers only`() {
        val line = s(5.0, temp = 412).logLine()
        assertEquals("HEALTH min=5 heapMb=20 nativeMb=30 pssMb=100 threads=40 fds=120 batt=80% chg=0 temp=41.2", line)
    }

    // ------------------------------------------------------------ 退出原因 / 崩溃

    @Test fun `exit reasons are labelled and classified`() {
        assertEquals("系统内存不足被回收", ExitReasons.label(ApplicationExitInfo.REASON_LOW_MEMORY))
        assertTrue(ExitReasons.abnormal(ApplicationExitInfo.REASON_LOW_MEMORY))
        assertTrue(ExitReasons.abnormal(ApplicationExitInfo.REASON_SIGNALED))
        assertTrue(ExitReasons.abnormal(ApplicationExitInfo.REASON_CRASH_NATIVE))
        assertFalse(ExitReasons.abnormal(ApplicationExitInfo.REASON_USER_REQUESTED))
        assertFalse(ExitReasons.abnormal(ApplicationExitInfo.REASON_PACKAGE_UPDATED))
        assertEquals("原因未知", ExitReasons.label(999))
        val r = ExitRecord(100, ApplicationExitInfo.REASON_SIGNALED, 125, 90_000, 150_000, "kill | by\nvendor")
        assertNotNull(ExitReasons.advice(r))
        assertTrue(r.wasForeground)
        assertEquals(r.copy(description = "kill   by vendor"), ExitRecord.decode(r.encode()))
        assertNull(ExitRecord.decode("x|y"))
    }

    @Test fun `only new exit records are taken and merge keeps newest`() {
        val a = ExitRecord(100, 3, 100, 0, 0, "")
        val b = ExitRecord(200, 2, 400, 0, 0, "")
        val c = ExitRecord(300, 4, 100, 0, 0, "")
        assertEquals(listOf(c, b), ExitHistoryLogic.newSince(listOf(a, b, c), 100))
        val merged = ExitHistoryLogic.merge(listOf(b, a), listOf(c, b), keep = 2)
        assertEquals(listOf(c, b), merged)
    }

    @Test fun `crash summary has type chain and app frames without full dump`() {
        val e = try {
            try { error("inner boom") } catch (x: IllegalStateException) { throw RuntimeException("outer", x) }
        } catch (t: RuntimeException) { t }
        val sum = CrashRecorder.summarize("main", e)
        assertTrue(sum, sum.startsWith("thread=main java.lang.RuntimeException: outer <- java.lang.IllegalStateException: inner boom"))
        assertTrue(sum, "\n  at com.pddhelper.autoswipe.monitor.LongRunTest" in sum)
        assertTrue(sum.lines().size <= 13)
        val long = CrashRecorder.summarize("t", IllegalArgumentException("x".repeat(500)))
        assertTrue(long.lines().first().length < 200)
    }

    // ------------------------------------------------------------ 本机自检

    @Test fun `self test passes on the real builtin rules`() {
        val results = SelfTest.runAll(EngineTestKit.builtinSources())
        val failed = results.filter { !it.ok }
        assertTrue("自检失败：$failed", failed.isEmpty())
        assertEquals(10, results.size)
    }

    @Test fun `self test reports a failure instead of throwing`() {
        val results = SelfTest.runAll(emptyMap())
        val rules = results.first()
        assertFalse(rules.ok)
        assertTrue(rules.detail, "没有读到内置规则文件" in rules.detail)
        assertTrue("其他项不受影响", results.drop(1).all { it.ok })
    }
}
