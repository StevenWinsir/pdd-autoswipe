package com.pddhelper.autoswipe.guard

import org.junit.Assert.assertEquals
import org.junit.Test

class PageClassifierTest {
    private val W = 1080
    private val H = 2400

    private fun root(vararg kids: NodeLite) = NodeLite("FrameLayout", left = 0, top = 0, right = W, bottom = H, children = kids.toList())
    private val feed = NodeLite("androidx.viewpager2.widget.ViewPager2", right = W, bottom = H, scrollable = true)
    private fun action(desc: String, y: Int) = NodeLite("ImageView", desc = desc, left = 960, right = 1060, top = y, bottom = y + 100)
    private val actions = listOf(action("点赞", 1000), action("评论", 1300), action("分享", 1600))
    private fun text(t: String) = NodeLite("TextView", text = t, right = 300, bottom = 80)

    private fun kind(r: NodeLite?) = PageClassifier.classify(r).kind

    @Test fun `video page - feed plus action column`() = assertEquals(PageKind.VIDEO, kind(root(feed, *actions.toTypedArray())))
    @Test fun `video page - action column alone is enough`() = assertEquals(PageKind.VIDEO, kind(root(*actions.toTypedArray())))
    @Test fun `feed alone is not enough - unknown`() = assertEquals(PageKind.UNKNOWN, kind(root(feed)))
    @Test fun `null or empty root is unknown`() {
        assertEquals(PageKind.UNKNOWN, kind(null))
        assertEquals(PageKind.UNKNOWN, kind(NodeLite()))
    }
    @Test fun `action buttons in one row are not a column`() {
        val row = listOf(action("点赞", 1000), action("评论", 1005), action("分享", 1010))
        assertEquals(PageKind.UNKNOWN, kind(root(*row.toTypedArray())))
    }
    @Test fun `action buttons on the left are not the column`() {
        val left = actions.map { it.copy(left = 20, right = 120) }
        assertEquals(PageKind.UNKNOWN, kind(root(*left.toTypedArray())))
    }
    @Test fun `editable input pulls a video-looking page below threshold`() {
        val input = NodeLite("android.widget.EditText", editable = true, right = 500, bottom = 100)
        assertEquals(PageKind.UNKNOWN, kind(root(feed, *actions.toTypedArray(), input)))
    }
    @Test fun `payment overrides video features`() =
        assertEquals(PageKind.PAYMENT, kind(root(feed, *actions.toTypedArray(), text("确认支付"))))
    @Test fun `product page needs two hits`() {
        assertEquals(PageKind.PRODUCT, kind(root(text("加入购物车"), text("立即购买"))))
        assertEquals(PageKind.UNKNOWN, kind(root(text("加入购物车"))))
    }
    @Test fun `live room`() = assertEquals(PageKind.LIVE, kind(root(feed, *actions.toTypedArray(), text("进入直播间"))))
    @Test fun `search page needs editable plus keyword`() {
        val input = NodeLite("android.widget.EditText", editable = true, right = 500, bottom = 100)
        assertEquals(PageKind.SEARCH, kind(root(input, text("搜索"))))
        assertEquals(PageKind.UNKNOWN, kind(root(text("搜索"))))
    }
    @Test fun `dialog by class marker or keyword`() {
        assertEquals(PageKind.DIALOG, kind(root(feed, *actions.toTypedArray(), NodeLite("androidx.appcompat.app.AlertDialog"))))
        assertEquals(PageKind.DIALOG, kind(root(feed, *actions.toTypedArray(), text("我知道了"))))
    }
    @Test fun `every non-video kind maps to a pause reason, video does not`() {
        assertEquals(null, PageKind.VIDEO.pauseReason)
        PageKind.entries.filter { it != PageKind.VIDEO }.forEach { assert(it.pauseReason != null) }
    }
    @Test fun `rules are data - custom keyword changes the result`() {
        val rules = PageRules(categories = listOf(CategoryRule(PageKind.DIALOG, keywords = listOf("广告"))))
        assertEquals(PageKind.DIALOG, PageClassifier.classify(root(text("广告")), rules).kind)
        assertEquals(PageKind.VIDEO, PageClassifier.classify(root(*actions.toTypedArray(), text("我知道了")), rules).kind)
    }
}
