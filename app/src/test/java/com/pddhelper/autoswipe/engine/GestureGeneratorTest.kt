package com.pddhelper.autoswipe.engine

import com.pddhelper.autoswipe.engine.gesture.DoubleRange
import com.pddhelper.autoswipe.engine.gesture.GestureGenerator
import com.pddhelper.autoswipe.engine.gesture.GestureParams
import com.pddhelper.autoswipe.engine.gesture.GestureParamsValidator
import com.pddhelper.autoswipe.engine.gesture.Handedness
import com.pddhelper.autoswipe.engine.gesture.PixelRect
import com.pddhelper.autoswipe.engine.gesture.Pt
import com.pddhelper.autoswipe.engine.gesture.ScatterStats
import com.pddhelper.autoswipe.engine.gesture.ScreenArea
import com.pddhelper.autoswipe.engine.random.RandomSource
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureGeneratorTest {
    private val eps = 0.01 // 百分比容差（float 误差）

    private val areas = listOf(
        "竖屏全屏" to ScreenArea(0f, 0f, 1080f, 2200f),
        "竖屏扣除状态栏/导航栏" to ScreenArea(0f, 110f, 1080f, 2150f),
        "分屏下半部（left/top 非 0）" to ScreenArea(0f, 1200f, 1080f, 1100f),
        "横屏" to ScreenArea(90f, 0f, 2100f, 1080f),
    )

    private fun checkInRanges(p: GestureParams, area: ScreenArea, n: Int, seed: Long) {
        val gen = GestureGenerator(RandomSource.withSeed(seed))
        val safe = area.safeRect(p.edgeMargin)
        val left = p.handedness == Handedness.LEFT
        val xr = if (left) DoubleRange(100 - p.startX.max, 100 - p.startX.min) else p.startX
        val off = if (left) DoubleRange(-p.lateralOffset.max, -p.lateralOffset.min) else p.lateralOffset
        repeat(n) {
            val plan = gen.generate(p, area)!!
            fun xPct(x: Float) = (x - area.left) / area.width * 100.0
            fun yPct(y: Float) = (y - area.top) / area.height * 100.0
            val sx = xPct(plan.start.x); val sy = yPct(plan.start.y)
            val ex = xPct(plan.end.x); val ey = yPct(plan.end.y)
            assertTrue("startX $sx", sx in xr.min - eps..xr.max + eps)
            assertTrue("startY $sy", sy in p.startY.min - eps..p.startY.max + eps)
            assertTrue("endY $ey", ey in p.endY.min - eps..p.endY.max + eps)
            assertTrue("offset ${ex - sx}", (ex - sx) in off.min - eps..off.max + eps)
            assertTrue("distance ${sy - ey}", sy - ey >= p.minDistance - eps)
            assertTrue("duration ${plan.totalDurationMs}", plan.totalDurationMs in (p.durationMs.min - 1).toInt()..(p.durationMs.max + 1).toInt())
            plan.allPoints.forEach { pt ->
                assertTrue("点越出安全区 $pt", pt.x in safe.left..safe.right && pt.y in safe.top..safe.bottom)
                assertTrue(pt.x in area.left..area.right && pt.y in area.top..area.bottom)
            }
            assertTrue(plan.start.y > plan.end.y) // 上滑
        }
    }

    @Test
    fun `10000 次手势参数全部落在设定范围和安全区内（四种区域）`() {
        areas.forEachIndexed { i, (_, a) -> checkInRanges(GestureParams(), a, 10_000 / areas.size + 1, 10L + i) }
    }

    @Test
    fun `左手同样 10000 次全部合规`() {
        checkInRanges(GestureParams(handedness = Handedness.LEFT), areas[0].second, 10_000, 20)
    }

    @Test
    fun `极端但合法的参数也合规`() {
        val p = GestureParams(
            startX = DoubleRange(5.0, 95.0), startXCenter = 50.0,
            startY = DoubleRange(80.0, 95.0), endY = DoubleRange(5.0, 20.0), minDistance = 60.0,
            lateralOffset = DoubleRange(-40.0, 40.0), curvature = DoubleRange(0.0, 30.0),
            durationMs = DoubleRange(50.0, 3000.0),
        )
        assertTrue(GestureParamsValidator.validate(p).isEmpty())
        checkInRanges(p, areas[0].second, 5000, 30)
    }

    @Test
    fun `方向与左右手一致：右手向右凸、左手向左凸`() {
        val area = areas[0].second
        for ((hand, sign) in listOf(Handedness.RIGHT to 1, Handedness.LEFT to -1)) {
            val gen = GestureGenerator(RandomSource.withSeed(40))
            val p = GestureParams(handedness = hand, curvature = DoubleRange(2.0, 8.0))
            var mean = 0.0
            repeat(1000) {
                val plan = gen.generate(p, area)!!
                val bulge = plan.control.x - (plan.start.x + plan.end.x) / 2
                assertTrue("弯曲方向 $hand $bulge", bulge * sign >= -0.5f)
                mean += plan.end.x - plan.start.x
            }
            // 横向偏移：右手整体偏右（默认 -6~+10，均值 +2%），左手偏左
            assertTrue("$hand 偏移均值 ${mean / 1000}", (mean / 1000) * sign > 0)
        }
    }

    @Test
    fun `分段 3 到 5 段、首尾衔接、起步慢且抬手带速度`() {
        val gen = GestureGenerator(RandomSource.withSeed(50))
        val area = areas[0].second
        val counts = mutableSetOf<Int>()
        repeat(500) {
            val plan = gen.generate(GestureParams(), area)!!
            counts += plan.segments.size
            assertTrue(plan.segments.size in 3..5)
            assertEquals(plan.totalDurationMs, plan.segments.sumOf { it.durationMs })
            plan.segments.zipWithNext().forEach { (a, b) -> assertEquals(a.points.last(), b.points.first()) }
            assertEquals(plan.start, plan.segments.first().points.first())
            assertEquals(plan.end, plan.segments.last().points.last())
            fun len(pts: List<Pt>) = pts.zipWithNext().sumOf { (a, b) -> hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()) }
            val speeds = plan.segments.map { len(it.points) / it.durationMs }
            val avg = len(plan.allPoints) / plan.totalDurationMs
            assertTrue("首段应慢于最快段 $speeds", speeds.first() < speeds.max())
            // 抬手速度不能低于平均速度，否则系统测得的甩动速度≈0，视频页不翻页、滑一半弹回
            assertTrue("末段速度应不低于平均速度 $speeds avg=$avg", speeds.last() >= avg * 0.95)
        }
        assertEquals(setOf(3, 4, 5), counts)
    }

    @Test
    fun `速度曲线末端不为零且路径进度单调到1`() {
        assertEquals(0.0, GestureGenerator.ease(0.0), 1e-12)
        assertEquals(1.0, GestureGenerator.ease(1.0), 1e-12)
        var prev = 0.0
        for (i in 1..100) { val v = GestureGenerator.ease(i / 100.0); assertTrue(v > prev); prev = v }
        // 末端瞬时速度 = (F(1)-F(1-ε))/ε ≈ 1/(1-a/2) > 1（平均速度为 1）
        val eps = 1e-4
        val endSpeed = (GestureGenerator.ease(1.0) - GestureGenerator.ease(1.0 - eps)) / eps
        assertTrue("末端速度应明显大于平均: $endSpeed", endSpeed > 1.2)
        // 起步更慢
        assertTrue(GestureGenerator.ease(0.1) < 0.1)
    }

    @Test
    fun `时长与距离略相关但不严格线性`() {
        val gen = GestureGenerator(RandomSource.withSeed(60))
        val area = areas[0].second
        val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
        repeat(3000) {
            val p = gen.generate(GestureParams(), area)!!
            xs += hypot((p.end.x - p.start.x).toDouble(), (p.end.y - p.start.y).toDouble()); ys += p.totalDurationMs.toDouble()
        }
        val mx = xs.average(); val my = ys.average()
        val cov = xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) }
        val corr = cov / Math.sqrt(xs.sumOf { (it - mx) * (it - mx) } * ys.sumOf { (it - my) * (it - my) })
        assertTrue("相关系数 $corr", corr in 0.0..0.5)
    }

    @Test
    fun `禁区：路径不经过悬浮窗区域，被围死时返回 null`() {
        val area = areas[0].second
        val gen = GestureGenerator(RandomSource.withSeed(70))
        val zone = PixelRect(620f, 700f, 1040f, 1300f) // 右侧中部，默认路径会经过
        var hitsWithoutZone = 0
        repeat(300) {
            val plain = gen.generate(GestureParams(), area)!!
            if (plain.allPoints.zipWithNext().any { (a, b) -> zone.intersectsSegment(a, b) }) hitsWithoutZone++
            val plan = gen.generate(GestureParams(), area, listOf(zone))!!
            assertTrue(plan.allPoints.zipWithNext().none { (a, b) -> zone.intersectsSegment(a, b) })
        }
        assertTrue("测试用禁区应能挡到路径", hitsWithoutZone > 0)
        assertNull(gen.generate(GestureParams(), area, listOf(PixelRect(0f, 0f, 1080f, 2200f))))
    }

    @Test
    fun `散点集中在中下部、呈团状而非网格（50 次）`() {
        val area = areas[0].second
        val gen = GestureGenerator(RandomSource.withSeed(80))
        val starts = List(50) { gen.generate(GestureParams(), area)!!.start }
        val s = ScatterStats.summarize(starts, area)!!
        assertTrue("meanY ${s.meanYPct}", s.meanYPct in 65.0..80.0)
        assertTrue("meanX ${s.meanXPct}", s.meanXPct in 45.0..60.0)
        assertTrue("sdX ${s.sdXPct}", s.sdXPct > 2.0)
        assertTrue("不同位置 ${s.distinctCells}", s.distinctCells >= 25) // 网格/重复会很少
    }

    @Test
    fun `坐标换算：区域偏移与缩放正确（分屏）`() {
        val a = ScreenArea(100f, 1200f, 1000f, 1000f)
        assertEquals(100f, a.x(0.0), 1e-3f); assertEquals(1100f, a.x(100.0), 1e-3f)
        assertEquals(1200f, a.y(0.0), 1e-3f); assertEquals(1700f, a.y(50.0), 1e-3f)
        assertTrue(ScreenArea(0f, 0f, 2000f, 1000f).isLandscape)
        assertTrue(!areas[0].second.isLandscape)
    }

    // —— 参数校验 ——

    @Test
    fun `默认参数合法`() {
        assertTrue(GestureParamsValidator.validate(GestureParams()).isEmpty())
    }

    @Test
    fun `非法参数被拒绝并指明字段`() {
        fun fields(p: GestureParams) = GestureParamsValidator.validate(p).map { it.field }
        assertTrue("startX" in fields(GestureParams(startX = DoubleRange(60.0, 40.0))))
        assertTrue("durationMs" in fields(GestureParams(durationMs = DoubleRange(600.0, 200.0))))
        assertTrue("durationMs" in fields(GestureParams(durationMs = DoubleRange(10.0, 200.0))))
        assertTrue("startX" in fields(GestureParams(startX = DoubleRange(0.0, 50.0)))) // 进入边缘留白
        assertTrue("endY" in fields(GestureParams(endY = DoubleRange(1.0, 30.0))))
        assertTrue("curvature" in fields(GestureParams(curvature = DoubleRange(-1.0, 5.0))))
        assertTrue("startXCenter" in fields(GestureParams(startXCenter = 90.0)))
        assertTrue("minDistance" in fields(GestureParams(minDistance = 0.0)))
    }

    @Test
    fun `滑动距离过短的组合被拒绝`() {
        val p = GestureParams(startY = DoubleRange(50.0, 55.0), endY = DoubleRange(40.0, 45.0), minDistance = 35.0)
        assertTrue(GestureParamsValidator.validate(p).any { it.field == "minDistance" })
        // 起点在终点上方（下滑）也拒绝
        val q = GestureParams(startY = DoubleRange(20.0, 30.0), endY = DoubleRange(60.0, 80.0), minDistance = 5.0)
        assertTrue(GestureParamsValidator.validate(q).isNotEmpty())
    }

    @Test
    fun `generate 对未通过校验的参数直接拒绝`() {
        val bad = GestureParams(startX = DoubleRange(60.0, 40.0))
        val r = runCatching { GestureGenerator(RandomSource.withSeed(1)).generate(bad, areas[0].second) }
        assertTrue(r.isFailure)
    }
}
