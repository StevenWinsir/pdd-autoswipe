package com.pddhelper.autoswipe.automation.plan

import com.pddhelper.autoswipe.automation.EngineTestKit
import com.pddhelper.autoswipe.automation.FakeApp
import com.pddhelper.autoswipe.automation.FakeHub
import com.pddhelper.autoswipe.automation.action.ActionExecutor
import com.pddhelper.autoswipe.automation.action.Actuator
import com.pddhelper.autoswipe.automation.action.Clicker
import com.pddhelper.autoswipe.automation.action.SwipeFeed
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotProvider
import com.pddhelper.autoswipe.automation.popup.PopupHandler
import com.pddhelper.autoswipe.automation.popup.PopupSampleSink
import com.pddhelper.autoswipe.automation.runner.AppRunner
import com.pddhelper.autoswipe.automation.runner.CounterStore
import com.pddhelper.autoswipe.automation.runner.DailyCounters
import com.pddhelper.autoswipe.automation.runner.RunBudget
import com.pddhelper.autoswipe.automation.runner.RunContext
import com.pddhelper.autoswipe.automation.runner.RunObserver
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
import com.pddhelper.autoswipe.stats.AppStatsTracker
import com.pddhelper.autoswipe.stats.DailyMetrics
import com.pddhelper.autoswipe.stats.HealthRecorder
import kotlinx.coroutines.flow.MutableStateFlow
import java.time.LocalDate

/**
 * 假手机（第 11 轮测试）：装了多个 [FakeApp]，前台在它们与桌面/应用商店之间切换。同时是引擎的执行器和编排器的设备。
 * 点击/返回/滑动交给"拥有前台"的那个 App（跳到应用商店后仍是它，与真机上"广告跳转后按返回"一致）。
 */
class FakeDevice(val apps: List<FakeApp>) : Actuator, PlanDevice {
    /** 设备级事件：`launch <包名>` / `home` / `feed <包名>` / `back`。 */
    val events = mutableListOf<String>()
    private var cur: String? = EngineTestKit.HOME
    private var owner: FakeApp? = null

    var fg: String?
        get() {
            val o = owner
            if (o != null && cur == o.pkg && o.fg != cur) cur = o.fg // App 自己跳走了（广告 → 应用商店）
            return cur
        }
        set(v) {
            cur = v
            apps.forEach { it.fg = v }
        }

    init { fg = EngineTestKit.HOME }

    fun snapshot(): ScreenSnapshot {
        val f = fg
        apps.forEach { it.fg = f }
        return (apps.firstOrNull { it.pkg == f } ?: owner ?: apps.first()).snapshot()
    }

    override suspend fun swipe(kind: SwipeKind): GestureResult? { events += "feed $fg"; owner?.events?.add("feed"); return GestureResult.COMPLETED }
    override suspend fun back(): Boolean { events += "back"; owner?.let { it.events += "back"; it.fg = fg; it.onBack() }; return true }
    override suspend fun home(): Boolean { events += "home"; fg = EngineTestKit.HOME; return true }

    override suspend fun launch(packages: List<String>): Boolean {
        val a = apps.firstOrNull { it.pkg in packages } ?: return false
        events += "launch ${a.pkg}"
        a.events += "launch"
        a.fg = fg // 拉起前的前台（FakeApp.onLaunch 用它判断是从哪儿拉回来的）
        a.onLaunch()
        owner = a
        fg = a.pkg
        return true
    }

    override suspend fun tap(t: ApprovedTap): Boolean { owner?.tapped(t); return true }
    override suspend fun swipeDir(dir: SwipeDir, distancePct: Double): Boolean { owner?.let { it.events += "swipe ${dir.name.lowercase()}"; it.onSwipe(dir) }; return true }

    fun launches(): List<String> = events.filter { it.startsWith("launch ") }.map { it.removePrefix("launch ") }
}

/** 与 SchedulerController 相同的组装方式：每项一个新的 AppRunner，共用执行器、预算、计数器、上下文、统计。 */
class PlanRig(
    clock: MonotonicClock,
    apps: List<FakeApp>,
    val plan: DayPlan,
    today: () -> LocalDate = { LocalDate.of(2026, 12, 6) },
    val counterStore: CounterStore.Memory = CounterStore.Memory(),
    val progressStore: CounterStore.Memory = CounterStore.Memory(),
    healthy: (Rule) -> Boolean = { true },
    enabled: (Rule) -> Boolean = { true },
    /** 第一个 Runner 创建后调用（测试用：在某一项里做手脚）。 */
    val onRunner: (Rule) -> Unit = {},
    /** false = 拉起总是失败（后台启动被系统拦截），只能用户手动打开。 */
    launchWorks: Boolean = true,
) {
    val device = FakeDevice(apps)
    val hub = FakeHub()
    val logs = mutableListOf<String>()
    val log = SchedulerLog { logs += it }
    val counters = DailyCounters(counterStore, today)
    val progress = PlanProgress(progressStore, today)
    val stale = mutableListOf<Pair<Rule, RuleTask>>()
    val reports = mutableListOf<PlanItemReport>()
    var done: List<PlanItemReport>? = null
    var issue: String? = null
    private val all = EngineTestKit.builtinRules()
    val rules = all
    private val endless = SchedulerParams(sessionMin = DoubleRange(1e6, 1e6), totalLimitMin = 1e8, longDwellProb = 0.0, revisitProb = 0.0, shortSwipeProb = 0.0)
    val stats = MutableStateFlow(SchedulerStats())
    private val random = RandomSource.withSeed(11)
    val feed = SwipeFeed(endless, random, device, hub.state, hub::dispatch, stats, log)
    val budget = RunBudget({ feed.params }, random, clock, hub.state, hub::dispatch, stats, log)
    val clicker = Clicker(device, ClickSafety(clock), hub.state, hub::dispatch, log) { issue = it }
    val executor = ActionExecutor({ feed }, device, RandomSource.withSeed(5), hub.state, hub::dispatch, log, clicker)
    val tracker = AppStatsTracker()
    val health = DailyMetrics(CounterStore.Memory(), today)
    val observer = RunObserver.of(tracker, HealthRecorder(health))
    val context = MutableStateFlow(RunContext())
    val contexts = mutableListOf<String>()

    val runner = DayPlanRunner(
        plan = plan,
        rules = rules,
        ruleEnabled = enabled,
        healthy = healthy,
        runnerFor = { rule, label ->
            tracker.cut()
            onRunner(rule)
            AppRunner(
                rules = RuleSet(listOf(rule), globalPopups = all.globalPopups),
                snapshots = SnapshotProvider { device.snapshot() },
                eligibleForWildcard = { GuardEvaluator.isVideoApp(it.foregroundPackage, it.foregroundIsHome, GuardConfig()) },
                env = { EngineTestKit.env(it) },
                executor = executor,
                budget = budget,
                tickRandom = RandomSource.withSeed(7),
                clock = clock,
                popups = PopupHandler(all.globalPopups, clicker, device, PopupSampleSink.NONE, hub.state, hub::dispatch, log),
                log = log,
                counters = counters,
                state = hub.state,
                dispatch = hub::dispatch,
                onStale = { r, t -> stale += r to t },
                observer = observer,
                _context = context,
                planLabel = label,
            )
        },
        device = if (launchWorks) device else object : PlanDevice {
            override suspend fun home() = device.home()
            override suspend fun launch(packages: List<String>) = false
        },
        budget = budget,
        progress = progress,
        counters = counters,
        random = RandomSource.withSeed(3),
        log = log,
        onIssue = { issue = it },
        onItem = { r ->
            reports += r
            tracker.cut()
            tracker.setResult(r.item.ruleId, r.ruleName ?: r.item.ruleId, r.item.taskId, r.taskName ?: r.item.taskId, r.status)
        },
        onPlanDone = { done = it },
    )

    init { apps.forEach { a -> a.now = { clock.nowMs() } } }

    fun count(rule: String, name: String) = counters.get(rule, name)
}
