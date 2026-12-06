package com.pddhelper.autoswipe.automation.popup

import com.pddhelper.autoswipe.automation.EngineTestKit
import com.pddhelper.autoswipe.automation.FakeHub
import com.pddhelper.autoswipe.automation.UiKit
import com.pddhelper.autoswipe.automation.UiKit.box
import com.pddhelper.autoswipe.automation.UiKit.node
import com.pddhelper.autoswipe.automation.action.Actuator
import com.pddhelper.autoswipe.automation.action.Clicker
import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.CapturedWindows
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.safety.ApprovedTap
import com.pddhelper.autoswipe.automation.safety.ClickSafety
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.engine.scheduler.SwipeKind
import com.pddhelper.autoswipe.rules.Condition
import com.pddhelper.autoswipe.rules.PopupRule
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleAction
import com.pddhelper.autoswipe.rules.Scene
import com.pddhelper.autoswipe.rules.Selector
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 弹窗拦截三层 + 未知弹窗（交接书 2.6）。 */
class PopupHandlerTest {
    private val hub = FakeHub()
    private val taps = mutableListOf<ApprovedTap>()
    private var backs = 0
    private val samples = mutableListOf<String>()
    private val actuator = object : Actuator {
        override suspend fun swipe(kind: SwipeKind): GestureResult? = GestureResult.COMPLETED
        override suspend fun back(): Boolean { backs++; return true }
        override suspend fun tap(t: ApprovedTap): Boolean { taps += t; return true }
    }
    private var now = 0L
    private val global = EngineTestKit.builtinRules().globalPopups
    private val handler = PopupHandler(
        global, Clicker(actuator, ClickSafety(MonotonicClock { now }), hub.state, hub::dispatch), actuator,
        PopupSampleSink { _, r -> samples += r.id }, hub.state, hub::dispatch,
    )

    /** 升级弹窗（独立窗口）：“以后再说”与“立即下载”并排；页面底下还有一个“关闭”文字按钮（被弹窗遮住）。 */
    private fun upgrade(): ScreenSnapshot = UiKit.snap(
        UiKit.window(node(kids = arrayOf(node(text = "关闭", b = box(40, 2200, 300, 2300), clickable = true)))),
        UiKit.window(node(cls = "android.widget.FrameLayout", b = box(90, 800, 990, 1600), kids = arrayOf(
            node(text = "发现新版本", b = box(140, 840, 940, 920)),
            node(cls = "android.widget.Button", text = "以后再说", b = box(140, 1450, 520, 1550), clickable = true),
            node(cls = "android.widget.Button", text = "立即下载", b = box(560, 1450, 940, 1550), clickable = true),
        )), id = 2, layer = 1, b = box(90, 800, 990, 1600)),
    )

    @Test fun `global library taps the dismiss button inside the popup, never the download button`() = runTest {
        assertEquals(PopupOutcome.HANDLED, handler.genericPopups(upgrade(), UiKit.rule(), null, MatchEnv()))
        assertEquals("0/1", taps.single().nodePath)
        assertEquals(2, taps.single().windowId)
        assertEquals(RunState.Running, hub.state.value)
    }

    @Test fun `global library only looks inside the popup`() = runTest {
        // 弹窗里只有“立即下载”：页面底下的“关闭”不能点（它在弹窗外）；弹窗里没有“×” → 未知弹窗 → 返回键
        val s = UiKit.snap(
            UiKit.window(node(kids = arrayOf(node(text = "关闭", b = box(40, 2200, 300, 2300), clickable = true)))),
            UiKit.window(node(cls = "android.widget.FrameLayout", b = box(90, 800, 990, 1600), kids = arrayOf(
                node(cls = "android.widget.Button", text = "立即下载", b = box(560, 1450, 940, 1550), clickable = true),
            )), id = 2, layer = 1, b = box(90, 800, 990, 1600)),
        )
        assertEquals(PopupOutcome.HANDLED, handler.genericPopups(s, UiKit.rule(), null, MatchEnv()))
        assertTrue(taps.isEmpty())
        assertEquals(1, backs)
    }

    @Test fun `app specific popups come first and may press back`() = runTest {
        val rule = UiKit.rule().copy(popups = listOf(
            PopupRule("teen", Condition.Exists(Selector(text = "青少年模式")), tap = Selector(text = "我知道了")),
            PopupRule("upgrade", Condition.Exists(Selector(text = "发现新版本")), back = true),
        ))
        assertEquals(PopupOutcome.HANDLED, handler.appPopups(upgrade(), rule, MatchEnv()))
        assertEquals(1, backs)
        assertTrue(taps.isEmpty())
        val teen = UiKit.snap(node(kids = arrayOf(
            node(text = "青少年模式", b = box(100, 900, 900, 1000)),
            node(text = "我知道了", b = box(300, 1300, 700, 1400), clickable = true),
        )))
        assertEquals(PopupOutcome.HANDLED, handler.appPopups(teen, rule, MatchEnv()))
        assertEquals("0/1", taps.single().nodePath)
        // 不匹配就不处理
        assertEquals(PopupOutcome.NONE, handler.appPopups(UiKit.snap(node()), rule, MatchEnv()))
    }

    @Test fun `a scene that taps inside the popup handles it itself, one that taps beneath gets the popup closed first`() = runTest {
        val inside = Scene("upgrade_dialog", actions = listOf(RuleAction.Tap(Selector(text = "以后再说"))))
        assertEquals(PopupOutcome.NONE, handler.genericPopups(upgrade(), UiKit.rule(), inside, MatchEnv()))
        assertTrue(taps.isEmpty())
        val beneath = Scene("page", actions = listOf(RuleAction.Tap(Selector(text = "关闭", inside = Selector(cls = "android.view.View")))))
        assertEquals(PopupOutcome.HANDLED, handler.genericPopups(upgrade(), UiKit.rule(), beneath, MatchEnv()))
        assertEquals("先关弹窗：点弹窗里的“以后再说”", 2, taps.single().windowId)
    }

    @Test fun `a scene tapping beneath an unknown strong popup gets one back press instead of a blind tap`() = runTest {
        val s = UiKit.snap(
            UiKit.window(node(kids = arrayOf(node(text = "去完成", b = box(800, 2200, 1040, 2300), clickable = true)))),
            UiKit.window(node(cls = "android.widget.FrameLayout", b = box(90, 800, 990, 1600), kids = arrayOf(
                node(text = "神秘弹窗", b = box(140, 840, 940, 920)),
            )), id = 2, layer = 1, b = box(90, 800, 990, 1600)),
        )
        val scene = Scene("center", actions = listOf(RuleAction.Tap(Selector(text = "去完成"))))
        assertEquals(PopupOutcome.HANDLED, handler.genericPopups(s, UiKit.rule(), scene, MatchEnv()))
        assertEquals(1, backs)
        assertTrue(taps.isEmpty())
    }

    @Test fun `rules without global popups are left alone, without walking the tree`() = runTest {
        var loads = 0
        val lazy = ScreenSnapshot(UiKit.APP, null, 1080, 2400) { _: CaptureLimits -> loads++; CapturedWindows.EMPTY }
        assertEquals(PopupOutcome.NONE, handler.genericPopups(lazy, UiKit.rule(globalPopups = false), null, MatchEnv()))
        assertEquals(PopupOutcome.NONE, handler.genericPopups(lazy, UiKit.rule(listOf(Rule.WILDCARD)), null, MatchEnv()))
        assertEquals(PopupOutcome.NONE, handler.appPopups(lazy, UiKit.rule(), MatchEnv()))
        assertEquals("关闭全局弹窗库/通配规则/没有专属弹窗时不遍历节点树", 0, loads)
        assertTrue(taps.isEmpty())
    }

    @Test fun `close icon is the third layer`() = runTest {
        val f = EngineTestKit.fixtureDir("_popups").resolve("close_icon_1.json")
        // 夹具 1 的“立即领取”不在全局库里，于是落到“×”
        assertEquals(PopupOutcome.HANDLED, handler.genericPopups(EngineTestKit.loadFixture(f), UiKit.rule(), null, MatchEnv()))
        assertEquals("0/3", taps.single().nodePath)
    }

    @Test fun `unknown strong popup gets one back press, then a single sample, and no more backs`() = runTest {
        val s = UiKit.snap(
            UiKit.window(node()),
            UiKit.window(node(cls = "android.widget.FrameLayout", b = box(90, 800, 990, 1600), kids = arrayOf(
                node(text = "神秘弹窗", b = box(140, 840, 940, 920)),
                node(cls = "android.widget.Button", text = "去领取", b = box(140, 1450, 940, 1550), clickable = true),
            )), id = 2, layer = 1, b = box(90, 800, 990, 1600)),
        )
        assertEquals(PopupOutcome.HANDLED, handler.genericPopups(s, UiKit.rule(), null, MatchEnv()))
        repeat(3) { assertEquals(PopupOutcome.NONE, handler.genericPopups(s, UiKit.rule(), null, MatchEnv())) }
        assertEquals("同一段未知弹窗只按一次返回", 1, backs)
        assertEquals("同一画面只存一份采样", listOf("t"), samples)
        assertTrue(taps.isEmpty())
        // 认出了场景（场景不点击）时，不把它当未知弹窗
        val quiet = PopupHandler(global, Clicker(actuator, ClickSafety(MonotonicClock { now }), hub.state, hub::dispatch), actuator, PopupSampleSink.NONE, hub.state, hub::dispatch)
        assertEquals(PopupOutcome.NONE, quiet.genericPopups(s, UiKit.rule(), Scene("x", actions = listOf(RuleAction.Back)), MatchEnv()))
    }

    @Test fun `a centered card guess never triggers the back key`() = runTest {
        val f = EngineTestKit.fixtureDir("_popups").resolve("close_icon_2.json")
        val s = EngineTestKit.loadFixture(f)
        // 去掉关闭圆钮：卡片里只有“去看看”（禁点、也不在库里）
        val noClose = ScreenSnapshot.of(s.foregroundPackage, s.windows().windows.map { w ->
            w.copy(root = w.root!!.copy(children = w.root!!.children.mapIndexed { i, c -> if (i == 1) c.copy(children = c.children.take(1)) else c }))
        }, screenWidth = 1080, screenHeight = 2400)
        assertEquals(PopupForm.Kind.CARD, PopupDetector.detect(noClose, noClose.index())?.kind)
        assertEquals(PopupOutcome.NONE, handler.genericPopups(noClose, UiKit.rule(), null, MatchEnv()))
        assertEquals(0, backs)
    }

    @Test fun `a blocked popup button stops and pauses with safety blocked`() = runTest {
        val rule = UiKit.rule().copy(popups = listOf(PopupRule("ad", Condition.Exists(Selector(text = "发现新版本")), tap = Selector(text = "立即下载"))))
        assertEquals(PopupOutcome.STOPPED, handler.appPopups(upgrade(), rule, MatchEnv()))
        assertEquals(RunState.AutoPaused(AutoPauseReason.SAFETY_BLOCKED), hub.state.value)
        assertTrue(taps.isEmpty())
    }
}
