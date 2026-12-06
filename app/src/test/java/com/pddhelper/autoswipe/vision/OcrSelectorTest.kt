package com.pddhelper.autoswipe.vision

import com.pddhelper.autoswipe.automation.popup.Bounds
import com.pddhelper.autoswipe.rules.PctRect
import com.pddhelper.autoswipe.rules.Selector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `ocr:` 选择器在 OCR 结果上的求值（第 12 轮任务 2）。 */
class OcrSelectorTest {
    private val w = 1080
    private val h = 2400

    private fun line(text: String, l: Int, t: Int, r: Int, b: Int, vararg els: OcrLine) = OcrLine(text, l, t, r, b, els.toList())

    private val page = listOf(
        line("看视频领金币 去领取", 60, 900, 1020, 960),
        line("每日签到", 60, 400, 400, 460),
        line("领取", 800, 1500, 960, 1560),
        line("跳过 关闭", 700, 100, 1020, 160, OcrLine("跳过", 700, 100, 820, 160), OcrLine("关闭", 900, 100, 1020, 160)),
        line("15 秒后可领取奖励", 100, 2000, 700, 2060),
    )

    private fun hits(s: Selector) = OcrSelector.resolve(s, page, w, h)
    private fun ocr(text: String) = Selector(preset = Selector.PRESET_OCR_PREFIX + text)

    @Test fun `ocr shorthand means contains, in reading order`() {
        val r = hits(ocr("领取"))
        assertEquals(listOf("看视频领金币 去领取", "领取", "15 秒后可领取奖励"), r.map { it.line.text })
        assertEquals(listOf("领取", "领取", "领取"), r.map { it.matched })
    }

    @Test fun `contains narrows the tap box to the matched characters`() {
        // "看视频领金币去领取"：9 个汉字等宽，"领取"是第 8～9 个 → 框在行的最右侧 2/9
        val box = hits(ocr("领取")).first().box
        assertEquals(Bounds(60 + 960 * 7 / 9, 900, 1020, 960), box)
        assertTrue("点击中心在“去领取”上，不在说明文字上", box.centerX > 800)
    }

    @Test fun `exact text matches a whole line or a single word block`() {
        assertEquals(listOf("领取"), hits(Selector(preset = "ocr", text = "领取")).map { it.line.text })
        val close = hits(Selector(preset = "ocr", text = "关闭")).single()
        assertEquals(Bounds(900, 100, 1020, 160), close.box)
        assertEquals("关闭", close.matched)
        assertEquals(Bounds(700, 100, 820, 160), hits(Selector(preset = "ocr", textAny = listOf("暂不", "跳过"))).single().box)
        assertTrue(hits(Selector(preset = "ocr", text = "领")).isEmpty())
    }

    @Test fun `whitespace inserted by OCR is ignored`() {
        assertEquals("每日签到", hits(ocr("日 签")).single().line.text)
        assertEquals(1, hits(Selector(preset = "ocr", text = "每 日 签 到")).size)
    }

    @Test fun `textRegex is the OCR version of the node field`() {
        val r = hits(Selector(preset = "ocr", textRegex = Regex("(\\d+)\\s*秒后")))
        assertEquals("15 秒后可领取奖励", r.single().line.text)
        assertEquals("15秒后", r.single().matched)
        assertTrue("框收窄到匹配部分", r.single().box.right < 700)
        // 原文不中、去空白后中
        assertEquals(1, hits(Selector(preset = "ocr", textRegex = Regex("^跳过关闭$"))).size)
        // 整行匹配 → 整行的框
        assertEquals(Bounds(60, 400, 400, 460), hits(Selector(preset = "ocr", textRegex = Regex("^每日签到$"))).single().box)
    }

    @Test fun `contains and regex can be combined`() {
        val r = hits(Selector(preset = "ocr:领取", textRegex = Regex("奖励$")))
        assertEquals("15 秒后可领取奖励", r.single().line.text)
    }

    @Test fun `region and index work on OCR hits`() {
        val bottomRight = Selector(preset = "ocr:领取", region = PctRect(50.0, 50.0, 100.0, 100.0))
        assertEquals(listOf("领取"), hits(bottomRight).map { it.line.text })
        assertEquals("15 秒后可领取奖励", hits(ocr("领取").copy(index = -1)).single().line.text)
        assertTrue(hits(ocr("领取").copy(index = 5)).isEmpty())
        assertTrue("屏幕尺寸未知时 region 不命中", OcrSelector.resolve(bottomRight, page, 0, 0).isEmpty())
    }

    @Test fun `word blocks are used to narrow when they spell the line`() {
        val l = line("立即领取 100金币", 100, 0, 700, 60, OcrLine("立即领取", 100, 0, 380, 60), OcrLine("100金币", 420, 0, 700, 60))
        val hit = OcrSelector.resolve(ocr("金币"), listOf(l), w, h).single()
        assertTrue("在第二个词块内：${hit.box}", hit.box.left >= 420 && hit.box.right <= 700)
        val both = OcrSelector.resolve(ocr("领取100"), listOf(l), w, h).single()
        assertTrue("跨两个词块：${both.box}", both.box.left < 380 && both.box.right > 420)
    }

    @Test fun `helpers`() {
        assertTrue(OcrSelector.isOcr(Selector(preset = "ocr")))
        assertTrue(OcrSelector.isOcr(ocr("x")))
        assertFalse(OcrSelector.isOcr(Selector(preset = "closeIcon")))
        assertEquals("领取", OcrSelector.shorthand(ocr("领取")))
        assertNull(OcrSelector.shorthand(Selector(preset = "ocr", text = "a")))
        assertTrue(OcrSelector.textOnly(Selector(textContains = "领取", region = PctRect(0.0, 0.0, 50.0, 50.0), index = 1)))
        assertFalse(OcrSelector.textOnly(Selector(textContains = "领取", clickable = true)))
        assertFalse(OcrSelector.textOnly(Selector(id = "*:id/x")))
    }
}
