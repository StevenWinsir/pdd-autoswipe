package com.pddhelper.autoswipe.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 截图频率控制与视觉统计（第 12 轮任务 1、验收"单轮 OCR 耗时、内存峰值有记录"）。 */
class VisionThrottleTest {
    @Test fun `minimum interval between screenshots`() {
        val t = VisionThrottle(minIntervalMs = 1_000)
        assertEquals(0, t.waitMs(10_000))
        t.onShot(10_000, ok = true)
        assertEquals(1_000, t.waitMs(10_000))
        assertEquals(400, t.waitMs(10_600))
        assertEquals(0, t.waitMs(11_000))
    }

    @Test fun `repeated failures cool down, success resets`() {
        val t = VisionThrottle(minIntervalMs = 100, failLimit = 3, cooldownMs = 60_000)
        t.onShot(0, ok = false)
        t.onShot(200, ok = false)
        t.onShot(400, ok = true) // 成功清零
        t.onShot(600, ok = false)
        t.onShot(800, ok = false)
        assertEquals(0, t.waitMs(1_000))
        t.onShot(1_000, ok = false) // 连续第 3 次失败 → 冷却
        assertEquals(-1, t.waitMs(30_000))
        assertEquals(0, t.waitMs(61_000))
    }

    @Test fun `stats summarize timings and memory without any text`() {
        val s = VisionStats()
        assertNull("没用到视觉时不写日志", s.summary())
        s.shot(ok = true, ms = 80)
        s.shot(ok = true, ms = 120)
        s.shot(ok = false, ms = 0)
        s.ocr(ms = 300, heapKb = 50 * 1024)
        s.ocr(ms = 500, heapKb = 70 * 1024)
        s.heap(60 * 1024)
        s.template(hit = true)
        s.template(hit = false)
        val line = s.summary()!!
        assertEquals(
            "VISION shots=2 fails=1 shotAvgMs=100 ocr=2 ocrAvgMs=400 ocrMaxMs=500 template=1/2 heapPeakMb=70",
            line,
        )
    }

    @Test fun `frame runs OCR lazily and only once`() {
        var runs = 0
        val f = VisionFrame(1080, 2400) { runs++; OcrResult(listOf(OcrLine("a", 0, 0, 1, 1))) }
        assertTrue(!f.ocrLoaded)
        assertEquals(0, runs)
        f.ocr(); f.ocr()
        assertEquals(1, runs)
        assertTrue(f.ocrLoaded)
        val none = VisionFrame(1, 1) { null }
        assertNull(none.ocr())
        assertTrue("失败也只试一次", none.ocrLoaded)
    }
}
