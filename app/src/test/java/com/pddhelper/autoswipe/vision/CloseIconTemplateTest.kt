package com.pddhelper.autoswipe.vision

import com.pddhelper.autoswipe.automation.popup.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "×"截图模板比对（第 12 轮任务 3）：合成截图（宽 360 的缩小灰度图，屏宽 1080）上验证命中位置与各种拒绝条件。
 * 屏幕坐标 = 图像坐标 × 3。
 */
class CloseIconTemplateTest {
    private val sw = 1080
    private val sh = 2400

    /** 遮罩（暗）上的一张白卡片：屏幕 [90, 600, 990, 1800]，图像 [30, 200, 330, 600]。 */
    private fun popup(): Canvas = Canvas(bg = 50).apply { rect(30, 200, 330, 600, 245) }
    private val card = Bounds(90, 600, 990, 1800)

    private fun find(c: Canvas, card: Bounds? = this.card) = CloseIconTemplate.find(c.image(), CloseIconTemplate.regions(card, sw, sh), sw)

    private fun assertNear(hit: CloseIconTemplate.Hit?, x: Double, y: Double, tol: Double = 15.0) {
        assertNotNull("应找到“×”", hit)
        hit!!
        assertTrue("x=${hit.x} 应接近 $x", kotlin.math.abs(hit.x - x) <= tol)
        assertTrue("y=${hit.y} 应接近 $y", kotlin.math.abs(hit.y - y) <= tol)
        assertTrue("分数 ${hit.score}", hit.score >= CloseIconTemplate.MIN_SCORE)
        assertTrue("框包含中心", hit.box.contains(hit.x, hit.y))
    }

    @Test fun `dark cross in the card's top-right corner is found`() {
        val c = popup().apply { cross(310.0, 220.0, 12.0, 1.6, 90) }
        assertNear(find(c), 930.0, 660.0)
    }

    @Test fun `low-contrast light grey cross on a white card is found`() {
        val c = popup().apply { cross(312.0, 218.0, 10.0, 1.4, 195) }
        assertNear(find(c), 936.0, 654.0)
    }

    @Test fun `thick light cross on the dim mask just outside the corner is found`() {
        val c = popup().apply { cross(345.0, 185.0, 14.0, 2.6, 230) }
        assertNear(find(c), 1035.0, 555.0)
    }

    @Test fun `circled cross below the card is found`() {
        val c = popup().apply {
            ring(180.0, 640.0, 15.0, 2.0, 235)
            cross(180.0, 640.0, 12.0, 2.0, 235)
        }
        assertNear(find(c), 540.0, 1920.0)
    }

    @Test fun `no popup - only the screen's top-right corner is searched`() {
        val c = Canvas(bg = 20).apply { cross(330.0, 40.0, 13.0, 2.0, 220) }
        assertNear(find(c, card = null), 990.0, 120.0)
        // 同样的“×”在屏幕左上角：不在候选区域，不找
        val left = Canvas(bg = 20).apply { cross(30.0, 40.0, 13.0, 2.0, 220) }
        assertNull(find(left, card = null))
    }

    @Test fun `an empty card has nothing to click`() {
        assertNull(find(popup()))
    }

    @Test fun `a row of cross-like characters is not a close icon`() {
        // 卡片右上角是一行字（形似“文”“义”），每个字都含交叉笔画：两侧不安静，不算
        val c = popup().apply { fakeText(250, 205, 6, 12, 40) }
        assertNull(find(c))
    }

    @Test fun `a single slash is not a close icon`() {
        val c = popup().apply { line(304.0, 214.0, 316.0, 226.0, 2.0, 80) }
        assertNull(find(c))
    }

    @Test fun `a plus sign is not a close icon`() {
        val c = popup().apply {
            line(304.0, 220.0, 316.0, 220.0, 2.0, 80)
            line(310.0, 214.0, 310.0, 226.0, 2.0, 80)
        }
        assertNull(find(c))
    }

    @Test fun `the card corner region wins over the region below`() {
        val c = popup().apply {
            cross(310.0, 220.0, 12.0, 1.8, 90)
            cross(180.0, 640.0, 12.0, 2.0, 235)
        }
        val hit = find(c)!!
        assertEquals(0, hit.region)
        assertNear(hit, 930.0, 660.0)
    }

    @Test fun `regions follow the node heuristic positions`() {
        val r = CloseIconTemplate.regions(card, sw, sh)
        assertEquals(2, r.size)
        assertTrue("右上角区域含卡片右上角", r[0].contains(985.0, 605.0))
        assertTrue("下方区域在卡片正下方", r[1].contains(540.0, 1850.0) && !r[1].contains(540.0, 1700.0))
        assertEquals(listOf(Bounds(756, 0, 1080, 720)), CloseIconTemplate.regions(null, sw, sh))
        assertTrue(CloseIconTemplate.regions(card, 0, 0).isEmpty())
    }

    @Test fun `matching stays fast enough for a phone`() {
        val c = popup().apply { cross(310.0, 220.0, 12.0, 1.6, 90); fakeText(60, 260, 20, 12, 40) }
        val t0 = System.nanoTime()
        repeat(5) { find(c) }
        val ms = (System.nanoTime() - t0) / 5_000_000
        assertTrue("单次比对 ${ms}ms（JVM），应远小于一轮 tick", ms < 400)
    }
}
