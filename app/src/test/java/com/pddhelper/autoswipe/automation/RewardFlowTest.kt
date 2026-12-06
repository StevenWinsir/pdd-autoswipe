package com.pddhelper.autoswipe.automation

import com.pddhelper.autoswipe.automation.FakeApp.Companion.page
import com.pddhelper.autoswipe.automation.FakeApp.Companion.row
import com.pddhelper.autoswipe.automation.FakeApp.Companion.text
import com.pddhelper.autoswipe.automation.FakeApp.Companion.window
import com.pddhelper.autoswipe.automation.perception.UiNode
import com.pddhelper.autoswipe.automation.perception.UiWindow
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 假的"抖音极速版"：赚钱页 → 激励广告（倒计时）→ 奖励已领取 → 恭喜获得弹窗 → 赚钱页。 */
class FakeRewardApp(private val adSeconds: Int = 15) : FakeApp(PKG) {
    enum class Page { FEED, CENTER, AD, DONE, DIALOG, BLANK }

    var page = Page.CENTER
    private var adStart = 0L
    var upgrade = false

    /** 第 n 次进入广告后 [jumpAtS] 秒"误点了广告"跳到应用商店；商店里按返回没用，只能拉起。 */
    var jumpOnAd: Int? = null
    var jumpAtS = 5
    private var ads = 0

    /** 点"去领取"后进入一个认不出的页面（[breakOnAd] 次广告起），只有重启 App 才能恢复；[stuckForever] = 重启也不行。 */
    var breakOnAd: Int? = null
    var stuckForever = false

    override val activity: String?
        get() = if (page == Page.AD || page == Page.DONE) "com.bytedance.sdk.openadsdk.activity.TTRewardVideoActivity" else "com.ss.android.ugc.aweme.lite.MainActivity"

    private fun tick() {
        if (page == Page.AD) {
            val t = now() - adStart
            if (jumpOnAd == ads && t >= jumpAtS * 1000L && fg == pkg) { fg = STORE; jumpOnAd = null; events += "jumped to store"; return }
            if (t >= adSeconds * 1000L) page = Page.DONE
        }
    }

    override fun windows(): List<UiWindow> {
        tick()
        if (fg != pkg) return emptyList()
        val root = when (page) {
            Page.FEED -> page(UiNode("androidx.viewpager2.widget.ViewPager2", right = W, bottom = 2300, scrollable = true), text("赚钱", intArrayOf(270, 2280, 540, 2400), clickable = true))
            Page.CENTER -> page(
                text("金币收益", intArrayOf(40, 160, 400, 240)),
                text("日常任务", intArrayOf(40, 700, 400, 780)),
                row(820, "看广告赚金币", "去领取"),
                row(960, "下载App领金币", "去完成"),
                text("赚钱", intArrayOf(270, 2280, 540, 2400), clickable = true),
            )
            Page.AD -> {
                val left = ((adSeconds * 1000L - (now() - adStart) + 999) / 1000).coerceAtLeast(0)
                page(UiNode("android.view.View", top = 300, right = W, bottom = 2000), text("${left}s后可领取奖励", intArrayOf(700, 80, 1040, 150)), text("", intArrayOf(960, 70, 1050, 160), clickable = true, desc = "跳过广告"))
            }
            Page.DONE -> page(UiNode("android.view.View", top = 300, right = W, bottom = 2000), text("奖励已领取", intArrayOf(700, 80, 940, 150)), text("", intArrayOf(960, 70, 1050, 160), clickable = true, desc = "关闭"))
            Page.DIALOG -> return listOf(
                window(centerRoot(), pkg),
                window(UiNode("android.widget.FrameLayout", left = 90, top = 800, right = 990, bottom = 1600, children = listOf(
                    text("恭喜获得300金币", intArrayOf(200, 900, 880, 1000)),
                    text("开心收下", intArrayOf(240, 1400, 840, 1500), clickable = true),
                )), pkg, id = 2, layer = 1, b = intArrayOf(90, 800, 990, 1600)),
            ) + listOfNotNull(if (upgrade) upgradePopup(pkg) else null)
            Page.BLANK -> page(UiNode("android.webkit.WebView", right = W, bottom = H))
        }
        return listOf(window(root, pkg)) + listOfNotNull(if (upgrade) upgradePopup(pkg) else null)
    }

    private fun centerRoot() = page(text("日常任务", intArrayOf(40, 700, 400, 780)), row(820, "看广告赚金币", "去领取"))

    override fun onTap(label: String) {
        tick()
        when {
            label == "以后再说" -> upgrade = false
            label == "立即下载" -> error("不应点击“立即下载”")
            label == "去领取" && page == Page.CENTER -> {
                ads++
                if (breakOnAd != null && ads >= breakOnAd!!) page = Page.BLANK
                else { page = Page.AD; adStart = now() }
            }
            label == "关闭" && page == Page.DONE -> page = Page.DIALOG
            label == "开心收下" && page == Page.DIALOG -> page = Page.CENTER
            label == "赚钱" -> if (page == Page.FEED) page = Page.CENTER
            label == "跳过广告" -> error("不应点击广告的跳过按钮")
        }
    }

    override fun onBack() {
        if (fg != pkg) return // 应用商店里按返回没用
        if (page == Page.DIALOG) page = Page.CENTER
    }

    override fun onLaunch() {
        page = when {
            fg == STORE -> page // 从应用商店拉回：回到原来的页面（广告继续）
            stuckForever && page == Page.BLANK -> Page.BLANK
            else -> Page.FEED
        }
    }

    companion object {
        const val PKG = "com.ss.android.ugc.aweme.lite"
        const val RULE = "builtin.douyin_lite"
    }
}

/**
 * 脚本化运行（第 9 轮验收）：真实规则 `builtin.douyin_lite` + 假 App，虚拟时间。
 * "任务中心 → 广告 → 结束 → 奖励弹窗 → 任务中心"×3，中途插入随机弹窗；广告跳到应用商店；恢复阶梯 L1/L3/L4。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RewardFlowTest {
    private fun TestScope.rig(app: FakeRewardApp, preset: Int = 7, unknownMaxS: Int? = null) =
        RuleRig(MonotonicClock { testScheduler.currentTime }, app, listOf(FakeRewardApp.RULE, "builtin.any_video"), presetCounters = mapOf("${FakeRewardApp.RULE}|ad_reward" to preset), unknownMaxS = unknownMaxS)

    @Test fun `three ad rounds with random popups reach dailyMax and end the run`() = runTest {
        val app = FakeRewardApp().apply { page = FakeRewardApp.Page.FEED }
        val rig = rig(app)
        // 随机弹窗：每隔 7～17 秒（伪随机、固定种子）弹一次"发现新版本"
        val rnd = java.util.Random(42)
        val popups = launch { while (true) { delay(7_000L + rnd.nextInt(10_000)); app.upgrade = true } }
        launch { rig.runner.run(); popups.cancel() }
        advanceUntilIdle()

        assertEquals("今日计数 7 + 3 = 10", 10, rig.count(FakeRewardApp.RULE, "ad_reward"))
        assertEquals(RunState.Stopped, rig.hub.state.value)
        assertEquals(FakeRewardApp.RULE, rig.tasksDone?.id)
        assertTrue(rig.logs.any { it.startsWith("task reward_ads finished (ad_reward reached 10/10)") })
        // 点击序列（去掉随时插入的“以后再说”）：入口的“赚钱”，然后 3 轮 去领取 → 关闭 → 开心收下；
        // 第 3 轮关闭广告后计数到 10，预算用完立即结束（不再处理奖励弹窗）
        val taps = rig.taps()
        assertEquals(listOf("赚钱") + List(2) { listOf("去领取", "关闭", "开心收下") }.flatten() + listOf("去领取", "关闭"), taps.filter { it != "以后再说" })
        assertTrue("弹窗插入过且被关掉：$taps", taps.count { it == "以后再说" } >= 2)
        assertTrue("没有点过禁点/广告控件", taps.none { it in setOf("立即下载", "去完成", "跳过广告") })
        // 等待时长：读到倒计时后等"剩余 + 1～3 秒"
        val waits = rig.logs.filter { it.startsWith("waitCountdown ") && "-> wait" in it }
        assertEquals(3, waits.size)
        for (w in waits) {
            val secs = Regex("waitCountdown (\\d+)s").find(w)!!.groupValues[1].toInt()
            val ms = Regex("wait (\\d+)ms").find(w)!!.groupValues[1].toLong()
            assertTrue(w, secs in 13..15 && ms in (secs + 1) * 1000L..(secs + 3) * 1000L)
        }
        assertTrue("日志不含页面文字", rig.logs.none { "金币" in it || "去领取" in it })
    }

    @Test fun `the task is skipped when dailyMax was already reached today`() = runTest {
        val rig = rig(FakeRewardApp(), preset = 10)
        launch { rig.runner.run() }
        advanceUntilIdle()
        assertEquals(RunState.Stopped, rig.hub.state.value)
        assertTrue(rig.taps().isEmpty())
        assertTrue(rig.logs.any { it.startsWith("task reward_ads skipped") })
    }

    @Test fun `an ad that jumps to the app store is recovered within 30 seconds`() = runTest {
        val app = FakeRewardApp().apply { jumpOnAd = 1 }
        val rig = rig(app, preset = 8)
        var left = -1L
        var back = -1L
        launch {
            while (true) {
                delay(100)
                if (left < 0 && app.fg == FakeApp.STORE) left = testScheduler.currentTime
                if (left >= 0 && back < 0 && app.fg == app.pkg) back = testScheduler.currentTime
            }
        }.also { watcher -> launch { rig.runner.run(); watcher.cancel() } }
        advanceUntilIdle()
        assertTrue("跳到了应用商店", left > 0)
        assertTrue("30 秒内回到目标 App：${back - left} ms", back > 0 && back - left <= 30_000)
        val i = app.events.indexOf("jumped to store")
        assertEquals("L2：返回 2 次，再拉起", listOf("back", "back", "launch"), app.events.drop(i + 1).take(3))
        assertTrue(rig.logs.any { it.startsWith("recovery L2 back (foreign app)") })
        assertEquals("拉回后继续，完成剩余 2 次", 10, rig.count(FakeRewardApp.RULE, "ad_reward"))
        assertEquals(RunState.Stopped, rig.hub.state.value)
    }

    @Test fun `an unknown page climbs the ladder - L0 waits, L1 backs, L3 restart re-runs the entry`() = runTest {
        val app = FakeRewardApp().apply { breakOnAd = 1 }
        val rig = rig(app, preset = 9)
        launch {
            // 重启后页面恢复正常
            while (true) { delay(200); if (app.events.lastOrNull() == "launch" && app.events.count { it == "home" } == 1) { app.breakOnAd = null } }
        }.also { w -> launch { rig.runner.run(); w.cancel() } }
        advanceUntilIdle()
        val rec = rig.logs.filter { it.startsWith("recovery ") }
        // 先是 tap.expect 落空（10 s 内没进广告、重试时按钮已不在）→ L1；之后认不出页面 → 一半时长后 L1 ×2 → 满时长 L3
        assertEquals(
            listOf("recovery L1 back (no effect)", "recovery L1 back (unknown scene)", "recovery L1 back (unknown scene)", "recovery L3 restart (unknown scene)"),
            rec.take(4),
        )
        val h = app.events.indexOf("home")
        assertEquals("L3：回桌面 → 拉起 → 重新执行入口（点“赚钱”）", listOf("home", "launch", "launch", "tap 赚钱"), app.events.drop(h).take(4))
        assertTrue(rig.logs.any { it == "task reward_ads re-enter after restart" })
        assertEquals("恢复后完成这一次", 10, rig.count(FakeRewardApp.RULE, "ad_reward"))
    }

    @Test fun `three restarts within 10 minutes give up the task and pause as rule stale`() = runTest {
        val app = FakeRewardApp().apply { breakOnAd = 1; stuckForever = true }
        val rig = rig(app, preset = 0)
        launch { rig.runner.run() }
        advanceUntilIdle()
        assertEquals(2, app.events.count { it == "home" })
        assertTrue(rig.logs.any { it.startsWith("recovery L4 give up: rule ${FakeRewardApp.RULE} task reward_ads may be stale") })
        assertNotNull(rig.stale)
        assertEquals("没有下一个任务：交给用户", RunState.AutoPaused(AutoPauseReason.RULE_STALE), rig.hub.state.value)
        assertTrue("10 分钟内：${testScheduler.currentTime}", testScheduler.currentTime < 10 * 60_000)
        rig.hub.dispatch(RunEvent.Stop)
    }

    @Test fun `a landscape ad is recognised only by the scenes that allow landscape`() = runTest {
        val app = object : FakeApp(FakeRewardApp.PKG) {
            var t = 0
            override val landscape get() = true
            override val activity get() = "com.ss.android.excitingvideo.ExcitingVideoActivity"
            override fun windows() = listOf(window(page(UiNode("android.view.View", right = H, bottom = W), w = H, h = W), pkg, b = intArrayOf(0, 0, H, W)))
            override fun onTap(label: String) {}
        }
        val rig = RuleRig(MonotonicClock { testScheduler.currentTime }, app, listOf(FakeRewardApp.RULE))
        launch { rig.runner.run() }
        launch { delay(40_000); rig.hub.dispatch(RunEvent.Stop) }
        advanceUntilIdle()
        assertTrue(rig.logs.any { it.startsWith("tick rule=${FakeRewardApp.RULE} scene=ad_playing") })
        assertTrue("没有倒计时文字：退化为等到离开场景", rig.logs.any { it.startsWith("waitCountdown: no countdown text") })
        assertTrue("广告页不做全局弹窗/×处理", app.events.none { it.startsWith("tap") })
    }
}
