package com.pddhelper.autoswipe.automation

import com.pddhelper.autoswipe.automation.FakeApp.Companion.page
import com.pddhelper.autoswipe.automation.FakeApp.Companion.row
import com.pddhelper.autoswipe.automation.FakeApp.Companion.text
import com.pddhelper.autoswipe.automation.FakeApp.Companion.window
import com.pddhelper.autoswipe.automation.perception.UiNode
import com.pddhelper.autoswipe.automation.perception.UiWindow
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.rules.SwipeDir
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 假的"快手极速版"任务中心：签到 + 浏览类任务（上滑 3 次后完成）。 */
class FakeTaskApp(var browseLeft: Int = 3) : FakeApp(PKG) {
    enum class Page { CENTER, SIGN_DIALOG, BROWSE }

    var page = Page.CENTER
    var signed = false
    private var swipes = 0

    override fun windows(): List<UiWindow> = when (page) {
        Page.CENTER -> listOf(window(center(), pkg))
        Page.SIGN_DIALOG -> listOf(
            window(center(), pkg),
            window(UiNode("android.widget.FrameLayout", left = 90, top = 700, right = 990, bottom = 1700, children = listOf(
                text("签到成功", intArrayOf(300, 800, 780, 880)),
                text("好的", intArrayOf(240, 1500, 840, 1600), clickable = true),
            )), pkg, id = 2, layer = 1, b = intArrayOf(90, 700, 990, 1700)),
        )
        Page.BROWSE -> listOf(window(page(
            UiNode("androidx.recyclerview.widget.RecyclerView", top = 200, right = W, bottom = H, scrollable = true),
            text(if (swipes >= 3) "任务完成" else "浏览${30 - swipes * 10}秒可得金币", intArrayOf(600, 120, 1040, 190)),
        ), pkg))
    }

    private fun center(): UiNode {
        val kids = mutableListOf(
            UiNode("android.widget.LinearLayout", top = 280, right = W, bottom = 400, children = listOf(
                text("已连续签到2天", intArrayOf(40, 300, 600, 370)),
                text(if (signed) "明日签到" else "立即签到", intArrayOf(700, 300, 1040, 380), clickable = true),
            )),
            text("日常任务", intArrayOf(40, 700, 400, 780)),
        )
        if (browseLeft > 0) kids += row(820, "浏览精选内容30秒", "去浏览")
        kids += row(960, "下载App领金币", "去完成")
        return page(*kids.toTypedArray())
    }

    override fun onTap(label: String) {
        when {
            label == "立即签到" && !signed -> { signed = true; page = Page.SIGN_DIALOG }
            label == "好的" && page == Page.SIGN_DIALOG -> page = Page.CENTER
            label == "去浏览" && page == Page.CENTER -> { page = Page.BROWSE; swipes = 0 }
            label == "去完成" -> error("不应点击“下载App领金币”的按钮")
        }
    }

    override fun onSwipe(dir: SwipeDir) { if (page == Page.BROWSE && dir == SwipeDir.UP) swipes++ }

    override fun onBack() {
        when (page) {
            Page.BROWSE -> { if (swipes >= 3) browseLeft--; page = Page.CENTER }
            Page.SIGN_DIALOG -> page = Page.CENTER
            Page.CENTER -> Unit
        }
    }

    companion object {
        const val PKG = "com.kuaishou.nebula"
        const val RULE = "builtin.kuaishou_lite"
    }
}

/** 脚本化运行（第 9 轮验收）：真实规则 `builtin.kuaishou_lite`——签到，然后完成浏览类任务直到今日上限，任务依次执行。 */
@OptIn(ExperimentalCoroutinesApi::class)
class TaskCenterFlowTest {
    private fun TestScope.rig(app: FakeTaskApp, preset: Map<String, Int> = emptyMap()) =
        RuleRig(MonotonicClock { testScheduler.currentTime }, app, listOf(FakeTaskApp.RULE), presetCounters = preset.mapKeys { "${FakeTaskApp.RULE}|${it.key}" })

    @Test fun `sign in, then browse tasks until dailyMax, tasks run in order`() = runTest {
        val app = FakeTaskApp()
        val rig = rig(app, mapOf("browse_task" to 1))
        launch { rig.runner.run() }
        advanceUntilIdle()
        assertEquals(1, rig.count(FakeTaskApp.RULE, "sign_in"))
        assertEquals("今日 1 + 2 = 3", 3, rig.count(FakeTaskApp.RULE, "browse_task"))
        assertEquals(listOf("立即签到", "好的", "去浏览", "去浏览"), rig.taps())
        assertEquals("每个浏览任务上滑 3 次", 6, app.events.count { it == "swipe up" })
        assertEquals(RunState.Stopped, rig.hub.state.value)
        val order = rig.logs.filter { it.startsWith("task ") && ("start" in it || "finished" in it) }
        assertEquals(
            listOf("task sign_in start limit=180s", "task sign_in finished (finishTask)", "task browse start", "task browse finished (browse_task reached 3/3)"),
            order.map { it.replace(Regex("task browse start limit=\\d+s"), "task browse start") },
        )
    }

    @Test fun `already signed today skips sign in, and an empty task list ends the browse task`() = runTest {
        val app = FakeTaskApp(browseLeft = 1).apply { signed = true }
        val rig = rig(app)
        launch { rig.runner.run() }
        advanceUntilIdle()
        assertEquals(0, rig.count(FakeTaskApp.RULE, "sign_in"))
        assertEquals(1, rig.count(FakeTaskApp.RULE, "browse_task"))
        assertEquals(listOf("去浏览"), rig.taps())
        assertTrue(rig.logs.any { it == "task browse finished (finishTask)" })
        assertEquals(RunState.Stopped, rig.hub.state.value)
    }
}
