package com.pddhelper.autoswipe.tools

import com.pddhelper.autoswipe.automation.FakeApp
import com.pddhelper.autoswipe.automation.FakeApp.Companion.page
import com.pddhelper.autoswipe.automation.FakeApp.Companion.row
import com.pddhelper.autoswipe.automation.FakeApp.Companion.text
import com.pddhelper.autoswipe.automation.FakeApp.Companion.window
import com.pddhelper.autoswipe.automation.RuleRig
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.UiNode
import com.pddhelper.autoswipe.automation.perception.UiWindow
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.automation.scene.SceneMatcher
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleAction
import com.pddhelper.autoswipe.rules.RuleParseResult
import com.pddhelper.autoswipe.rules.RuleParser
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 一个**新的** B 类 App（不在内置规则里）："福利中心"点"立即观看" → 20 秒广告 → "恭喜，奖励已到账"点"关闭"（只有描述的图标）→ 回到福利中心。
 * 示教录制时由测试按时间顺序喂事件（与无障碍服务转发的一样）；生成草稿后再交给真正的引擎跑。
 */
class FakeNewBApp(private val adSeconds: Int = 20) : FakeApp(PKG) {
    enum class Page { CENTER, AD, DONE }

    var page = Page.CENTER
    private var adStart = 0L
    val rewards get() = events.count { it == "reward" }

    override val activity: String
        get() = if (page == Page.CENTER) "com.example.newb.MainActivity" else "com.ads.sdk.RewardActivity"

    private fun tick() { if (page == Page.AD && now() - adStart >= adSeconds * 1000L) page = Page.DONE }

    override fun windows(): List<UiWindow> {
        tick()
        if (fg != pkg) return emptyList()
        val root = when (page) {
            Page.CENTER -> page(
                text("福利中心", intArrayOf(40, 160, 400, 240)),
                text("我的金币 1280", intArrayOf(40, 260, 600, 330)),
                row(820, "看视频赚金币", "立即观看"),
                row(960, "下载App领金币", "去完成"),
            )
            Page.AD -> {
                val left = ((adSeconds * 1000L - (now() - adStart) + 999) / 1000).coerceAtLeast(0)
                page(UiNode("android.view.View", top = 300, right = W, bottom = 2000), text("还剩${left}秒", intArrayOf(700, 80, 940, 150)), text("", intArrayOf(960, 70, 1050, 160), clickable = true, desc = "跳过"))
            }
            Page.DONE -> page(UiNode("android.view.View", top = 300, right = W, bottom = 2000), text("恭喜，奖励已到账", intArrayOf(300, 1000, 780, 1080)), text("", intArrayOf(960, 70, 1050, 160), clickable = true, desc = "关闭"))
        }
        return listOf(window(root, pkg))
    }

    override fun onTap(label: String) {
        tick()
        when {
            label == "立即观看" && page == Page.CENTER -> { page = Page.AD; adStart = now() }
            label == "关闭" && page == Page.DONE -> { page = Page.CENTER; events += "reward" }
            label == "跳过" -> error("不应点击广告的跳过按钮")
            label == "去完成" -> error("不应点击“下载App领金币”")
        }
    }

    /** 示教时用户手点的控件 → 无障碍 `TYPE_VIEW_CLICKED` 事件里的信息。 */
    fun clickInfo(label: String): ClickInfo {
        val n = snapshot().allNodes().first { it.clickable && (it.text == label || it.desc == label) }
        return ClickInfo(pkg, n.className, n.viewId, n.text, n.desc, n.left, n.top, n.right, n.bottom)
    }

    companion object { const val PKG = "com.example.newb" }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TeachDraftTest {

    /** 按真实节奏录一遍：每秒一张页面快照，点"立即观看"，看完 20 秒广告，点"关闭"。 */
    private fun recordOneRound(app: FakeNewBApp, clock: LongArray): TeachRecorder {
        app.now = { clock[0] }
        val rec = TeachRecorder("com.pddhelper.autoswipe")
        fun page() = rec.onPage(clock[0], app.snapshot())
        fun click(label: String) {
            rec.onTouch(clock[0])
            val info = app.clickInfo(label)
            val step = rec.onClick(clock[0], info, app.snapshot()) // 点击时立刻采的快照（页面还没切换）
            assertNotNull("应录到：$label", step?.target)
            app.events += "tap $label"; app.onTap(label)
        }
        repeat(2) { page(); clock[0] += 1000 }
        click("立即观看")
        repeat(23) { clock[0] += 1000; page() }
        click("关闭")
        clock[0] += 1000; page()
        return rec
    }

    private fun parse(json: String): Rule = when (val r = RuleParser.parse(json)) {
        is RuleParseResult.Ok -> r.rule
        is RuleParseResult.Failed -> error("草稿没通过校验：${r.errors}")
    }

    @Test
    fun `a recorded round becomes a valid draft - one scene per step, unique match, tap, and waitUntil over the long gap`() {
        val app = FakeNewBApp()
        val rec = recordOneRound(app, longArrayOf(0))
        assertEquals(FakeNewBApp.PKG, rec.targetPackage)
        assertEquals(listOf(TeachStep.Kind.CLICK, TeachStep.Kind.CLICK), rec.steps.map { it.kind })

        val draft = RuleDraftBuilder.build(rec.steps, FakeNewBApp.PKG, "新B应用", "2026.12.06")!!
        val rule = parse(draft.json)
        assertEquals("user.com_example_newb", rule.id)
        assertEquals(listOf("step_1", "step_2"), rule.scenes.map { it.id })
        assertTrue(rule.canClick)

        val s1 = rule.scene("step_1")!!
        val tap1 = s1.actions[0] as RuleAction.Tap
        assertEquals("立即观看", tap1.selector.text)
        val wait = s1.actions[1] as RuleAction.WaitUntil
        assertTrue("间隔 ~22 s → 超时取两倍：${wait.timeoutS}", wait.timeoutS in 40.0..50.0)
        assertEquals(rule.scene("step_2")!!.match, wait.cond)
        val tap2 = rule.scene("step_2")!!.actions.single() as RuleAction.Tap
        assertEquals("关闭", tap2.selector.desc)

        // 每一步的页面都被识别为自己的场景，广告播放页两步都不认（交给 waitUntil）
        val env = MatchEnv()
        val center = rec.steps[0].snapshot!!
        val done = rec.steps[1].snapshot!!
        assertEquals("step_1", SceneMatcher.match(center, rule.scenes, env).scene?.id)
        assertEquals("step_2", SceneMatcher.match(done, rule.scenes, env).scene?.id)
        app.onTap("立即观看") // 回到福利中心后再进一次广告
        assertEquals(FakeNewBApp.Page.AD, app.page)
        assertNull(SceneMatcher.match(app.snapshot(), rule.scenes, env).scene)
        assertTrue(draft.notes.toString(), draft.notes.single().startsWith("草稿共 2 步"))
    }

    @Test
    fun `the draft, after the manual edit of adding a counter, completes 3 rewards in a row on the engine`() = runTest {
        val rec = recordOneRound(FakeNewBApp(), longArrayOf(0))
        val draft = RuleDraftBuilder.build(rec.steps, FakeNewBApp.PKG, "新B应用", "2026.12.06")!!
        // 人工修改：关闭后计数；预算改成每天 3 次（交接书：草稿进入编辑页，人工修改后保存）
        val o = Json.parseToJsonElement(draft.json).jsonObject
        val scenes = o["scenes"]!!.jsonArray.map { s ->
            val so = s.jsonObject
            if (so["id"]!!.jsonPrimitive.content != "step_2") so
            else JsonObject(so + ("actions" to JsonArray(so["actions"]!!.jsonArray + buildJsonObject { put("count", "reward") })))
        }
        val task = o["tasks"]!!.jsonArray[0].jsonObject.let { t ->
            JsonObject(t + ("budget" to buildJsonObject { put("counter", "reward"); put("dailyMax", 3) }))
        }
        val edited = JsonObject(o + ("scenes" to JsonArray(scenes)) + ("tasks" to JsonArray(listOf(task))))
        val rule = parse(edited.toString())

        val app = FakeNewBApp()
        val rig = RuleRig(MonotonicClock { testScheduler.currentTime }, app, listOf("builtin.any_video"), extraRules = listOf(rule))
        launch { rig.runner.run() }
        advanceUntilIdle()

        assertEquals(3, app.rewards)
        assertEquals(3, rig.count(rule.id, "reward"))
        assertEquals(listOf("立即观看", "关闭", "立即观看", "关闭", "立即观看", "关闭"), rig.taps())
        assertEquals(RunState.Stopped, rig.hub.state.value)
        assertEquals(rule.id, rig.tasksDone?.id)
        assertTrue("广告期间没有触发恢复阶梯：${rig.logs.filter { "recover" in it }}", rig.logs.none { "L1" in it || "L3" in it })
    }

    @Test
    fun `a touch that changes the page without a click event is recorded as a missed step and flagged in the draft`() {
        val app = FakeNewBApp()
        val clock = longArrayOf(0)
        app.now = { clock[0] }
        val rec = TeachRecorder("com.pddhelper.autoswipe")
        rec.onPage(0, app.snapshot())
        // 自绘页面：用户点了"立即观看"，但没有 TYPE_VIEW_CLICKED
        clock[0] = 1000; rec.onTouch(1000); app.onTap("立即观看")
        clock[0] = 2000; rec.onPage(2000, app.snapshot())
        assertEquals(listOf(TeachStep.Kind.MISSED), rec.steps.map { it.kind })
        // 广告倒计时在跳，但不算换页；没有触摸时页面自己变了（广告结束）也不算漏录
        for (t in 3..22) { clock[0] = t * 1000L; rec.onPage(clock[0], app.snapshot()) }
        assertEquals(1, rec.steps.size)
        clock[0] = 23_000
        rec.onTouch(23_000)
        rec.onClick(23_000, app.clickInfo("关闭"), app.snapshot())
        app.onTap("关闭")
        clock[0] = 24_000; rec.onPage(24_000, app.snapshot())
        assertEquals("点击之后的换页不算漏录", listOf(TeachStep.Kind.MISSED, TeachStep.Kind.CLICK), rec.steps.map { it.kind })

        val draft = RuleDraftBuilder.build(rec.steps, FakeNewBApp.PKG, null, "2026.12.06")!!
        val rule = parse(draft.json)
        assertTrue(draft.notes.toString(), draft.notes.any { "第 1 步没录到点击，请手动补规则" in it })
        assertTrue("漏录的一步在草稿里标了 _todo", "这一步没录到点击" in draft.json)
        assertTrue("漏录的一步没有 tap", rule.scene("step_1")!!.actions.none { it is RuleAction.Tap })
        assertEquals("关闭", (rule.scene("step_2")!!.actions.single() as RuleAction.Tap).selector.desc)
    }

    @Test
    fun `clicks in this app, system ui and other apps are ignored, and the page before the click is used when the page already switched`() {
        val app = FakeNewBApp()
        val clock = longArrayOf(0)
        app.now = { clock[0] }
        val rec = TeachRecorder("com.pddhelper.autoswipe")
        assertNull(rec.onClick(0, ClickInfo("com.pddhelper.autoswipe", text = "停止"), null))
        assertNull(rec.onClick(0, ClickInfo("com.android.systemui", text = "通知"), null))
        rec.onPage(0, app.snapshot())
        val info = app.clickInfo("立即观看")
        app.onTap("立即观看") // 点击事件到达时页面已经切到广告
        clock[0] = 300
        val step = rec.onClick(300, info, app.snapshot())!!
        assertEquals("立即观看", step.target?.node?.text)
        assertEquals("用的是点击前的周期快照", "福利中心", step.snapshot!!.allNodes().first { it.text != null }.text)
        assertNull("别的 App 的点击不录", rec.onClick(400, ClickInfo("com.android.vending", text = "安装"), null))
        assertEquals(3, rec.ignoredClicks)
        assertTrue(rec.undo())
        assertTrue(rec.steps.isEmpty())
    }

    @Test
    fun `repeating the same step is recorded once in the draft and an empty recording gives no draft`() {
        val app = FakeNewBApp()
        val rec = TeachRecorder("com.pddhelper.autoswipe")
        val snap: ScreenSnapshot = app.snapshot()
        rec.onPage(0, snap)
        rec.onClick(1000, app.clickInfo("立即观看"), snap)
        rec.onClick(5000, app.clickInfo("立即观看"), snap)
        val draft = RuleDraftBuilder.build(rec.steps, FakeNewBApp.PKG, null, "1")!!
        assertEquals(1, parse(draft.json).scenes.size)
        assertNull(RuleDraftBuilder.build(emptyList(), FakeNewBApp.PKG, null, "1"))
        assertTrue(JsonPrimitive(draft.ruleId).content.startsWith("user."))
    }
}
