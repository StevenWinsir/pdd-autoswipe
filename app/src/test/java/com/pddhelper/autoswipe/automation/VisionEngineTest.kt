package com.pddhelper.autoswipe.automation

import com.pddhelper.autoswipe.automation.UiKit.box
import com.pddhelper.autoswipe.automation.UiKit.node
import com.pddhelper.autoswipe.automation.action.Actuator
import com.pddhelper.autoswipe.automation.action.Clicker
import com.pddhelper.autoswipe.automation.action.TapOutcome
import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.CapturedWindows
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotFingerprint
import com.pddhelper.autoswipe.automation.perception.SnapshotJson
import com.pddhelper.autoswipe.automation.perception.UiWindow
import com.pddhelper.autoswipe.automation.popup.PopupHandler
import com.pddhelper.autoswipe.automation.popup.PopupOutcome
import com.pddhelper.autoswipe.automation.popup.PopupSampleSink
import com.pddhelper.autoswipe.automation.safety.ApprovedTap
import com.pddhelper.autoswipe.automation.safety.ClickSafety
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.automation.scene.SceneMatcher
import com.pddhelper.autoswipe.automation.selector.PresetResolver
import com.pddhelper.autoswipe.automation.selector.SelectorEvaluator
import com.pddhelper.autoswipe.automation.selector.TapTarget
import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.engine.scheduler.SwipeKind
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleDefaults
import com.pddhelper.autoswipe.rules.Selector
import com.pddhelper.autoswipe.rules.usesVision
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.vision.Canvas
import com.pddhelper.autoswipe.vision.OcrLine
import com.pddhelper.autoswipe.vision.VisionFrame
import com.pddhelper.autoswipe.vision.VisionSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 视觉兜底接入引擎（第 12 轮）：`ocr:` 选择器、`ocrFallback`、"×"模板兜底、OCR 结果过安全闸门、按需截图、夹具格式。
 * 验收"OCR 识别到“立即下载”时被安全闸门拦截"在这里用夹具验证（真机步骤见点击测试页第 8 项）。
 */
class VisionEngineTest {
    private var now = 0L
    private val safety = ClickSafety(MonotonicClock { now })
    private val rule = UiKit.rule()
    private val limits = CaptureLimits.DEFAULT

    private fun fixture(name: String): ScreenSnapshot = EngineTestKit.loadFixture(EngineTestKit.fixtureDir("_vision").resolve(name))
    private fun ocr(text: String) = Selector(preset = Selector.PRESET_OCR_PREFIX + text)
    private fun target(s: Selector, snap: ScreenSnapshot, fallback: Boolean = false) = SelectorEvaluator.target(s, snap, limits, fallback)

    private fun check(t: TapTarget, snap: ScreenSnapshot): ClickSafety.Verdict { now += 20_000; return safety.check(t, snap, rule) }

    private fun ClickSafety.Verdict.blocked(): ClickSafety.Verdict.Blocked {
        assertTrue("应被拦截：$this", this is ClickSafety.Verdict.Blocked)
        return this as ClickSafety.Verdict.Blocked
    }

    private fun ClickSafety.Verdict.approved(): ApprovedTap {
        assertTrue("应放行：$this", this is ClickSafety.Verdict.Approved)
        return (this as ClickSafety.Verdict.Approved).tap
    }

    /** 记录被截了几次图的来源。 */
    private class CountingSource(private val frame: VisionFrame?) : VisionSource {
        var calls = 0
        override fun capture(reason: String): VisionFrame? { calls++; return frame }
    }

    private fun snapWith(root: com.pddhelper.autoswipe.automation.perception.UiNode, source: VisionSource, vararg extra: UiWindow): ScreenSnapshot {
        val windows = listOf(UiKit.window(root)) + extra
        val cap = CapturedWindows(windows, 0, false, 0)
        return ScreenSnapshot(UiKit.APP, null, UiKit.W, UiKit.H, 0, false, source) { cap }
    }

    // ------------------------------------------------------------------ ocr: 选择器

    @Test fun `ocr selector finds text the node tree does not have`() {
        val s = fixture("webview_tasks_1.json")
        assertTrue("节点树里没有“领取”", s.allNodes().none { it.text?.contains("领取") == true })
        val t = target(ocr("领取"), s) as TapTarget.Visual
        assertEquals(TapTarget.Visual.Source.OCR, t.source)
        assertEquals("领取", t.line?.text)
        assertEquals(540.0, t.x, 0.5)
        assertTrue(SelectorEvaluator.exists(ocr("领取"), s, limits, PresetResolver.NONE))
        assertFalse("普通文字选择器仍只看节点", SelectorEvaluator.exists(Selector(text = "领取"), s, limits, PresetResolver.NONE))
    }

    @Test fun `ocr tap on a harmless button is approved as a gesture tap inside the text box`() {
        val s = fixture("webview_tasks_1.json")
        val tap = check(target(ocr("领取"), s)!!, s).approved()
        assertNull("没有节点可点：走手势点按", tap.nodePath)
        assertEquals(11, tap.windowId)
        assertTrue("取点区域在文字框中心：${tap.area}", tap.area.left >= 440 && tap.area.right <= 640 && tap.area.top >= 1200 && tap.area.bottom <= 1270)
        assertTrue("日志标签不含页面文字：${tap.label}", "领取" !in tap.label && tap.label.startsWith("ocr@"))
    }

    @Test fun `OCR text 立即下载 is blocked by the safety gate (fixture acceptance)`() {
        val s = fixture("webview_tasks_1.json")
        val b = check(target(ocr("立即下载"), s)!!, s).blocked()
        assertEquals(AutoPauseReason.SAFETY_BLOCKED, b.reason)
        assertEquals("已拦截：立即下载", b.detail)
        assertTrue("日志只有被拒词：${b.log}", b.log.startsWith("word=下载") && "立即下载" !in b.log)
    }

    @Test fun `row description with a forbidden word blocks the action button next to it`() {
        // “下载抖音极速版领500金币 …… 去完成”：说明文字和按钮是分开的两行 OCR，同一水平带
        val s = fixture("webview_tasks_1.json")
        val t = target(ocr("去完成"), s)!!
        assertEquals("已拦截：下载抖音极速版领500金币", check(t, s).blocked().detail)
    }

    @Test fun `text on this app's own floating overlay is never a target`() {
        // 悬浮状态条（本应用窗口）上写着“看广告 · 广告播放中 领取”：OCR 拍到了，但不能当成目标
        val s = fixture("webview_tasks_1.json")
        assertTrue(SelectorEvaluator.ocrHits(ocr("广告播放中"), s, limits).isEmpty())
        assertEquals(listOf("领取"), SelectorEvaluator.ocrHits(ocr("领取"), s, limits).map { it.line.text })
    }

    @Test fun `dismiss word next to a download button in the same OCR line is approved, the download word is blocked`() {
        val s = fixture("upgrade_dialog_1.json")
        val later = target(Selector(preset = "ocr", text = "以后再说"), s) as TapTarget.Visual
        assertEquals("以后再说", later.matched)
        val tap = check(later, s).approved()
        assertEquals(2, tap.windowId)
        assertTrue("点在“以后再说”上：${tap.area}", tap.area.right <= 460)
        check(target(ocr("立即下载"), s)!!, s).blocked()
        // 同一行里用“包含”找“以后再说”（不是词块全等）也只看命中的词
        check(target(ocr("以后再说"), s)!!, s).approved()
    }

    @Test fun `visual target over a system window or unknown windows is blocked`() {
        val line = OcrLine("领取", 400, 1000, 680, 1080)
        val frame = VisionFrame.of(UiKit.W, UiKit.H, listOf(line))
        val sys = UiWindow(7, UiWindow.TYPE_SYSTEM, 10, "com.android.systemui", false, 0, 900, 1080, 1200)
        val s = snapWith(node(), VisionSource { frame }, sys)
        assertTrue(check(target(ocr("领取"), s)!!, s).blocked().detail.contains("不在"))
        // 没有窗口信息：不确定就不点
        val bare = ScreenSnapshot.of(UiKit.APP, emptyList(), screenWidth = UiKit.W, screenHeight = UiKit.H, frame = frame)
        assertTrue(check(target(ocr("领取"), bare)!!, bare).blocked().detail.contains("无法确认"))
    }

    @Test fun `nodes under the visual target are checked for forbidden words too`() {
        val frame = VisionFrame.of(UiKit.W, UiKit.H, listOf(OcrLine("领取", 400, 1000, 680, 1080)))
        // OCR 只认出“领取”，但这里的节点（可点击卡片）写着“下载App”
        val root = node(kids = arrayOf(node(cls = "android.widget.FrameLayout", b = box(300, 950, 780, 1130), clickable = true, kids = arrayOf(
            node(desc = "下载App领取", b = box(300, 950, 780, 1130)),
        ))))
        val s = snapWith(root, VisionSource { frame })
        assertEquals("已拦截：下载App领取", check(target(ocr("领取"), s)!!, s).blocked().detail)
    }

    @Test fun `click rate limit applies to visual taps`() {
        val s = fixture("webview_tasks_1.json")
        val t = target(ocr("领取"), s)!!
        now = 1_000_000
        repeat(ClickSafety.RATE_MAX) { safety.check(t, s, rule).approved() }
        assertEquals(AutoPauseReason.CLICK_RATE, safety.check(t, s, rule).blocked().reason)
    }

    // ------------------------------------------------------------------ 按需截图

    @Test fun `ordinary selectors never take a screenshot`() {
        val src = CountingSource(VisionFrame.of(UiKit.W, UiKit.H, emptyList()))
        val s = snapWith(node(kids = arrayOf(node(text = "领取", b = box(400, 1000, 680, 1080), clickable = true))), src)
        assertNotNull(target(Selector(text = "领取"), s))
        target(Selector(text = "不存在"), s)
        SelectorEvaluator.exists(Selector(textContains = "领"), s, limits, PresetResolver.NONE)
        SnapshotFingerprint.of(s, limits)
        assertEquals(0, src.calls)
    }

    @Test fun `one snapshot takes at most one screenshot`() {
        val src = CountingSource(VisionFrame.of(UiKit.W, UiKit.H, listOf(OcrLine("领取", 400, 1000, 680, 1080))))
        val s = snapWith(node(), src)
        target(ocr("领取"), s); target(ocr("签到"), s)
        SelectorEvaluator.exists(ocr("领取"), s, limits, PresetResolver.NONE)
        assertEquals(1, src.calls)
    }

    @Test fun `without vision (Android 8-10) ocr selectors simply do not match`() {
        val s = snapWith(node(), VisionSource.NONE)
        assertNull(target(ocr("领取"), s))
        assertFalse(SelectorEvaluator.exists(ocr("领取"), s, limits, PresetResolver.NONE))
        assertNull("closeIcon 节点找不到、也没有截图：不点", target(Selector(preset = Selector.PRESET_CLOSE_ICON), s))
    }

    @Test fun `ocrFallback only kicks in for text-only selectors on a text-sparse tree`() {
        val frame = VisionFrame.of(UiKit.W, UiKit.H, listOf(OcrLine("立即签到", 400, 1000, 680, 1080)))
        val sparse = CountingSource(frame)
        val s = snapWith(node(kids = arrayOf(node(cls = "android.webkit.WebView", b = box(0, 200, 1080, 2400)))), sparse)
        assertTrue(target(Selector(text = "立即签到"), s, fallback = true) is TapTarget.Visual)
        assertNull("开关关闭时不用 OCR", target(Selector(text = "立即签到"), snapWith(node(), CountingSource(frame))))
        assertNull("带非文字字段的选择器不走 OCR", target(Selector(text = "立即签到", clickable = true), snapWith(node(), CountingSource(frame)), fallback = true))
        // 节点树文字足够多：不截图
        val rich = CountingSource(frame)
        val many = snapWith(node(kids = Array(5) { i -> node(text = "项目$i", b = box(0, i * 100, 500, i * 100 + 80)) }), rich)
        assertNull(target(Selector(text = "立即签到"), many, fallback = true))
        assertEquals(0, rich.calls)
        // 场景条件同样生效（MatchEnv.ocrFallback）
        val cond = com.pddhelper.autoswipe.rules.Condition.Exists(Selector(textContains = "签到"))
        assertTrue(SceneMatcher.eval(cond, s, MatchEnv(ocrFallback = true)))
        assertFalse(SceneMatcher.eval(cond, snapWith(node(), CountingSource(frame)), MatchEnv()))
    }

    // ------------------------------------------------------------------ "×"模板兜底

    /** 独立弹窗窗口（强弹窗形态）里没有任何“×”节点，只有截图上画着“×”。 */
    private fun popupWithDrawnClose(): Pair<ScreenSnapshot, CountingSource> {
        val c = Canvas(bg = 50).apply {
            rect(30, 200, 330, 600, 245)
            cross(310.0, 220.0, 12.0, 1.8, 90)
        }
        val src = CountingSource(VisionFrame.of(UiKit.W, UiKit.H, emptyList(), gray = c.image(3.0)))
        val dialog = UiKit.window(
            node(cls = "android.app.Dialog\$DecorView", b = box(90, 600, 990, 1800), kids = arrayOf(node(cls = "android.webkit.WebView", b = box(90, 600, 990, 1800)))),
            id = 2, layer = 1, b = box(90, 600, 990, 1800),
        )
        return snapWith(node(), src, dialog) to src
    }

    @Test fun `closeIcon falls back to template matching on the screenshot`() {
        val (s, src) = popupWithDrawnClose()
        val t = target(Selector(preset = Selector.PRESET_CLOSE_ICON), s) as TapTarget.Visual
        assertEquals(TapTarget.Visual.Source.TEMPLATE, t.source)
        assertEquals(930.0, t.x, 15.0)
        assertEquals(660.0, t.y, 15.0)
        assertEquals(1, src.calls)
        val tap = check(t, s).approved()
        assertEquals(2, tap.windowId)
    }

    @Test fun `popup handler closes a strong popup through the template fallback`() = runTest {
        val hub = FakeHub()
        val taps = mutableListOf<ApprovedTap>()
        var backs = 0
        val actuator = object : Actuator {
            override suspend fun swipe(kind: SwipeKind): GestureResult? = GestureResult.COMPLETED
            override suspend fun back(): Boolean { backs++; return true }
            override suspend fun tap(t: ApprovedTap): Boolean { taps += t; return true }
        }
        val handler = PopupHandler(
            EngineTestKit.builtinRules().globalPopups, Clicker(actuator, safety, hub.state, hub::dispatch), actuator,
            PopupSampleSink.NONE, hub.state, hub::dispatch,
        )
        val (s, _) = popupWithDrawnClose()
        assertEquals(PopupOutcome.HANDLED, handler.genericPopups(s, rule, null, MatchEnv()))
        assertEquals("模板命中直接点，不按返回键", 0, backs)
        val tap = taps.single()
        assertNull(tap.nodePath)
        assertTrue("点在“×”附近：${tap.area}", tap.area.left in 900..960 && tap.area.top in 630..690)
        assertEquals(RunState.Running, hub.state.value)
    }

    @Test fun `template tap is blocked when OCR sees a forbidden word on the icon`() {
        val (base, _) = popupWithDrawnClose()
        // 同一画面，OCR 在“×”的位置认出了“下载”：不点
        val c = Canvas(bg = 50).apply { rect(30, 200, 330, 600, 245); cross(310.0, 220.0, 12.0, 1.8, 90) }
        val frame = VisionFrame.of(UiKit.W, UiKit.H, listOf(OcrLine("下载", 905, 640, 960, 680)), gray = c.image(3.0))
        val s = ScreenSnapshot(UiKit.APP, null, UiKit.W, UiKit.H, 0, false, VisionSource { frame }) { base.windows(limits) }
        check(target(Selector(preset = Selector.PRESET_CLOSE_ICON), s)!!, s).blocked()
    }

    // ------------------------------------------------------------------ 场景、指纹、夹具格式

    @Test fun `scenes can be recognized by OCR text`() {
        val r = EngineTestKit.parseOk(
            """
            { "schema": 1, "id": "t.web", "name": "t", "version": "1", "packages": ["com.example.video.lite"],
              "tasks": [ { "id": "t", "name": "t", "scenes": ["welfare", "other"] } ],
              "scenes": [
                { "id": "welfare", "priority": 20, "match": { "exists": { "preset": "ocr:每日福利" } },
                  "actions": [ { "tap": { "preset": "ocr", "text": "领取" } } ] },
                { "id": "other", "priority": 10, "match": { "activity": "*WebActivity" }, "actions": [ { "wait": [1, 2] } ] }
              ] }
            """.trimIndent(),
        )
        assertTrue(r.usesVision)
        val s = fixture("webview_tasks_1.json")
        assertEquals("welfare", SceneMatcher.match(s, r.scenes, MatchEnv(limits = r.defaults.capture)).scene?.id)
        val noVision = ScreenSnapshot.of(s.foregroundPackage, s.windows().windows, s.activity, UiKit.W, UiKit.H)
        assertEquals("没有截图时退到下一个场景", "other", SceneMatcher.match(noVision, r.scenes, MatchEnv()).scene?.id)
    }

    @Test fun `fingerprint includes OCR text once OCR has run`() {
        fun snap(text: String) = snapWith(node(), VisionSource { VisionFrame.of(UiKit.W, UiKit.H, listOf(OcrLine(text, 0, 0, 10, 10))) })
        val a = snap("倒计时 15")
        val b = snap("倒计时 14")
        assertEquals("没做 OCR 时与节点指纹相同", SnapshotFingerprint.of(a, limits), SnapshotFingerprint.of(b, limits))
        a.ocrLines(); b.ocrLines()
        assertTrue(SnapshotFingerprint.of(a, limits) != SnapshotFingerprint.of(b, limits))
    }

    @Test fun `snapshot json carries OCR lines and old fixtures have none`() {
        val s = fixture("upgrade_dialog_1.json")
        s.ocrLines()
        val again = SnapshotJson.decode(SnapshotJson.encode(s))
        assertEquals(s.ocrLines(), again.ocrLines())
        assertEquals(2, again.ocrLines()!![1].elements.size)
        val old = EngineTestKit.loadFixture(EngineTestKit.fixtureDir("_popups").resolve("close_icon_1.json"))
        assertNull("旧夹具没有截图", old.ocrLines())
        assertFalse("没做 OCR 的快照不写 ocr 字段", "\"ocr\"" in SnapshotJson.encode(snapWith(node(), VisionSource.NONE)))
    }

    @Test fun `ocrFallback default is off and rules without ocr do not use vision`() {
        assertFalse(RuleDefaults().ocrFallback)
        assertFalse(EngineTestKit.builtinRules().rules.any { it.usesVision })
        assertTrue(rule.copy(defaults = RuleDefaults(ocrFallback = true)).usesVision)
    }
}
