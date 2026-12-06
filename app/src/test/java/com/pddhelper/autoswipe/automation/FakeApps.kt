package com.pddhelper.autoswipe.automation

import com.pddhelper.autoswipe.automation.action.ActionExecutor
import com.pddhelper.autoswipe.automation.action.Actuator
import com.pddhelper.autoswipe.automation.action.Clicker
import com.pddhelper.autoswipe.automation.action.SwipeFeed
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotProvider
import com.pddhelper.autoswipe.automation.perception.UiNode
import com.pddhelper.autoswipe.automation.perception.UiWindow
import com.pddhelper.autoswipe.automation.popup.PopupHandler
import com.pddhelper.autoswipe.automation.popup.PopupSampleSink
import com.pddhelper.autoswipe.automation.runner.AppRunner
import com.pddhelper.autoswipe.automation.runner.CounterStore
import com.pddhelper.autoswipe.automation.runner.DailyCounters
import com.pddhelper.autoswipe.automation.runner.RunBudget
import com.pddhelper.autoswipe.automation.safety.ApprovedTap
import com.pddhelper.autoswipe.automation.safety.ClickSafety
import com.pddhelper.autoswipe.engine.gesture.DoubleRange
import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParams
import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
import com.pddhelper.autoswipe.engine.scheduler.SwipeKind
import com.pddhelper.autoswipe.guard.GuardConfig
import com.pddhelper.autoswipe.guard.GuardEvaluator
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleSet
import com.pddhelper.autoswipe.rules.RuleTask
import com.pddhelper.autoswipe.rules.SwipeDir
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.LocalDate

/**
 * 脚本化的"假 App"（第 9 轮测试）：有自己的页面状态，按被点的控件文字/返回键/滑动切换页面，并随虚拟时间推进
 * （广告倒计时）。引擎只通过快照与执行器和它交互，与真机路径相同：快照 → 规则 → Clicker → ClickSafety → 执行器。
 */
abstract class FakeApp(val pkg: String) {
    var fg: String? = pkg
    var now: () -> Long = { 0L }

    /** 所有外部操作（tap 文字 / back / home / launch / swipe），按发生顺序。 */
    val events = mutableListOf<String>()

    /** 当前页面的窗口（只在前台是本 App 时调用）。 */
    abstract fun windows(): List<UiWindow>
    open val activity: String? get() = null
    open val landscape: Boolean get() = false

    abstract fun onTap(label: String)
    open fun onBack() {}
    open fun onSwipe(dir: SwipeDir) {}
    /** 拉起（调用时 [fg] 还是拉起前的前台）。 */
    open fun onLaunch() {}

    /** 别的 App 在前台时的页面（应用商店等）。 */
    open fun foreignWindows(pkg: String): List<UiWindow> =
        listOf(UiWindow(1, UiWindow.TYPE_APPLICATION, 0, pkg, true, 0, 0, W, H, UiNode("android.widget.FrameLayout", right = W, bottom = H, text = "应用详情")))

    fun snapshot(): ScreenSnapshot {
        val f = fg
        return when (f) {
            pkg -> {
                val (w, h) = if (landscape) H to W else W to H
                ScreenSnapshot.of(f, windows().map { paths(it) }, activity, w, h)
            }
            EngineTestKit.HOME -> ScreenSnapshot.of(f, emptyList(), screenWidth = W, screenHeight = H, foregroundIsHome = true)
            null -> ScreenSnapshot(null)
            else -> ScreenSnapshot.of(f, foreignWindows(f), screenWidth = W, screenHeight = H)
        }
    }

    /** 被点的控件：按窗口 id + 节点路径找回，取它（或子树里第一个）文字/描述。 */
    fun tapped(t: ApprovedTap) {
        val snap = snapshot()
        val win = snap.windows().windows.firstOrNull { it.id == t.windowId }
        val node = win?.root?.walk()?.firstOrNull { it.path == t.nodePath }
        val label = node?.walk()?.mapNotNull { it.text ?: it.desc }?.firstOrNull() ?: "?"
        events += "tap $label"
        onTap(label)
    }

    private fun paths(w: UiWindow): UiWindow = w.copy(root = w.root?.let { UiKit.withPaths(it) })

    companion object {
        const val W = 1080
        const val H = 2400
        const val STORE = "com.android.vending"

        fun text(t: String, b: IntArray, clickable: Boolean = false, desc: String? = null) =
            UiNode("android.widget.TextView", text = t.takeIf { it.isNotEmpty() }, desc = desc, left = b[0], top = b[1], right = b[2], bottom = b[3], clickable = clickable)

        fun row(y: Int, label: String, button: String) = UiNode(
            "android.widget.LinearLayout", left = 0, top = y, right = W, bottom = y + 110,
            children = listOf(text(label, intArrayOf(40, y + 20, 640, y + 90)), text(button, intArrayOf(820, y + 20, 1040, y + 90), clickable = true)),
        )

        fun page(vararg kids: UiNode, w: Int = W, h: Int = H) = UiNode("android.widget.FrameLayout", right = w, bottom = h, children = kids.toList())

        fun window(root: UiNode, pkg: String, id: Int = 1, layer: Int = 0, b: IntArray = intArrayOf(0, 0, W, H)) =
            UiWindow(id, UiWindow.TYPE_APPLICATION, layer, pkg, layer == 0, b[0], b[1], b[2], b[3], root)

        /** "发现新版本"弹窗（独立窗口，盖在页面上）。 */
        fun upgradePopup(pkg: String) = window(
            UiNode("android.widget.FrameLayout", left = 90, top = 800, right = 990, bottom = 1600, children = listOf(
                text("发现新版本", intArrayOf(140, 840, 940, 920)),
                text("立即下载", intArrayOf(560, 1450, 940, 1550), clickable = true),
                text("以后再说", intArrayOf(140, 1450, 520, 1550), clickable = true),
            )),
            pkg, id = 9, layer = 1, b = intArrayOf(90, 800, 990, 1600),
        )
    }
}

/** 运行一条真实规则的引擎（与 SchedulerController 相同的组装方式）。 */
class RuleRig(
    clock: MonotonicClock,
    val app: FakeApp,
    ruleIds: List<String>,
    today: LocalDate = LocalDate.of(2026, 12, 6),
    presetCounters: Map<String, Int> = emptyMap(),
    unknownMaxS: Int? = null,
    /** 第 10 轮：不在内置规则里的规则（示教生成的草稿等），排在内置规则前面。 */
    extraRules: List<Rule> = emptyList(),
) {
    val hub = FakeHub()
    val logs = mutableListOf<String>()
    val log = SchedulerLog { logs += it }
    var tasksDone: Rule? = null
    var stale: Pair<Rule, RuleTask>? = null
    var issue: String? = null
    val store = CounterStore.Memory(presetCounters.mapKeys { "$today|${it.key}" })
    val counters = DailyCounters(store) { today }
    val actuator = object : Actuator {
        override suspend fun swipe(kind: SwipeKind): GestureResult? { app.events += "feed"; return GestureResult.COMPLETED }
        override suspend fun back(): Boolean { app.events += "back"; app.onBack(); return true }
        override suspend fun home(): Boolean { app.events += "home"; app.fg = EngineTestKit.HOME; return true }
        override suspend fun launch(packages: List<String>): Boolean { app.events += "launch"; app.onLaunch(); app.fg = app.pkg; return true }
        override suspend fun tap(t: ApprovedTap): Boolean { app.tapped(t); return true }
        override suspend fun swipeDir(dir: SwipeDir, distancePct: Double): Boolean { app.events += "swipe ${dir.name.lowercase()}"; app.onSwipe(dir); return true }
    }
    private val all = EngineTestKit.builtinRules()
    val rules = RuleSet(
        extraRules + ruleIds.map { id -> all.byId(id)!!.let { r -> unknownMaxS?.let { r.copy(recovery = r.recovery.copy(unknownSceneMaxS = it)) } ?: r } },
        globalPopups = all.globalPopups,
    )
    private val endless = SchedulerParams(sessionMin = DoubleRange(1e6, 1e6), totalLimitMin = 1e8, longDwellProb = 0.0, revisitProb = 0.0, shortSwipeProb = 0.0)
    val stats = MutableStateFlow(SchedulerStats())
    private val random = RandomSource.withSeed(11)
    val feed = SwipeFeed(endless, random, actuator, hub.state, hub::dispatch, stats, log)
    val budget = RunBudget({ feed.params }, random, clock, hub.state, hub::dispatch, stats, log)
    val clicker = Clicker(actuator, ClickSafety(clock), hub.state, hub::dispatch, log) { issue = it }
    val runner = AppRunner(
        rules = rules,
        snapshots = SnapshotProvider { app.snapshot() },
        eligibleForWildcard = { GuardEvaluator.isVideoApp(it.foregroundPackage, it.foregroundIsHome, GuardConfig()) },
        env = { EngineTestKit.env(it) },
        executor = ActionExecutor({ feed }, actuator, RandomSource.withSeed(5), hub.state, hub::dispatch, log, clicker),
        budget = budget,
        tickRandom = RandomSource.withSeed(7),
        clock = clock,
        popups = PopupHandler(rules.globalPopups, clicker, actuator, PopupSampleSink.NONE, hub.state, hub::dispatch, log),
        log = log,
        counters = counters,
        state = hub.state,
        dispatch = hub::dispatch,
        onTasksDone = { tasksDone = it },
        onStale = { r, t -> stale = r to t },
    )

    init { app.now = { clock.nowMs() } }

    fun count(rule: String, name: String) = counters.get(rule, name)

    /** 只看点击（"tap 文字"），去掉其余事件。 */
    fun taps(): List<String> = app.events.filter { it.startsWith("tap ") }.map { it.removePrefix("tap ") }
}
