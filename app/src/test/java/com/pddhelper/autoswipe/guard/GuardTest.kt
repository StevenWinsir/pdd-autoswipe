package com.pddhelper.autoswipe.guard

import com.pddhelper.autoswipe.engine.gesture.DoubleRange
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.StateMachine
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardTest {
    private val pdd = "com.xunmeng.pinduoduo"
    private val config = GuardConfig(interventionHoldS = DoubleRange(8.0, 15.0), tickMs = 800)
    private val video = PageClassification(PageKind.VIDEO, 5, emptyList())

    private fun snap(
        screenOn: Boolean = true, locked: Boolean = false, landscape: Boolean = false,
        pkg: String? = pdd, page: PageClassification? = video,
    ) = GuardSnapshot(screenOn, locked, landscape, pkg, page)

    private class Rig(val config: GuardConfig) {
        var now = 0L
        var snapshot = GuardSnapshot(true, false, false, "com.xunmeng.pinduoduo", PageClassification(PageKind.VIDEO, 5, emptyList()))
        val alerts = mutableListOf<AutoPauseReason>()
        val state = MutableStateFlow<RunState>(RunState.Idle)
        fun dispatch(e: RunEvent): Boolean {
            val next = StateMachine.reduce(state.value, e) ?: return false
            state.value = next
            return true
        }
        val guard = GuardController(
            config, { snapshot }, MonotonicClock { now }, RandomSource.withSeed(7), state, ::dispatch,
            GuardAlert { alerts += it },
        )
        init { dispatch(RunEvent.Start) }
        /** 推进 [ms] 并按 tickMs 逐次检查。 */
        fun advance(ms: Long) {
            val end = now + ms
            while (now < end) { now += config.tickMs; guard.tick() }
        }
    }

    // ---------- 纯裁决 ----------
    @Test fun `evaluator priority and reasons`() {
        fun v(s: GuardSnapshot) = GuardEvaluator.evaluate(s, config)
        assertEquals(GuardVerdict.Ok, v(snap()))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.SCREEN_OFF), v(snap(screenOn = false, pkg = null)))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.SCREEN_OFF), v(snap(locked = true)))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.LEFT_APP), v(snap(pkg = "com.miui.home")))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.LEFT_APP), v(snap(pkg = "com.pddhelper.autoswipe")))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.LEFT_APP), v(snap(pkg = null)))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.LANDSCAPE), v(snap(landscape = true)))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.NOT_VIDEO_PAGE), v(snap(page = null)))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.LIVE_ROOM), v(snap(page = PageClassification(PageKind.LIVE, 0, emptyList()))))
    }

    @Test fun `any video app is allowed without page classification`() {
        fun v(s: GuardSnapshot) = GuardEvaluator.evaluate(s, config)
        for (pkg in listOf("com.ss.android.ugc.aweme", "com.smile.gifmaker", "tv.danmaku.bili", "com.xingin.xhs", "com.tencent.mm")) {
            // 其他 App：没有页面识别结果（page = null）也照常上滑
            assertEquals(pkg, GuardVerdict.Ok, v(snap(pkg = pkg, page = null)))
            assertEquals(pkg, GuardVerdict.Ok, v(snap(pkg = pkg, page = null).copy(ignorePageType = true)))
            assertEquals(pkg, GuardVerdict.Pause(AutoPauseReason.LANDSCAPE), v(snap(pkg = pkg, page = null, landscape = true)))
            assertEquals(pkg, GuardVerdict.Pause(AutoPauseReason.SCREEN_OFF), v(snap(pkg = pkg, page = null, screenOn = false)))
        }
    }

    @Test fun `home launcher system ui and own app count as left`() {
        fun v(s: GuardSnapshot) = GuardEvaluator.evaluate(s, config)
        for (pkg in listOf("com.miui.home", "com.android.systemui", "com.pddhelper.autoswipe", "com.google.android.apps.nexuslauncher")) {
            assertEquals(pkg, GuardVerdict.Pause(AutoPauseReason.LEFT_APP), v(snap(pkg = pkg, page = null)))
        }
        // 设备上解析出的默认桌面（不在内置名单里）
        assertEquals(GuardVerdict.Pause(AutoPauseReason.LEFT_APP), v(snap(pkg = "com.some.launcher", page = null).copy(foregroundIsHome = true)))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.LEFT_APP), v(snap(pkg = null, page = null)))
    }

    @Test fun `only page reasons alert`() {
        assertTrue(GuardEvaluator.needsAlert(AutoPauseReason.DIALOG))
        assertFalse(GuardEvaluator.needsAlert(AutoPauseReason.LEFT_APP))
        assertFalse(GuardEvaluator.needsAlert(AutoPauseReason.SCREEN_OFF))
    }

    @Test fun `intervention filter ignores own gestures`() {
        val t = InterventionFilter.EventKind.TOUCH_START
        val s = InterventionFilter.EventKind.SCROLL
        assertFalse(InterventionFilter.isUserEvent(t, true, null, config))
        assertFalse(InterventionFilter.isUserEvent(s, true, 99_999, config))
        assertFalse(InterventionFilter.isUserEvent(t, false, 300, config))
        assertTrue(InterventionFilter.isUserEvent(t, false, 700, config))
        assertFalse(InterventionFilter.isUserEvent(s, false, 1500, config))
        assertTrue(InterventionFilter.isUserEvent(s, false, 2500, config))
        assertTrue(InterventionFilter.isUserEvent(s, false, null, config))
    }

    // ---------- 控制器 ----------
    @Test fun `leaving app pauses, returning resumes within 3 seconds`() {
        val r = Rig(config)
        r.advance(1600); assertEquals(RunState.Running, r.state.value)
        r.snapshot = snap(pkg = "com.android.launcher")
        r.advance(800)
        assertEquals(RunState.AutoPaused(AutoPauseReason.LEFT_APP), r.state.value)
        r.snapshot = snap()
        val back = r.now
        r.advance(2400)
        assertEquals(RunState.Running, r.state.value)
        assertTrue(r.now - back <= 3000)
    }

    @Test fun `no resume while still away - repeated switching to other apps`() {
        val r = Rig(config)
        repeat(5) { app ->
            r.snapshot = snap(pkg = listOf("com.miui.home", "com.android.launcher3", "com.pddhelper.autoswipe", "com.android.systemui", "com.miui.home")[app])
            r.advance(4000)
            assertEquals(RunState.AutoPaused(AutoPauseReason.LEFT_APP), r.state.value)
        }
    }

    @Test fun `manual pause survives leaving and returning`() {
        val r = Rig(config)
        r.dispatch(RunEvent.ManualPause)
        r.snapshot = snap(pkg = "com.android.launcher"); r.advance(4000)
        r.snapshot = snap(); r.advance(10_000)
        assertEquals(RunState.ManualPaused, r.state.value)
    }

    @Test fun `non video pages pause with reason and alert once, return resumes`() {
        val r = Rig(config)
        for (k in listOf(PageKind.LIVE, PageKind.PRODUCT, PageKind.SEARCH, PageKind.DIALOG, PageKind.PAYMENT)) {
            r.alerts.clear()
            r.snapshot = snap(page = PageClassification(k, 0, emptyList()))
            r.advance(3200)
            assertEquals(RunState.AutoPaused(k.pauseReason!!), r.state.value)
            assertEquals(listOf(k.pauseReason), r.alerts)
            r.snapshot = snap(); r.advance(2400)
            assertEquals(RunState.Running, r.state.value)
        }
    }

    @Test fun `user touch pauses 8 to 15 seconds then resumes`() {
        repeat(20) { seed ->
            val r = Rig(config)
            r.advance(800)
            r.guard.onUserIntervention()
            assertEquals(RunState.AutoPaused(AutoPauseReason.USER_TOUCH), r.state.value)
            val t0 = r.now
            var resumedAt = -1L
            while (r.now - t0 < 30_000 && resumedAt < 0) { r.advance(800); if (r.state.value == RunState.Running) resumedAt = r.now - t0 }
            assertTrue("seed $seed resumed at $resumedAt", resumedAt in 8_000..17_000)
        }
    }

    @Test fun `repeated user activity extends the hold`() {
        val r = Rig(config)
        r.guard.onUserIntervention()
        repeat(4) { r.advance(6000); r.guard.onUserIntervention() }
        assertEquals(RunState.AutoPaused(AutoPauseReason.USER_TOUCH), r.state.value)
        r.advance(20_000)
        assertEquals(RunState.Running, r.state.value)
    }

    @Test fun `user touch is ignored when not running`() {
        val r = Rig(config)
        r.dispatch(RunEvent.ManualPause)
        r.guard.onUserIntervention()
        assertEquals(RunState.ManualPaused, r.state.value)
    }

    @Test fun `gesture cancelled gets the same 8 to 15 second hold`() {
        val r = Rig(config)
        r.dispatch(RunEvent.AutoPause(AutoPauseReason.GESTURE_CANCELLED))
        r.advance(6400)
        assertEquals(RunState.AutoPaused(AutoPauseReason.GESTURE_CANCELLED), r.state.value)
        r.advance(11_200)
        assertEquals(RunState.Running, r.state.value)
    }

    @Test fun `gesture unavailable is never auto resumed`() {
        val r = Rig(config)
        r.dispatch(RunEvent.AutoPause(AutoPauseReason.GESTURE_UNAVAILABLE))
        r.advance(30_000)
        assertEquals(RunState.AutoPaused(AutoPauseReason.GESTURE_UNAVAILABLE), r.state.value)
        r.snapshot = snap(pkg = "com.miui.home"); r.advance(2400) // 也不改写原因
        assertEquals(RunState.AutoPaused(AutoPauseReason.GESTURE_UNAVAILABLE), r.state.value)
    }

    @Test fun `safety blocked and click rate pauses are sticky like gesture unavailable`() {
        for (reason in listOf(AutoPauseReason.SAFETY_BLOCKED, AutoPauseReason.CLICK_RATE)) {
            val r = Rig(config)
            r.dispatch(RunEvent.AutoPause(reason))
            r.advance(30_000) // 条件一直满足也不自动恢复
            assertEquals(RunState.AutoPaused(reason), r.state.value)
            r.snapshot = snap(pkg = "com.miui.home"); r.advance(2400) // 也不被“离开”覆盖
            assertEquals(RunState.AutoPaused(reason), r.state.value)
            assertEquals(true, reason.sticky && reason.showsDetail)
        }
    }

    @Test fun `screen off pauses - resume needs unlocked plus video page`() {
        val r = Rig(config)
        r.snapshot = snap(screenOn = false, pkg = null); r.advance(1600)
        assertEquals(RunState.AutoPaused(AutoPauseReason.SCREEN_OFF), r.state.value)
        r.snapshot = snap(locked = true, pkg = "com.android.systemui"); r.advance(4000) // 亮屏但未解锁
        assertEquals(r.state.value is RunState.AutoPaused, true)
        r.snapshot = snap(pkg = "com.android.launcher"); r.advance(4000) // 解锁到桌面
        assertEquals(RunState.AutoPaused(AutoPauseReason.LEFT_APP), r.state.value)
        r.snapshot = snap(); r.advance(2400)
        assertEquals(RunState.Running, r.state.value)
    }

    @Test fun `a flapping condition does not resume (needs consecutive ok ticks)`() {
        val r = Rig(config)
        r.snapshot = snap(pkg = "com.miui.home"); r.advance(1600)
        repeat(6) {
            r.snapshot = snap(); r.advance(800)
            r.snapshot = snap(pkg = "com.miui.home"); r.advance(800)
        }
        assertEquals(RunState.AutoPaused(AutoPauseReason.LEFT_APP), r.state.value)
    }

    @Test fun `pre-swipe check blocks and pauses at once`() {
        val r = Rig(config)
        assertTrue(r.guard.preSwipeCheck())
        r.snapshot = snap(pkg = "com.miui.home")
        assertFalse(r.guard.preSwipeCheck())
        assertEquals(RunState.AutoPaused(AutoPauseReason.LEFT_APP), r.state.value)
    }

    @Test fun `pre-swipe check is blocked during hold even if page looks fine`() {
        val r = Rig(config)
        r.guard.onUserIntervention()
        assertFalse(r.guard.preSwipeCheck())
    }

    @Test fun `uncertain snapshot never yields ok`() {
        val r = Rig(config)
        r.snapshot = snap(pkg = null, page = null)
        assertFalse(r.guard.preSwipeCheck())
        r.snapshot = snap(page = null)
        assertFalse(r.guard.preSwipeCheck())
    }

    @Test fun `guard never touches resting or manual states`() {
        val r = Rig(config)
        r.dispatch(RunEvent.RestStarted)
        r.snapshot = snap(pkg = "com.miui.home"); r.advance(5000)
        assertEquals(RunState.Resting, r.state.value)
        assertNull(StateMachine.reduce(RunState.ManualPaused, RunEvent.AutoResume))
    }

    @Test fun `gate inside hold period really pauses instead of silently refusing`() {
        val r = Rig(config)
        r.guard.onUserIntervention()                 // 运行中 → 自动暂停(用户操作)，进入介入暂停期
        assertEquals(RunState.AutoPaused(AutoPauseReason.USER_TOUCH), r.state.value)
        r.dispatch(RunEvent.ManualPause)
        r.dispatch(RunEvent.ManualResume)            // 用户在暂停期内手动点了"继续"
        assertEquals(RunState.Running, r.state.value)
        // 之前：返回 false 但状态仍是"运行中" → 调度器把它记成"无法执行手势"（且不会自动恢复）
        assertFalse(r.guard.preSwipeCheck())
        assertEquals(RunState.AutoPaused(AutoPauseReason.USER_TOUCH), r.state.value)
    }

    @Test fun `ignore page type never pauses for any page kind`() {
        // 关闭时：各类页面照旧暂停
        for ((kind, reason) in listOf(
            PageKind.UNKNOWN to AutoPauseReason.NOT_VIDEO_PAGE, PageKind.LIVE to AutoPauseReason.LIVE_ROOM,
            PageKind.PRODUCT to AutoPauseReason.PRODUCT_PAGE, PageKind.SEARCH to AutoPauseReason.SEARCH_PAGE,
            PageKind.PAYMENT to AutoPauseReason.PAYMENT_PAGE, PageKind.DIALOG to AutoPauseReason.DIALOG,
        )) {
            val s = snap(page = PageClassification(kind, 0, emptyList()))
            assertEquals("$kind", GuardVerdict.Pause(reason), GuardEvaluator.evaluate(s, config))
            // 开启“忽略页面类型”：一律放行
            assertEquals("$kind", GuardVerdict.Ok, GuardEvaluator.evaluate(s.copy(ignorePageType = true), config))
        }
        assertEquals(GuardVerdict.Ok, GuardEvaluator.evaluate(snap(page = null).copy(ignorePageType = true), config))
    }

    @Test fun `ignore page type still pauses when not in the app or screen state is wrong`() {
        fun v(s: GuardSnapshot) = GuardEvaluator.evaluate(s.copy(ignorePageType = true), config)
        assertEquals(GuardVerdict.Pause(AutoPauseReason.LEFT_APP), v(snap(pkg = "com.miui.home")))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.LEFT_APP), v(snap(pkg = null)))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.LANDSCAPE), v(snap(landscape = true)))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.SCREEN_OFF), v(snap(screenOn = false)))
        assertEquals(GuardVerdict.Pause(AutoPauseReason.SCREEN_OFF), v(snap(locked = true)))
    }

    @Test fun `live room pause resumes by itself once page type is ignored`() {
        val r = Rig(config)
        r.snapshot = snap(page = PageClassification(PageKind.LIVE, 0, emptyList()))
        r.advance(800)
        assertEquals(RunState.AutoPaused(AutoPauseReason.LIVE_ROOM), r.state.value)
        r.snapshot = r.snapshot.copy(ignorePageType = true)   // 用户中途打开“忽略页面类型”
        r.advance(2400)
        assertEquals(RunState.Running, r.state.value)
    }

    @Test fun `unknown page must persist for several ticks before pausing`() {
        val r = Rig(config)
        r.snapshot = snap(page = PageClassification(PageKind.UNKNOWN, 0, emptyList()))
        r.advance(800); r.advance(800)               // 只连续 2 次认不出：翻页动画/加载瞬间，不暂停
        assertEquals(RunState.Running, r.state.value)
        r.snapshot = snap()                           // 认出来了：计数清零
        r.advance(800)
        r.snapshot = snap(page = PageClassification(PageKind.UNKNOWN, 0, emptyList()))
        r.advance(800); r.advance(800)
        assertEquals(RunState.Running, r.state.value)
        r.advance(800)                                // 连续第 3 次
        assertEquals(RunState.AutoPaused(AutoPauseReason.NOT_VIDEO_PAGE), r.state.value)
    }

    @Test fun `other pause reasons are still immediate`() {
        val r = Rig(config)
        r.snapshot = snap(pkg = "com.miui.home")
        r.advance(800)
        assertEquals(RunState.AutoPaused(AutoPauseReason.LEFT_APP), r.state.value)
    }
}
