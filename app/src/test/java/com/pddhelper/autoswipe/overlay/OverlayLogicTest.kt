package com.pddhelper.autoswipe.overlay

import com.pddhelper.autoswipe.data.OverlaySide
import com.pddhelper.autoswipe.engine.gesture.GestureGenerator
import com.pddhelper.autoswipe.engine.gesture.GestureParams
import com.pddhelper.autoswipe.engine.gesture.Handedness
import com.pddhelper.autoswipe.engine.gesture.PixelRect
import com.pddhelper.autoswipe.engine.gesture.ScreenArea
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.FaultReason
import com.pddhelper.autoswipe.state.RunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayLogicTest {
    @Test fun `five running states map to five distinct colors`() {
        val colors = listOf(
            RunState.Running, RunState.AutoPaused(AutoPauseReason.LEFT_APP), RunState.ManualPaused,
            RunState.Resting, RunState.Error(FaultReason.ACCESSIBILITY_DISCONNECTED),
        ).map { OverlayColors.forState(it) }
        assertEquals(5, colors.toSet().size)
        assertEquals(OverlayColors.GREEN, colors[0])
        assertEquals(OverlayColors.YELLOW, colors[1])
        assertEquals(OverlayColors.GREY, colors[2])
        assertEquals(OverlayColors.BLUE, colors[3])
        assertEquals(OverlayColors.RED, colors[4])
        // 所有自动暂停原因、所有异常原因颜色一致
        AutoPauseReason.entries.forEach { assertEquals(OverlayColors.YELLOW, OverlayColors.forState(RunState.AutoPaused(it))) }
        FaultReason.entries.forEach { assertEquals(OverlayColors.RED, OverlayColors.forState(RunState.Error(it))) }
        assertFalse(OverlayColors.forState(RunState.Idle) in colors)
    }

    @Test fun `snap picks nearest edge and keeps vertical position`() {
        val p1 = OverlayGeometry.snap(left = 100f, top = 500f, size = 100f, screenW = 1080f, screenH = 2400f)
        assertEquals(OverlaySide.LEFT, p1.side)
        val p2 = OverlayGeometry.snap(left = 700f, top = 500f, size = 100f, screenW = 1080f, screenH = 2400f)
        assertEquals(OverlaySide.RIGHT, p2.side)
        assertEquals(p1.yFraction, p2.yFraction, 1e-6f)
        // 位置记忆 round trip：存下 (边, 比例) 后还原的 top 与原来一致
        assertEquals(500f, OverlayGeometry.topOf(p2.yFraction, 100f, 2400f), 0.5f)
        assertEquals(0f, OverlayGeometry.leftOf(OverlaySide.LEFT, 100f, 1080f), 0f)
        assertEquals(980f, OverlayGeometry.leftOf(OverlaySide.RIGHT, 100f, 1080f), 0f)
    }

    @Test fun `drag outside screen is clamped`() {
        val p = OverlayGeometry.snap(left = -50f, top = -300f, size = 100f, screenW = 1080f, screenH = 2400f)
        assertEquals(0f, p.yFraction, 0f)
        val q = OverlayGeometry.snap(left = 2000f, top = 9000f, size = 100f, screenW = 1080f, screenH = 2400f)
        assertEquals(1f, q.yFraction, 0f)
        assertEquals(0f, OverlayGeometry.topOf(-3f, 100f, 2400f), 0f)
    }

    @Test fun `zones update and clear, with padding`() {
        OverlayZones.update(PixelRect(10f, 20f, 30f, 40f))
        val z = OverlayZones.zones().single()
        assertEquals(10f - OverlayZones.PADDING_PX, z.left, 0f)
        OverlayZones.update(null)
        assertTrue(OverlayZones.zones().isEmpty())
    }

    /** 验收 5.3：悬浮球停在任意位置时，100 次生成的滑动路径都不经过它。 */
    @Test fun `100 swipes never cross the ball wherever it is`() {
        val area = ScreenArea(0f, 0f, 1080f, 2400f)
        val ball = 144f
        val positions = buildList {
            // 边缘上的各个高度（吸附后的真实位置）
            for (side in listOf(0f, 1080f - ball)) for (i in 0..10) add(side to (i / 10f) * (2400f - ball))
            // 以及屏幕任意位置（拖动过程中）
            val rnd = java.util.Random(7)
            repeat(30) { add(rnd.nextFloat() * (1080f - ball) to rnd.nextFloat() * (2400f - ball)) }
        }
        for ((idx, pos) in positions.withIndex()) {
            val rect = PixelRect(pos.first, pos.second, pos.first + ball, pos.second + ball).inflate(OverlayZones.PADDING_PX)
            for (hand in Handedness.entries) {
                val gen = GestureGenerator(RandomSource.withSeed(idx * 10L + hand.ordinal))
                repeat(100) {
                    val plan = gen.generate(GestureParams(handedness = hand), area, listOf(rect)) ?: return@repeat // 避不开则返回 null（调用方暂停），不算穿过
                    val pts = plan.allPoints
                    assertTrue("球在 $pos 时路径穿过", pts.zipWithNext().none { (a, b) -> rect.intersectsSegment(a, b) })
                }
            }
        }
    }

    /** 球在屏幕边缘（默认吸附位置）时基本不影响生成：几乎总能成功。 */
    @Test fun `ball at edge rarely blocks generation`() {
        val area = ScreenArea(0f, 0f, 1080f, 2400f)
        val rect = PixelRect(936f, 700f, 1080f, 844f).inflate(OverlayZones.PADDING_PX)
        val gen = GestureGenerator(RandomSource.withSeed(3))
        val ok = (1..200).count { gen.generate(GestureParams(), area, listOf(rect)) != null }
        assertEquals(200, ok)
    }
}
