package com.pddhelper.autoswipe.automation.selector

import com.pddhelper.autoswipe.automation.UiKit
import com.pddhelper.autoswipe.automation.UiKit.box
import com.pddhelper.autoswipe.automation.UiKit.node
import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.rules.PctPoint
import com.pddhelper.autoswipe.rules.PctRect
import com.pddhelper.autoswipe.rules.Selector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 选择器全部字段（交接书 2.4，第 8 轮验收：各字段至少 2 个正例、2 个反例）。 */
class SelectorFieldsTest {
    /**
     * 任务中心样式的页面：两行"任务说明 + 去完成"、右上角关闭图标、底部输入框、倒计时文字、一个不可见节点。
     */
    private val page: ScreenSnapshot = UiKit.snap(
        node(cls = "android.widget.FrameLayout", kids = arrayOf(
            node(cls = "androidx.viewpager2.widget.ViewPager2", b = box(0, 0, 1080, 2400), scrollable = true),
            node(cls = "android.widget.LinearLayout", b = box(0, 800, 1080, 900), kids = arrayOf(
                node(cls = "android.widget.TextView", text = "看广告领100金币", b = box(40, 820, 600, 880)),
                node(cls = "android.widget.Button", text = "去完成", id = "com.x:id/go", b = box(800, 820, 1040, 880), clickable = true),
            )),
            node(cls = "android.widget.LinearLayout", b = box(0, 1000, 1080, 1100), kids = arrayOf(
                node(cls = "android.widget.TextView", text = "签到领金币", b = box(40, 1020, 600, 1080)),
                node(cls = "android.widget.Button", text = "去完成", id = "com.x:id/go", b = box(800, 1020, 1040, 1080), clickable = true),
            )),
            node(cls = "android.widget.ImageView", desc = "关闭", b = box(980, 60, 1060, 140), clickable = true),
            node(cls = "android.widget.EditText", text = "说点什么", b = box(40, 2200, 700, 2300), editable = true, clickable = true),
            node(cls = "android.widget.TextView", text = "广告 15s", b = box(40, 200, 300, 260)),
            node(cls = "android.widget.TextView", text = "隐藏", b = box(40, 300, 300, 360), visible = false),
        )),
    )

    private fun paths(s: Selector, snap: ScreenSnapshot = page) = SelectorEvaluator.resolve(s, snap, CaptureLimits.DEFAULT).map { it.node.path }
    private fun yes(s: Selector) = assertTrue("应命中：$s", paths(s).isNotEmpty())
    private fun no(s: Selector) = assertTrue("不应命中：$s → ${paths(s)}", paths(s).isEmpty())

    @Test fun id() {
        assertEquals(listOf("0/1/1", "0/2/1"), paths(Selector(id = "*:id/go")))
        yes(Selector(id = "com.x:id/go"))
        no(Selector(id = "*:id/nope"))
        no(Selector(id = "com.y:id/go")) // 不带 * 时必须全等
    }

    @Test fun text() {
        yes(Selector(text = "去完成")); yes(Selector(text = "签到领金币"))
        no(Selector(text = "去完")) // 精确匹配
        no(Selector(text = "隐藏")) // 不可见节点不算
    }

    @Test fun textAny() {
        yes(Selector(textAny = listOf("签到领金币", "x"))); yes(Selector(textAny = listOf("说点什么")))
        no(Selector(textAny = listOf("a", "b"))); no(Selector(textAny = listOf("去完成 ")))
    }

    @Test fun textContains() {
        assertEquals(listOf("0/1/0", "0/2/0"), paths(Selector(textContains = "金币")))
        yes(Selector(textContains = "15s"))
        no(Selector(textContains = "钻石")); no(Selector(textContains = "隐"))
    }

    @Test fun textRegex() {
        yes(Selector(textRegex = Regex("\\d+s"))); yes(Selector(textRegex = Regex("^签到")))
        no(Selector(textRegex = Regex("^金币"))); no(Selector(textRegex = Regex("\\d{4}")))
    }

    @Test fun descAndDescRegex() {
        yes(Selector(desc = "关闭")); yes(Selector(desc = "关闭", clickable = true))
        no(Selector(desc = "关")); no(Selector(desc = "关闭", editable = true))
        yes(Selector(descRegex = Regex("^关"))); yes(Selector(descRegex = Regex("闭$")))
        no(Selector(descRegex = Regex("^开"))); no(Selector(descRegex = Regex("x")))
    }

    @Test fun cls() {
        assertEquals(2, paths(Selector(cls = "Button")).size); yes(Selector(cls = "EditText"))
        no(Selector(cls = "ImageButton")); no(Selector(cls = "RecyclerView"))
    }

    @Test fun flags() {
        yes(Selector(clickable = true)); yes(Selector(clickable = false, text = "签到领金币"))
        no(Selector(clickable = true, text = "签到领金币")); no(Selector(clickable = false, desc = "关闭"))
        yes(Selector(editable = true)); yes(Selector(editable = false, text = "去完成"))
        no(Selector(editable = true, text = "去完成")); no(Selector(editable = true, cls = "Button"))
        yes(Selector(scrollable = true)); yes(Selector(scrollable = true, cls = "ViewPager2"))
        no(Selector(scrollable = true, cls = "Button")); no(Selector(scrollable = true, text = "去完成"))
    }

    @Test fun region() {
        assertEquals(listOf("0/3"), paths(Selector(region = PctRect(60.0, 0.0, 100.0, 30.0), clickable = true))) // 右上角
        assertEquals(listOf("0/1/0", "0/2/0"), paths(Selector(region = PctRect(0.0, 30.0, 60.0, 50.0), textContains = "金币")))
        no(Selector(region = PctRect(0.0, 0.0, 10.0, 5.0)))
        no(Selector(region = PctRect(50.0, 90.0, 100.0, 100.0), editable = true)) // 输入框中心在左下
    }

    @Test fun sizeMaxPct() {
        yes(Selector(sizeMaxPct = 10.0, desc = "关闭")) // 80px ≤ 108px
        yes(Selector(sizeMaxPct = 30.0, text = "去完成")) // 240px ≤ 324px
        no(Selector(sizeMaxPct = 5.0, desc = "关闭")) // 80px > 54px
        no(Selector(sizeMaxPct = 20.0, text = "看广告领100金币")) // 560px > 216px
    }

    @Test fun inside() {
        assertEquals(2, paths(Selector(text = "去完成", inside = Selector(cls = "LinearLayout"))).size)
        yes(Selector(text = "说点什么", inside = Selector(cls = "FrameLayout")))
        no(Selector(text = "去完成", inside = Selector(scrollable = true)))
        no(Selector(text = "去完成", inside = Selector(text = "签到领金币"))) // 兄弟不是祖先
    }

    @Test fun hasChild() {
        assertEquals(listOf("0/2"), paths(Selector(cls = "LinearLayout", hasChild = Selector(text = "签到领金币"))))
        assertEquals(listOf("0", "0/1"), paths(Selector(hasChild = Selector(textContains = "广告领"))))
        no(Selector(cls = "LinearLayout", hasChild = Selector(text = "钻石")))
        no(Selector(cls = "Button", hasChild = Selector(text = "去完成"))) // 自己不算自己的子节点
    }

    @Test fun nearest() {
        // “同一行的‘去完成’”：参照“签到领金币”取第二行的按钮，参照“看广告”取第一行
        assertEquals("0/2/1", paths(Selector(text = "去完成", nearest = Selector(textContains = "签到"))).first())
        assertEquals("0/1/1", paths(Selector(text = "去完成", nearest = Selector(textRegex = Regex("^看广告")))).first())
        no(Selector(text = "去完成", nearest = Selector(text = "不存在"))) // 参照不存在 = 不命中
        no(Selector(text = "钻石", nearest = Selector(text = "签到领金币")))
    }

    @Test fun index() {
        assertEquals(listOf("0/2/1"), paths(Selector(text = "去完成", index = 1)))
        assertEquals(listOf("0/2/1"), paths(Selector(text = "去完成", index = -1)))
        assertEquals(listOf("0/1/1"), paths(Selector(text = "去完成", index = 0)))
        assertEquals(listOf("0/1/1"), paths(Selector(text = "去完成", nearest = Selector(textContains = "签到"), index = 1))) // 第二近
        no(Selector(text = "去完成", index = 2))
        no(Selector(text = "去完成", index = -3))
    }

    @Test fun point() {
        assertEquals(TapTarget.Point(540.0, 1200.0), SelectorEvaluator.target(Selector(point = PctPoint(50.0, 50.0)), page, CaptureLimits.DEFAULT))
        assertEquals(TapTarget.Point(1080.0, 0.0), SelectorEvaluator.target(Selector(point = PctPoint(100.0, 0.0)), page, CaptureLimits.DEFAULT))
        no(Selector(point = PctPoint(50.0, 50.0))) // 坐标不是控件：exists 永远不成立
        val noScreen = ScreenSnapshot.of(UiKit.APP, emptyList())
        assertNull("屏幕尺寸未知时不能换算", SelectorEvaluator.target(Selector(point = PctPoint(50.0, 50.0)), noScreen, CaptureLimits.DEFAULT))
    }

    @Test fun any() {
        assertEquals(listOf("0/1/1", "0/2/1"), paths(Selector(any = listOf(Selector(text = "nope"), Selector(text = "去完成")))))
        assertEquals(listOf("0/3"), paths(Selector(any = listOf(Selector(desc = "关闭"), Selector(text = "去完成")))))  // 第一个有命中的为准
        no(Selector(any = listOf(Selector(text = "a"), Selector(text = "b"))))
        val t = SelectorEvaluator.target(Selector(any = listOf(Selector(text = "a"), Selector(point = PctPoint(10.0, 10.0)))), page, CaptureLimits.DEFAULT)
        assertEquals("坐标作为最后的备选", TapTarget.Point(108.0, 240.0), t)
        assertNull(SelectorEvaluator.target(Selector(any = listOf(Selector(text = "a"), Selector(text = "b"))), page, CaptureLimits.DEFAULT))
    }

    @Test fun closeIconPreset() {
        // 没有弹窗时，“×”只认屏幕右上 30% 区域
        assertEquals(listOf("0/3"), paths(Selector(preset = Selector.PRESET_CLOSE_ICON)))
        yes(Selector(preset = Selector.PRESET_CLOSE_ICON, clickable = true))
        no(Selector(preset = Selector.PRESET_CLOSE_ICON, text = "去完成"))
        val noIcon = UiKit.snap(node(kids = arrayOf(node(cls = "android.widget.ImageView", desc = "搜索", b = box(980, 60, 1060, 140), clickable = true))))
        assertTrue("有描述且不是“关闭”的图标不是关闭按钮", paths(Selector(preset = Selector.PRESET_CLOSE_ICON), noIcon).isEmpty())
    }
}
