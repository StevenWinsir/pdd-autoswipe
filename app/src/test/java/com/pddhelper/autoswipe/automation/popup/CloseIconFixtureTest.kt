package com.pddhelper.autoswipe.automation.popup

import com.pddhelper.autoswipe.automation.EngineTestKit
import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.selector.CloseIcon
import com.pddhelper.autoswipe.automation.selector.SelectorEvaluator
import com.pddhelper.autoswipe.rules.Selector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * "×"启发式夹具（第 8 轮验收：`closeIcon` 在 5 份不同弹窗夹具上选中正确按钮）。
 * 夹具 `fixtures/_popups/close_icon_<n>.json` 的 `_expect` 写明弹窗形态与正确的关闭按钮（窗口 id + 节点路径，
 * 节点不可点击时比较它实际会被点击的可点击祖先）。页面上都放了干扰项：被弹窗遮住的右上角图标、头像、位置不对的小图标。
 */
class CloseIconFixtureTest {
    private fun fixtures(): List<File> = EngineTestKit.fixtureDir("_popups").listFiles().orEmpty().filter { it.name.endsWith(".json") }.sortedBy { it.name }

    @Test fun `closeIcon picks the right button on five different popups`() {
        val files = fixtures().filter { it.name.startsWith("close_icon_") }
        assertTrue("至少 5 份夹具：${files.map { it.name }}", files.size >= 5)
        for (f in files) {
            val expect = Json.parseToJsonElement(f.readText()).jsonObject.getValue("_expect").jsonObject
            val snap = EngineTestKit.loadFixture(f)
            val index = snap.index()
            val form = PopupDetector.detect(snap, index)
            assertEquals("${f.name} 弹窗形态", expect.getValue("form").jsonPrimitive.content, form?.kind?.name)
            val first = CloseIcon.candidates(index, snap.screenWidth, snap.screenHeight, form).firstOrNull()
            checkNotNull(first) { "${f.name}：没有候选" }
            val click = index.clickTarget(first)!!
            assertEquals("${f.name} 窗口", expect.getValue("window").jsonPrimitive.int, click.window.id)
            assertEquals("${f.name} 路径", expect.getValue("path").jsonPrimitive.content, click.node.path)
            // 规则里的 preset: closeIcon 与拦截第 3 层是同一个判断
            val viaSelector = SelectorEvaluator.resolve(Selector(preset = Selector.PRESET_CLOSE_ICON), snap, CaptureLimits.DEFAULT).first()
            assertEquals(f.name, first.i, viaSelector.i)
        }
    }

    @Test fun `a plain video feed is not a popup`() {
        val f = fixtures().single { it.name == "none_feed.json" }
        assertTrue(Json.parseToJsonElement(f.readText()).jsonObject.getValue("_expect").jsonObject.getValue("form") is JsonNull)
        val snap = EngineTestKit.loadFixture(f)
        assertNull(PopupDetector.detect(snap, snap.index()))
        // 内置规则的夹具（真机采样）也都不是弹窗
        for (rule in listOf("builtin.pdd_video", "builtin.any_video")) {
            for (g in EngineTestKit.fixtureDir(rule).listFiles().orEmpty().filter { it.name.startsWith("video_feed") }) {
                val s = EngineTestKit.loadFixture(g)
                assertNull("$rule/${g.name}", PopupDetector.detect(s, s.index()))
            }
        }
    }

    @Test fun `covered page icons are never close candidates once a popup is detected`() {
        for (f in fixtures().filter { it.name.startsWith("close_icon_") }) {
            val snap = EngineTestKit.loadFixture(f)
            val index = snap.index()
            val form = PopupDetector.detect(snap, index)!!
            val cands = CloseIcon.candidates(index, snap.screenWidth, snap.screenHeight, form)
            assertTrue(f.name, cands.all { form.onTop(it) })
            assertTrue("${f.name}：被遮住的右上角图标不算", cands.none { it.node.left == 980 && it.node.top == 60 })
        }
    }
}
