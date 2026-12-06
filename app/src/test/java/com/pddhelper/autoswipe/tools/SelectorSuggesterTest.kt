package com.pddhelper.autoswipe.tools

import com.pddhelper.autoswipe.automation.FakeApp.Companion.page
import com.pddhelper.autoswipe.automation.FakeApp.Companion.row
import com.pddhelper.autoswipe.automation.FakeApp.Companion.text
import com.pddhelper.autoswipe.automation.UiKit
import com.pddhelper.autoswipe.automation.UiKit.box
import com.pddhelper.autoswipe.automation.UiKit.node
import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.rules.Selector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 节点检查器的选择器推荐（第 10 轮验收："生成的选择器粘进规则后能命中同一控件"）。
 * 在全部夹具（抖音极速版、快手极速版、拼多多、任意视频、5 种弹窗 = 多个不同 App 的页面）上，
 * 对**每一个**可点击控件生成选择器 → 写成 JSON → 粘进规则用真正的解析器读回 → 在同一页面上求值，必须点到同一个控件。
 */
class SelectorSuggesterTest {
    private val limits = CaptureLimits.DEFAULT

    @Test
    fun `every clickable control in every fixture gets a selector that hits the same control after pasting into a rule`() {
        var controls = 0
        var stable = 0
        val apps = mutableSetOf<String>()
        for ((dir, file, snap) in ToolTestKit.allFixtures()) {
            val model = InspectorModel(snap, limits)
            for (e in model.clickable) {
                val sugs = model.suggestions(e)
                assertTrue("$dir/$file ${e.node.path}：至少有一个候选", sugs.isNotEmpty())
                for (s in sugs) {
                    val pasted = ToolTestKit.parseTapSelector(s.json, snap.foregroundPackage ?: "com.example.app")
                    val index = snap.index(limits)
                    assertTrue(
                        "$dir/$file ${e.node.path}：${s.kind} ${s.json} 粘进规则后没有点到同一个控件",
                        SelectorSuggester.verify(pasted, snap, limits, index, index.clickTarget(e) ?: e),
                    )
                }
                controls++
                if (sugs.first().kind.stable) stable++
                snap.foregroundPackage?.let { apps += it }
            }
        }
        assertTrue("覆盖至少 3 个不同 App：$apps", apps.size >= 3)
        assertTrue("至少检查 20 个控件（实际 $controls）", controls >= 20)
        assertTrue("大部分控件有稳定的选择器（$stable/$controls）", stable * 10 >= controls * 7)
    }

    @Test
    fun `id comes first and is written as a suffix match`() {
        val snap = UiKit.snap(page(node("android.widget.ImageView", id = "com.example.video.lite:id/close_btn", b = box(960, 60, 1050, 150), clickable = true)))
        val e = InspectorModel(snap).clickable.single()
        val best = SelectorSuggester.suggest(snap, e).first()
        assertEquals(SelectorSuggester.Kind.ID, best.kind)
        assertEquals("""{"id":"*:id/close_btn"}""", best.json)
    }

    @Test
    fun `a button whose text repeats on the page is located through the unique label in its row`() {
        val snap = UiKit.snap(page(row(820, "看广告赚金币", "去完成"), row(960, "签到领好礼", "去完成"), row(1100, "邀请好友", "去完成")))
        val model = InspectorModel(snap)
        val second = model.clickable.filter { it.node.text == "去完成" }[1]
        val best = SelectorSuggester.suggest(snap, second).first()
        assertEquals(SelectorSuggester.Kind.NEAREST, best.kind)
        assertEquals("""{"text":"去完成","nearest":{"text":"签到领好礼"}}""", best.json)
    }

    @Test
    fun `text with numbers becomes a regex so the coin amount may change`() {
        assertEquals("^看广告赚\\d+金币$", SelectorSuggester.digitsPattern("看广告赚300金币"))
        assertEquals("^\\(\\d+\\)$", SelectorSuggester.digitsPattern("(12)"))
        val snap = UiKit.snap(page(text("领取300金币", box(300, 1000, 780, 1100), clickable = true)))
        val best = SelectorSuggester.suggest(snap, InspectorModel(snap).clickable.single()).first()
        assertEquals("""{"textRegex":"^领取\\d+金币$"}""", best.json)
        val pasted = ToolTestKit.parseTapSelector(best.json)
        assertTrue(pasted.textRegex!!.containsMatchIn("领取500金币"))
    }

    @Test
    fun `a wrapper button without text is described by the text inside it`() {
        val snap = UiKit.snap(page(node("android.widget.FrameLayout", b = box(100, 500, 980, 640), clickable = true, kids = arrayOf(
            node("android.widget.TextView", text = "开心收下", b = box(400, 530, 680, 610)),
        ))))
        val e = InspectorModel(snap).clickable.single()
        val best = SelectorSuggester.suggest(snap, e).first()
        assertEquals("""{"text":"开心收下"}""", best.json)
    }

    @Test
    fun `identical anonymous icons fall back to index, and point is always last`() {
        val icon = { x: Int -> node("android.widget.ImageView", b = box(x, 2200, x + 100, 2300), clickable = true) }
        val snap = UiKit.snap(page(icon(100), icon(400), icon(700)))
        val e = InspectorModel(snap).clickable[1]
        val sugs = SelectorSuggester.suggest(snap, e)
        assertEquals(SelectorSuggester.Kind.INDEX, sugs.first().kind)
        assertEquals(SelectorSuggester.Kind.POINT, sugs.last().kind)
        assertEquals("""{"point":[41.7,93.8]}""", sugs.last().json)
        assertTrue(sugs.none { it.kind.stable })
    }

    @Test
    fun `inspector picks the innermost box and reports bounds as screen percentages`() {
        val snap = UiKit.snap(page(node(b = box(0, 0, 1080, 1200), clickable = true, kids = arrayOf(
            node("android.widget.Button", text = "签到", b = box(108, 240, 540, 480), clickable = true),
        ))))
        val m = InspectorModel(snap)
        assertEquals("签到", m.pick(200.0, 300.0, includeLabels = false)?.node?.text)
        assertNotNull(m.pick(900.0, 900.0, includeLabels = false))
        val info = m.info(m.pick(200.0, 300.0, false)!!).toMap()
        assertEquals("[10.0, 10.0, 50.0, 20.0]", info["边界%"])
        assertEquals("可点击", info["标记"])
    }

    @Test
    fun `selector json round-trips through the rule parser for every field`() {
        val s = Selector(
            textAny = listOf("关闭", "跳过"), cls = "ImageView", clickable = true, region = com.pddhelper.autoswipe.rules.PctRect(60.0, 0.0, 100.0, 30.0),
            sizeMaxPct = 12.5, inside = Selector(id = "*:id/dialog"), index = -1,
        )
        val json = SelectorJson.toText(SelectorJson.encode(s))
        assertEquals("""{"textAny":["关闭","跳过"],"cls":"ImageView","clickable":true,"region":[60,0,100,30],"sizeMaxPct":12.5,"inside":{"id":"*:id/dialog"},"index":-1}""", json)
        assertEquals(s, ToolTestKit.parseTapSelector(json))
        val any = Selector(any = listOf(Selector(desc = "关闭"), Selector(preset = Selector.PRESET_CLOSE_ICON)))
        assertEquals(any, ToolTestKit.parseTapSelector(SelectorJson.toText(SelectorJson.encode(any))))
    }
}
