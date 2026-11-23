package com.pddhelper.autoswipe.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationTest {
    private val W = 1000
    private val H = 2000

    /** 全屏根 + 视频画面层 + 滚动容器 + 右侧 n 个可点击小按钮（竖排）。 */
    private fun videoPage(buttons: Int = 4, surface: Boolean = true, scroll: Boolean = true, editable: Boolean = false, clickable: Boolean = true): NodeLite {
        val kids = ArrayList<NodeLite>()
        if (surface) kids += NodeLite("android.view.SurfaceView", right = W, bottom = H)
        if (scroll) kids += NodeLite("androidx.recyclerview.widget.RecyclerView", right = W, bottom = H, scrollable = true)
        repeat(buttons) { i ->
            kids += NodeLite("android.widget.ImageView", left = 880, top = 800 + i * 160, right = 960, bottom = 880 + i * 160, clickable = clickable)
        }
        if (editable) kids += NodeLite("android.widget.EditText", left = 0, top = 1800, right = 800, bottom = 1900, editable = true)
        return NodeLite("android.widget.FrameLayout", right = W, bottom = H, children = kids)
    }

    /** 首页：滚动容器 + 底部导航，没有右侧按钮列和视频层。 */
    private fun homePage() = NodeLite(
        "android.widget.FrameLayout", right = W, bottom = H,
        children = listOf(
            NodeLite("androidx.recyclerview.widget.RecyclerView", right = W, bottom = 1850, scrollable = true),
            NodeLite("android.widget.TextView", left = 20, top = 1900, right = 200, bottom = 1990, clickable = true),
        ),
    )

    @Test fun extractsFeatures() {
        val f = PageFeatures.extract(videoPage(buttons = 4))
        assertTrue(f.surface)
        assertEquals(1.0, f.feedW, 1e-9)
        assertEquals(4, f.rightClickRows)
        assertTrue(f.rightSmallRows >= 4)
        assertFalse(f.editable)
        val h = PageFeatures.extract(homePage())
        assertFalse(h.surface)
        assertEquals(0, h.rightClickRows)
    }

    @Test fun nonClickableButtonsStillCountAsSmallRows() {
        val f = PageFeatures.extract(videoPage(buttons = 4, clickable = false))
        assertEquals(0, f.rightClickRows)
        assertTrue(f.rightSmallRows >= 4)
    }

    @Test fun featureCodecRoundTripAndGarbage() {
        val f = PageFeatures.extract(videoPage())
        assertEquals(f, PageFeatures.decode(f.encode()))
        assertEquals(listOf(f, f), PageFeatures.decodeList(PageFeatures.encodeList(listOf(f, f))))
        assertNull(PageFeatures.decode("1,2,3"))
        assertTrue(PageFeatures.decodeList("x;;y").isEmpty())
    }

    @Test fun learnsFromVideoAndNegativeSamples() {
        val pos = listOf(videoPage(4), videoPage(5), videoPage(4)).map(PageFeatures::extract)
        val neg = listOf(homePage()).map(PageFeatures::extract)
        val r = VideoRuleLearner.learn(pos, neg)
        assertTrue(r is LearnResult.Ok)
        val rule = (r as LearnResult.Ok).rule
        assertEquals(3, rule.rightClickRows) // 样本最少 4 行，宽容版降 2 行但不低于 3
        assertTrue(rule.surface && rule.feedMinW != null && rule.forbidEditable)
        pos.forEach { assertTrue(rule.matches(it)) }
        neg.forEach { assertFalse(rule.matches(it)) }
        // 少了按钮列/视频层的页面不匹配；出现输入框也不匹配
        assertFalse(rule.matches(PageFeatures.extract(videoPage(buttons = 1))))
        assertFalse(rule.matches(PageFeatures.extract(videoPage(surface = false))))
        assertFalse(rule.matches(PageFeatures.extract(videoPage(editable = true))))
    }

    @Test fun needsEnoughPositives() {
        assertTrue(VideoRuleLearner.learn(listOf(PageFeatures.extract(videoPage())), emptyList()) is LearnResult.Fail)
    }

    @Test fun weakRuleWithoutNegativesIsRejected() {
        // 只有滚动容器这一个稳定特征
        val p = PageFeatures.extract(videoPage(buttons = 0, surface = false))
        val r = VideoRuleLearner.learn(listOf(p, p), emptyList())
        assertTrue(r is LearnResult.Fail)
        // 有非视频样本时：若它能区分则放行，若不能则拒绝
        val homeLike = PageFeatures.extract(homePage())
        assertTrue(VideoRuleLearner.learn(listOf(p, p), listOf(homeLike)) is LearnResult.Fail) // 首页同样有大滚动容器
    }

    @Test fun rejectsRuleThatCannotTellNegativeApart() {
        val pos = listOf(videoPage(), videoPage()).map(PageFeatures::extract)
        val r = VideoRuleLearner.learn(pos, listOf(videoPage()).map(PageFeatures::extract))
        assertTrue(r is LearnResult.Fail)
    }

    @Test fun noStableFeaturesFails() {
        val empty = PageFeatures.extract(NodeLite("android.widget.FrameLayout", right = W, bottom = H))
        val r = VideoRuleLearner.learn(listOf(empty, empty), emptyList())
        assertTrue(r is LearnResult.Fail)
        assertTrue((r as LearnResult.Fail).reason.contains("诊断"))
    }

    @Test fun ruleCodec() {
        val rule = (VideoRuleLearner.learn(listOf(videoPage(), videoPage()).map(PageFeatures::extract), listOf(homePage()).map(PageFeatures::extract)) as LearnResult.Ok).rule
        val back = LearnedRule.decode(rule.encode())
        assertNotNull(back)
        assertEquals(rule.conditionCount, back!!.conditionCount)
        assertEquals(rule.rightClickRows, back.rightClickRows)
        assertEquals(rule.surface, back.surface)
        assertNull(LearnedRule.decode(null))
        assertNull(LearnedRule.decode("-,-,0,-,-,0")) // 无任何条件的规则无效
        assertNull(LearnedRule.decode("bad"))
    }

    @Test fun samplesAreCapped() {
        val a = List(10) { PageFeatures.extract(videoPage()) }
        assertEquals(VideoRuleLearner.MAX_SAMPLES, VideoRuleLearner.capped(a, a).size)
    }

    // ---------------- 与分类器集成 ----------------

    private fun rules() = PageRules(
        learned = (VideoRuleLearner.learn(listOf(videoPage(), videoPage()).map(PageFeatures::extract), listOf(homePage()).map(PageFeatures::extract)) as LearnResult.Ok).rule,
    )

    @Test fun builtInRulesMissVideoPageButLearnedRuleAccepts() {
        // 无文字、无可识别按钮文字：内置规则打分不足 → 未识别（就是用户遇到的情况的缩影）
        val noText = videoPage(scroll = false)
        assertEquals(PageKind.UNKNOWN, PageClassifier.classify(noText).kind)
        val withLearned = PageRules(learned = rules().learned)
        assertEquals(PageKind.VIDEO, PageClassifier.classify(videoPage(), withLearned).kind)
    }

    @Test fun learnedRuleIsStrictAndVetoesStillWin() {
        val r = rules()
        assertEquals(PageKind.UNKNOWN, PageClassifier.classify(homePage(), r).kind)
        // 视频页里出现支付关键词：否决规则优先
        val pay = videoPage().let { it.copy(children = it.children + NodeLite("android.widget.TextView", text = "确认支付", right = 100, bottom = 50)) }
        assertEquals(PageKind.PAYMENT, PageClassifier.classify(pay, r).kind)
        // 输入框出现（评论输入态）：不再是视频页
        assertEquals(PageKind.UNKNOWN, PageClassifier.classify(videoPage(editable = true), r).kind)
    }

    @Test fun relaxedRuleAcceptsVideosWithFewerButtonsButStillRejectsNegatives() {
        // 样本：6、7 行按钮；非视频页 3 行。宽容版门槛 = 6-2 = 4 行
        val pos = listOf(videoPage(6), videoPage(7)).map(PageFeatures::extract)
        val neg = listOf(PageFeatures.extract(homePage()))
        val rule = (VideoRuleLearner.learn(pos, neg) as LearnResult.Ok).rule
        assertEquals(4, rule.rightClickRows)
        assertTrue("换个按钮更少的视频（5 行）也应认得出", rule.matches(PageFeatures.extract(videoPage(5))))
        assertFalse(rule.matches(PageFeatures.extract(videoPage(3))))
        neg.forEach { assertFalse(rule.matches(it)) }
    }

    @Test fun fallsBackToStrictWhenRelaxedWouldMatchNegative() {
        val pos = listOf(videoPage(5), videoPage(5)).map(PageFeatures::extract)
        val neg = listOf(videoPage(3, surface = false)).map(PageFeatures::extract) // 与视频页只差在没有 Surface
        val r = VideoRuleLearner.learn(pos, neg)
        assertTrue(r is LearnResult.Ok)
        val rule = (r as LearnResult.Ok).rule
        neg.forEach { assertFalse(rule.matches(it)) }
    }
}
