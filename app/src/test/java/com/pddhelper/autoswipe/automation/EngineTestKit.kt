package com.pddhelper.autoswipe.automation

import com.pddhelper.autoswipe.automation.action.ActionExecutor
import com.pddhelper.autoswipe.automation.action.Actuator
import com.pddhelper.autoswipe.automation.action.SwipeFeed
import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.CapturedWindows
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotJson
import com.pddhelper.autoswipe.automation.perception.SnapshotProvider
import com.pddhelper.autoswipe.automation.perception.UiNode
import com.pddhelper.autoswipe.automation.perception.UiWindow
import com.pddhelper.autoswipe.automation.runner.AppRunner
import com.pddhelper.autoswipe.automation.runner.RunBudget
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.automation.selector.BuiltinPresets
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParams
import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
import com.pddhelper.autoswipe.guard.GuardConfig
import com.pddhelper.autoswipe.guard.GuardEvaluator
import com.pddhelper.autoswipe.guard.PageRules
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleContext
import com.pddhelper.autoswipe.rules.RuleParseResult
import com.pddhelper.autoswipe.rules.RuleParser
import com.pddhelper.autoswipe.rules.RuleRepository
import com.pddhelper.autoswipe.rules.RuleSet
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.StateMachine
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/** 本地状态中心：与 RunStateHub 同样用 StateMachine 裁决，但不共享全局单例。 */
class FakeHub(start: Boolean = true) {
    val state = MutableStateFlow<RunState>(RunState.Idle)

    @Synchronized
    fun dispatch(e: RunEvent): Boolean {
        val next = StateMachine.reduce(state.value, e) ?: return false
        state.value = next
        return true
    }

    init { if (start) dispatch(RunEvent.Start) }
}

object EngineTestKit {
    const val PDD = "com.xunmeng.pinduoduo"
    const val DOUYIN = "com.ss.android.ugc.aweme"
    const val HOME = "com.miui.home"

    /** 读 APK 里真实的内置规则文件（单测工作目录 = app 模块目录）。 */
    fun builtinSources(): Map<String, String> {
        val dir = File("src/main/assets/rules")
        check(dir.isDirectory) { "找不到内置规则目录：${dir.absolutePath}" }
        return dir.listFiles().orEmpty().filter { it.isFile }.associate { it.name to it.readText() }
    }

    fun builtinRules(): RuleSet = RuleRepository.parseAll(builtinSources()).also {
        check(it.failures.isEmpty()) { "内置规则校验失败：${it.failures}" }
    }

    fun parseOk(json: String, ctx: RuleContext = RuleContext()): Rule = when (val r = RuleParser.parse(json, ctx)) {
        is RuleParseResult.Ok -> r.rule
        is RuleParseResult.Failed -> error("规则应当合法，却报错：${r.errors}")
    }

    /** 夹具目录 `src/test/resources/fixtures/<规则id>/`。 */
    fun fixtureDir(ruleId: String): File =
        File(checkNotNull(EngineTestKit::class.java.classLoader!!.getResource("fixtures/$ruleId")) { "缺少夹具目录 fixtures/$ruleId" }.toURI())

    fun loadFixture(file: File): ScreenSnapshot = SnapshotJson.decode(file.readText())

    /** 匹配环境：与 SchedulerController 相同的预设与设置语义。 */
    fun env(rule: Rule, ignorePageType: Boolean = false, pageRules: PageRules = PageRules()) = MatchEnv(
        setting = { it == RuleContext.SETTING_IGNORE_PAGE_TYPE && ignorePageType },
        presets = BuiltinPresets.pddVideo { pageRules },
        limits = rule.defaults.capture,
    )

    /** 只有前台包名、节点树按 [root] 给出的快照；[loads] 记录节点树被采集的次数。 */
    fun snapshot(pkg: String?, root: UiNode? = null, activity: String? = null, home: Boolean = false, loads: IntArray? = null): ScreenSnapshot =
        ScreenSnapshot(pkg, activity, 1080, 2400, 0, home) { _: CaptureLimits ->
            loads?.let { it[0]++ }
            val ws = listOfNotNull(root?.let { UiWindow(id = 1, pkg = pkg, active = true, right = 1080, bottom = 2400, root = it) })
            CapturedWindows(ws, ws.sumOf { w -> w.root!!.walk().count() }, false, 3)
        }

    /** 拼多多内置打分能认出的视频页：全屏可滚动容器 + 右侧竖排"点赞/评论/分享"。 */
    fun pddVideoPage(): UiNode = UiNode(
        className = "android.widget.FrameLayout", right = 1080, bottom = 2400,
        children = listOf(
            UiNode(className = "androidx.viewpager2.widget.ViewPager2", scrollable = true, right = 1080, bottom = 2300, path = "0/0"),
            UiNode(className = "android.widget.TextView", desc = "点赞", clickable = true, left = 960, top = 1200, right = 1060, bottom = 1300, path = "0/1"),
            UiNode(className = "android.widget.TextView", desc = "评论", clickable = true, left = 960, top = 1400, right = 1060, bottom = 1500, path = "0/2"),
            UiNode(className = "android.widget.TextView", desc = "分享", clickable = true, left = 960, top = 1600, right = 1060, bottom = 1700, path = "0/3"),
        ),
    )

    /** 直播间：页面识别为 LIVE（不是视频页）。 */
    fun pddLivePage(): UiNode = UiNode(
        className = "android.widget.FrameLayout", right = 1080, bottom = 2400,
        children = listOf(UiNode(className = "android.widget.TextView", text = "直播中", left = 40, top = 100, right = 300, bottom = 160, path = "0/0")),
    )

    /** 组装一个与 SchedulerController 相同结构的引擎（规则、swipeFeed、预算、执行器、AppRunner）。 */
    class Engine(
        params: SchedulerParams,
        seed: Long,
        clock: MonotonicClock,
        actuator: Actuator,
        hub: FakeHub,
        rules: RuleSet,
        snapshots: SnapshotProvider,
        ignorePageType: () -> Boolean = { false },
        log: SchedulerLog = SchedulerLog.NONE,
        engineSeed: Long = seed xor 0x5EED,
    ) {
        val stats = MutableStateFlow(SchedulerStats())
        val random = RandomSource.withSeed(seed)
        val feed = SwipeFeed(params, random, actuator, hub.state, hub::dispatch, stats, log)
        val budget = RunBudget({ feed.params }, random, clock, hub.state, hub::dispatch, stats, log)
        private val engineRandom = RandomSource.withSeed(engineSeed)
        val runner = AppRunner(
            rules = rules,
            snapshots = snapshots,
            eligibleForWildcard = { GuardEvaluator.isVideoApp(it.foregroundPackage, it.foregroundIsHome, GuardConfig()) },
            env = { rule -> env(rule, ignorePageType()) },
            executor = ActionExecutor({ feed }, actuator, engineRandom, hub.state, hub::dispatch, log),
            budget = budget,
            tickRandom = engineRandom,
            clock = clock,
            log = log,
        )
    }
}
