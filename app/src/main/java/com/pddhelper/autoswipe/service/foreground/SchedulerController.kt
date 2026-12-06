package com.pddhelper.autoswipe.service.foreground

import android.os.SystemClock
import android.util.Log
import com.pddhelper.autoswipe.PddApp
import com.pddhelper.autoswipe.automation.action.ActionExecutor
import com.pddhelper.autoswipe.automation.action.Clicker
import com.pddhelper.autoswipe.automation.popup.PopupHandler
import com.pddhelper.autoswipe.automation.safety.ClickSafety
import com.pddhelper.autoswipe.data.PopupSamples
import com.pddhelper.autoswipe.engine.gesture.TapPlanner
import com.pddhelper.autoswipe.automation.action.SwipeFeed
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotProvider
import com.pddhelper.autoswipe.automation.runner.AppRunner
import com.pddhelper.autoswipe.automation.runner.RunBudget
import com.pddhelper.autoswipe.automation.runner.RunContext
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.automation.selector.BuiltinPresets
import com.pddhelper.autoswipe.guard.GuardEvaluator
import com.pddhelper.autoswipe.rules.RuleContext
import com.pddhelper.autoswipe.rules.RuleRepository
import com.pddhelper.autoswipe.rules.RuleSet
import com.pddhelper.autoswipe.data.AppData
import com.pddhelper.autoswipe.data.DebugLog
import com.pddhelper.autoswipe.data.StartGate
import com.pddhelper.autoswipe.data.ParamProfile
import com.pddhelper.autoswipe.data.ProfileValidator
import com.pddhelper.autoswipe.data.StopSchedule
import com.pddhelper.autoswipe.engine.gesture.GestureGenerator
import com.pddhelper.autoswipe.engine.gesture.GestureParams
import com.pddhelper.autoswipe.engine.gesture.GestureParamsValidator
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParams
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParamsValidator
import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
import com.pddhelper.autoswipe.engine.scheduler.SwipePlanner
import com.pddhelper.autoswipe.guard.GuardAlert
import com.pddhelper.autoswipe.guard.GuardConfig
import com.pddhelper.autoswipe.guard.GuardController
import com.pddhelper.autoswipe.guard.GuardEnvironment
import com.pddhelper.autoswipe.guard.GuardSnapshot
import com.pddhelper.autoswipe.overlay.OverlayZones
import com.pddhelper.autoswipe.service.accessibility.AccessibilityGuardEnvironment
import com.pddhelper.autoswipe.service.accessibility.AccessibilityActuator
import com.pddhelper.autoswipe.service.accessibility.AccessibilitySnapshotProvider
import com.pddhelper.autoswipe.service.accessibility.SwipeAccessibilityService
import com.pddhelper.autoswipe.service.accessibility.VibrateAlert
import com.pddhelper.autoswipe.monitor.RunGuardian
import com.pddhelper.autoswipe.stats.EndCause
import com.pddhelper.autoswipe.stats.SessionRecord
import com.pddhelper.autoswipe.stats.SessionRepository
import com.pddhelper.autoswipe.stats.SessionTracker
import com.pddhelper.autoswipe.state.FaultReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.RunStateHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.LocalDateTime

/**
 * 进程级运行控制器：把状态机、规则引擎（第 7 轮起为 [AppRunner] + 内置规则）、真实执行器接起来，
 * 供主界面、悬浮窗、通知调用。入口只发"意图"事件，状态仍由状态机裁决。
 * 生命周期独立于界面：Activity 关闭不影响运行。
 *
 * 第 7 轮：上滑不再由 `Scheduler` 直接驱动，而是由内置规则 `builtin.any_video` / `builtin.pdd_video`
 * 的 `swipeFeed` 动作驱动（同一套停留/偶发行为/会话休息实现，行为与 v1.1.0 一致）。
 */
object SchedulerController {
    private const val TAG = "PddScheduler"

    /** 守卫配置（拼多多包名等）；第 5 轮接入设置页。 */
    val guardConfig = GuardConfig()

    @Volatile
    private var guard: GuardController? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    private val _stats = MutableStateFlow(SchedulerStats())
    val stats: StateFlow<SchedulerStats> = _stats.asStateFlow()

    /** 服务不可用时的"全未知"快照 → 守卫判为离开拼多多，保持暂停。 */
    private val UNKNOWN_SNAPSHOT = GuardSnapshot(screenOn = false, locked = true, landscape = false, foregroundPackage = null, page = null)

    private val clock = MonotonicClock { SystemClock.elapsedRealtime() }

    /** 停止原因：通知据此区分"用户停止"与"到点自动停止"（5.7）。 */
    enum class StopCause { USER, TIMER, LIMIT, TASKS_DONE, PLAN_DONE, BATTERY }

    /** 第 11 轮：两种开始方式。 */
    enum class RunMode { CURRENT_APP, PLAN }

    private val _runMode = MutableStateFlow<RunMode?>(null)
    /** 本次（或上一次）运行的开始方式；null = 还没运行过。 */
    val runMode: StateFlow<RunMode?> = _runMode.asStateFlow()

    private val _planReports = MutableStateFlow<List<com.pddhelper.autoswipe.automation.plan.PlanItemReport>>(emptyList())
    /** 第 11 轮：本次按计划运行里各项的结果（按处理顺序）；用于结束通知。 */
    val planReports: StateFlow<List<com.pddhelper.autoswipe.automation.plan.PlanItemReport>> = _planReports.asStateFlow()

    /** 规则最近 7 天的健康度（2.10）。 */
    fun health(rule: com.pddhelper.autoswipe.rules.Rule): com.pddhelper.autoswipe.stats.RuleHealth =
        com.pddhelper.autoswipe.stats.RuleHealth.of(com.pddhelper.autoswipe.data.CounterPrefs.health(PddApp.instance), rule.id)

    /** 目标 App 当前安装的版本（读不到为 null）。 */
    fun installedVersion(pkg: String): String? = runCatching {
        @Suppress("DEPRECATION")
        PddApp.instance.packageManager.getPackageInfo(pkg, 0).versionName
    }.getOrNull()

    /**
     * 版本变化提示（2.10）：[rules] 里每个已安装的目标 App，版本与上次确认的不同（或低于规则的 appVersionHint）时给一条。
     * 第一次见到的 App 直接记下当前版本，不提示。
     */
    fun versionNotices(rules: List<com.pddhelper.autoswipe.rules.Rule>): List<Pair<String, String>> {
        val ack = AppData.appVersions.value
        val firstSeen = HashMap<String, String>()
        val out = mutableListOf<Pair<String, String>>()
        for (r in rules) for (pkg in r.packages) {
            if (pkg == com.pddhelper.autoswipe.rules.Rule.WILDCARD) continue
            val v = installedVersion(pkg) ?: continue
            val known = ack[pkg]
            if (known == null) firstSeen[pkg] = v
            com.pddhelper.autoswipe.stats.AppVersionCheck.notice(r.name, r.appVersionHint, known, v)?.let { out += pkg to it }
        }
        if (firstSeen.isNotEmpty()) AppData.acknowledgeAppVersions(firstSeen)
        return out.distinctBy { it.first }
    }

    /** 用户点了"知道了"：记下当前版本，不再提示。 */
    fun acknowledgeVersion(pkg: String) { installedVersion(pkg)?.let { AppData.acknowledgeAppVersions(mapOf(pkg to it)) } }

    /**
     * 第 11 轮"按计划运行"：用当前方案的节奏参数（swipeFeed 停留、会话/休息/总上限），按每日计划依次跑各项。
     * @return null = 已开始；否则为不能开始的原因。
     */
    @Synchronized
    fun startPlan(): String? {
        StartGate.blockReason(AppData.settings.value)?.let { return it }
        val profile = AppData.activeProfile
        val errors = ProfileValidator.validate(profile)
        if (errors.isNotEmpty()) return "方案“${profile.name}”参数有误：${errors.first().message}"
        val schedule = AppData.settings.value.stopSchedule
        StopSchedule.validate(schedule)?.let { return it }
        val plan = AppData.plan.value
        if (plan.enabledItems.isEmpty()) return "每日计划里没有启用的项：先在“每日计划”里添加"
        com.pddhelper.autoswipe.automation.plan.PlanCheck.planIssues(plan).firstOrNull()?.let { return it }
        val (rules, ruleError) = loadRules()
        if (rules == null) return ruleError
        val progress = com.pddhelper.autoswipe.data.CounterPrefs.planProgress(PddApp.instance)
        val runnable = plan.enabledItems.filter {
            com.pddhelper.autoswipe.automation.plan.PlanCheck.issues(it, rules.byId(it.ruleId), ::isRuleEnabled).isEmpty() &&
                progress.get(it.id).status != com.pddhelper.autoswipe.automation.plan.ItemStatus.DONE
        }
        if (runnable.isEmpty()) {
            val firstIssue = plan.enabledItems.firstNotNullOfOrNull { com.pddhelper.autoswipe.automation.plan.PlanCheck.issues(it, rules.byId(it.ruleId), ::isRuleEnabled).firstOrNull() }
            return firstIssue ?: "今天的计划已全部完成（可在“每日计划”里重新开始今天的计划）"
        }
        return start(effectiveScheduler(profile), profile.gesture, schedule, profile.name, plan)
    }

    private val _stopCause = MutableStateFlow<StopCause?>(null)
    val stopCause: StateFlow<StopCause?> = _stopCause.asStateFlow()

    /** 本次运行使用的方案名（悬浮窗/通知显示）；运行中切换方案后随之更新。 */
    private val _profileName = MutableStateFlow(AppData.activeProfile.name)
    val profileName: StateFlow<String> = _profileName.asStateFlow()

    private val _nextSwipeAtMs = MutableStateFlow<Long?>(null)
    /** 下一次滑动的预计时刻（单调时钟）；null = 当前没有倒计时。 */
    val nextSwipeAtMs: StateFlow<Long?> = _nextSwipeAtMs.asStateFlow()

    private val _gestureIssue = MutableStateFlow<String?>(null)
    /** 最近一次手势失败/降级的具体原因；成功滑动后清空。用于"无法执行手势"暂停时告诉用户为什么。 */
    val gestureIssue: StateFlow<String?> = _gestureIssue.asStateFlow()

    private val _runContext = MutableStateFlow(RunContext())
    /** 当前规则 · 任务 · 场景 · 倒计时（交接书 2.13；第 9 轮起显示在悬浮窗/通知）。 */
    val runContext: StateFlow<RunContext> = _runContext.asStateFlow()

    /**
     * 规则是否启用：内置的只上滑规则始终启用；会点击的规则与全部导入的规则（第 10 轮）需要用户打开（第 9 轮）。
     */
    fun isRuleEnabled(rule: com.pddhelper.autoswipe.rules.Rule): Boolean =
        (!rule.canClick && builtinRules?.isUser(rule) != true) || rule.id in AppData.settings.value.enabledRules

    /** 主界面"任务规则"列表：需要用户启用的规则。读取失败返回空列表。 */
    fun optInRules(): List<com.pddhelper.autoswipe.rules.Rule> = loadRules().first?.optIn.orEmpty()

    /** 当前规则库（规则管理页、工具用）；读取失败为 null 与原因。 */
    fun ruleSet(): Pair<RuleSet?, String?> = loadRules()

    /** 校验规则用的上下文（已保存的方案名）。 */
    fun ruleContext(): RuleContext = RuleContext(knownProfiles = AppData.profiles.value.all.map { it.name }.toSet())

    /** 导入/删除规则后重新读取（第 10 轮）；运行中的引擎不受影响，下次开始时生效。 */
    fun reloadRules() { builtinRules = null }

    /** 场景/条件求值的环境（运行引擎与"试匹配"共用）。 */
    fun matchEnv(rule: com.pddhelper.autoswipe.rules.Rule): MatchEnv {
        val counters = com.pddhelper.autoswipe.data.CounterPrefs.counters(PddApp.instance)
        return MatchEnv(
            setting = { it == RuleContext.SETTING_IGNORE_PAGE_TYPE && AppData.settings.value.ignorePageType },
            presets = BuiltinPresets.pddVideo { guardConfig.pageRules.copy(learned = AppData.settings.value.learnedRule) },
            limits = rule.defaults.capture,
            counter = { counters.get(rule.id, it) },
            allowLandscape = rule.defaults.allowLandscape,
            ocrFallback = rule.defaults.ocrFallback,
        )
    }

    /** 已加载的规则（内置 + 第 10 轮导入的；首次开始时读取并校验；内置规则失败则不能开始）。 */
    @Volatile
    private var builtinRules: RuleSet? = null

    private fun loadRules(): Pair<RuleSet?, String?> {
        builtinRules?.let { return it to null }
        val set = try {
            RuleRepository.loadAll(PddApp.instance, ruleContext())
        } catch (e: java.io.IOException) {
            return null to "规则读取失败：${e.message}"
        }
        // 导入的规则校验失败（如方案被删掉了）只跳过那一份，不影响开始；内置规则失败则不能开始
        set.failures.entries.firstOrNull { !it.key.startsWith("user/") }?.let { (file, errs) ->
            return null to "内置规则 $file 校验失败：${errs.first()}"
        }
        set.failures.filterKeys { it.startsWith("user/") }.forEach { (file, errs) ->
            DebugLog.write("rule skipped: $file ${errs.firstOrNull()?.path}")
        }
        if (set.globalPopupIssues.isNotEmpty()) return null to "全局弹窗库 ${RuleRepository.GLOBAL_POPUPS_FILE} 校验失败：${set.globalPopupIssues.first()}"
        if (set.byId(RuleRepository.ANY_VIDEO) == null) return null to "缺少内置规则 ${RuleRepository.ANY_VIDEO}"
        builtinRules = set
        return set to null
    }

    @Volatile
    var runStartedAtMs: Long? = null
        private set

    /** 临时调试开关（第 3 轮遗留，保留在主界面）：会话 2 分钟/休息 1 分钟；固定种子。 */
    val quickTest = MutableStateFlow(false)
    val fixedSeed = MutableStateFlow(false)

    fun nowMs(): Long = clock.nowMs()

    private fun effectiveScheduler(profile: ParamProfile) =
        profile.scheduler.let { p ->
            val base = com.pddhelper.autoswipe.data.DwellOverride.apply(p, AppData.settings.value.dwellOverride)
            val q = if (quickTest.value) SchedulerParams.quickTest(base) else base
            if (fixedSeed.value) q.copy(debugSeed = FIXED_SEED) else q
        }

    /** 用当前方案和设置开始（主界面、悬浮窗共用）。@return null = 已开始；否则为不能开始的原因。 */
    @Synchronized
    fun startWithActiveProfile(): String? {
        StartGate.blockReason(AppData.settings.value)?.let { return it }
        val profile = AppData.activeProfile
        val errors = ProfileValidator.validate(profile)
        if (errors.isNotEmpty()) return "方案“${profile.name}”参数有误：${errors.first().message}"
        val schedule = AppData.settings.value.stopSchedule
        StopSchedule.validate(schedule)?.let { return it }
        return start(effectiveScheduler(profile), profile.gesture, schedule, profile.name)
    }

    /** @return null = 已开始；否则为不能开始的原因（界面直接展示）。 */
    @Synchronized
    fun start(
        params: SchedulerParams,
        gestureParams: GestureParams = GestureParams(),
        stopSchedule: StopSchedule = StopSchedule.Off,
        profileName: String = AppData.activeProfile.name,
        /** 第 11 轮：按计划运行；null = 只跑当前 App（按前台包名选规则）。 */
        plan: com.pddhelper.autoswipe.automation.plan.DayPlan? = null,
    ): String? {
        val errors = SchedulerParamsValidator.validate(params) + GestureParamsValidator.validate(gestureParams)
        if (errors.isNotEmpty()) return errors.first().message
        if (job?.isActive == true) return "已在运行"
        val (rules, ruleError) = loadRules()
        if (rules == null) return ruleError
        if (RunStateHub.state.value == RunState.Stopped) RunStateHub.dispatch(RunEvent.Reset)
        if (!RunStateHub.dispatch(RunEvent.Start)) return "当前状态不能开始：${RunStateHub.state.value}"

        _stopCause.value = null
        _gestureIssue.value = null
        _profileName.value = profileName
        _runMode.value = if (plan != null) RunMode.PLAN else RunMode.CURRENT_APP
        _planReports.value = emptyList()
        // 第 6 轮：统计 + 断线守护 + 调试日志
        val startedWall = System.currentTimeMillis()
        val tracker = SessionTracker(startedWall, profileName, planned = plan != null)
        val tag = SessionRecord.tagOf(startedWall)
        val appCtx = PddApp.instance
        RunGuardian.arm(appCtx)
        DebugLog.purgeOld()
        DebugLog.write("[RUN $tag] START profile=$profileName mode=${_runMode.value}")
        val seed = params.debugSeed
        val random = if (seed != null) RandomSource.withSeed(seed) else RandomSource.create()
        // 引擎自身（空转间隔、wait 动作）的随机流与上滑节奏分开：空转多少次都不影响固定种子下的上滑序列
        val engineRandom = if (seed != null) RandomSource.withSeed(seed xor ENGINE_SEED_SALT) else RandomSource.create()
        // 悬浮窗所在区域是手势禁区：生成的路径不会经过悬浮球（2.5）
        val planner = SwipePlanner(GestureGenerator(random), gestureParams, params.shortSwipeDistance, OverlayZones)
        val svc = SwipeAccessibilityService.instance
        val guard = GuardController(
            config = guardConfig,
            env = GuardEnvironment { svc?.let { AccessibilityGuardEnvironment(it, guardConfig).capture() } ?: UNKNOWN_SNAPSHOT },
            clock = clock,
            random = random,
            state = RunStateHub.state,
            dispatch = RunStateHub::dispatch,
            alert = svc?.let { VibrateAlert(it) } ?: GuardAlert.NONE,
            // 第 9 轮：前台 App 的规则有允许横屏的场景（激励广告）时横屏不暂停，由场景识别决定
            landscapeAllowed = { pkg ->
                rules.select(pkg, eligibleForWildcard = true, enabled = ::isRuleEnabled)
                    ?.let { r -> r.defaults.allowLandscape || r.scenes.any { it.allowLandscape == true } } ?: false
            },
        )
        this.guard = guard
        // 日志带方案名：运行中切换方案后，从日志可确认新参数何时生效
        val name = { _profileName.value }
        val log = SchedulerLog {
            Log.d(TAG, "[${name()}] $it")
            DebugLog.write("[RUN $tag][${name()}] $it")
        }
        val reportIssue: (String) -> Unit = {
            _gestureIssue.value = it
            Log.w(TAG, "gesture issue: $it")
            DebugLog.write("[RUN $tag] gesture issue: $it")
        }
        // 安全闸门拦截的说明含被拦截控件的文字：只显示给用户，不写调试日志（日志里只有被拒词与节点路径，见 Clicker）
        val reportBlock: (String) -> Unit = { _gestureIssue.value = it }
        val actuator = AccessibilityActuator(
            planner, TapPlanner(engineRandom), gate = guard::preSwipeCheck,
            directional = com.pddhelper.autoswipe.engine.gesture.DirectionalSwipe(engineRandom),
            planLog = { DebugLog.write("[RUN $tag] $it") },
            onIssue = reportIssue,
            onOk = { if (_gestureIssue.value != null) _gestureIssue.value = null },
        )
        // 第 8 轮：所有点击（场景 tap、弹窗拦截）都经过同一个 Clicker → ClickSafety（禁点词/系统界面/频率）
        val clicker = Clicker(actuator, ClickSafety(clock), RunStateHub.state, RunStateHub::dispatch, log, onIssue = reportBlock)
        // 第 11 轮：按 App/任务的统计 + 规则健康度
        val health = com.pddhelper.autoswipe.data.CounterPrefs.health(appCtx)
        val observer = com.pddhelper.autoswipe.automation.runner.RunObserver.of(tracker.apps, com.pddhelper.autoswipe.stats.HealthRecorder(health))
        val baseSink = PopupSamples.sink(appCtx)
        val sink = com.pddhelper.autoswipe.automation.popup.PopupSampleSink { s, r -> baseSink.save(s, r); observer.onUnknownPopup(r) }
        val popupHandler = PopupHandler(rules.globalPopups, clicker, actuator, sink, RunStateHub.state, RunStateHub::dispatch, log)
        val stats = MutableStateFlow(SchedulerStats())
        val feed = SwipeFeed(params, random, actuator, RunStateHub.state, RunStateHub::dispatch, stats, log)
        // 规则里点名的方案（第 7 轮内置规则都用"当前方案"）：每个方案一个实例，停留历史跨轮保留
        val namedFeeds = HashMap<String, SwipeFeed>()
        val feeds: (String?) -> SwipeFeed = { profile ->
            val p = profile?.let { n -> AppData.profiles.value.all.firstOrNull { it.name == n } }
            if (p == null || p.name == _profileName.value) feed
            else synchronized(namedFeeds) {
                namedFeeds.getOrPut(p.name) { SwipeFeed(effectiveScheduler(p), random, actuator, RunStateHub.state, RunStateHub::dispatch, stats, log) }
            }
        }
        // 第 10 轮：swipeFeed.dwellS（内联停留区间）= 方案参数 + 停留覆盖，同一组合复用同一实例
        val dwellFeeds: (String?, ClosedFloatingPointRange<Double>) -> SwipeFeed = { profile, d ->
            val base = profile?.let { n -> AppData.profiles.value.all.firstOrNull { it.name == n } } ?: AppData.activeProfile
            val key = "${base.name}|${d.start}|${d.endInclusive}"
            synchronized(namedFeeds) {
                namedFeeds.getOrPut("dwell:$key") {
                    val p = com.pddhelper.autoswipe.data.DwellOverride.apply(effectiveScheduler(base), com.pddhelper.autoswipe.data.DwellOverride(true, d.start, d.endInclusive))
                    SwipeFeed(p, random, actuator, RunStateHub.state, RunStateHub::dispatch, stats, log)
                }
            }
        }
        val budget = RunBudget({ feed.params }, random, clock, RunStateHub.state, RunStateHub::dispatch, stats, log)
        val pddPreset = BuiltinPresets.pddVideo { guardConfig.pageRules.copy(learned = AppData.settings.value.learnedRule) }
        val counters = com.pddhelper.autoswipe.data.CounterPrefs.counters(appCtx)
        val executor = ActionExecutor(feeds, actuator, engineRandom, RunStateHub.state, RunStateHub::dispatch, log, clicker, dwellFeeds)
        val sharedContext = MutableStateFlow(RunContext())
        // 第 12 轮：视觉兜底（Android 11+）。只在规则需要时截图；日志只有尺寸、行数、耗时、内存，不含识别到的文字
        val vision = com.pddhelper.autoswipe.vision.RunVision { DebugLog.write("[RUN $tag] $it") }
        val makeRunner: (RuleSet, String?) -> AppRunner = { ruleSet, planLabel -> AppRunner(
            rules = ruleSet,
            snapshots = SnapshotProvider {
                SwipeAccessibilityService.instance?.let { AccessibilitySnapshotProvider(it, vision = vision.sourceFor(it)).capture() }
                    ?: ScreenSnapshot(foregroundPackage = null)
            },
            eligibleForWildcard = { GuardEvaluator.isVideoApp(it.foregroundPackage, it.foregroundIsHome, guardConfig) },
            env = { rule ->
                MatchEnv(
                    setting = { it == RuleContext.SETTING_IGNORE_PAGE_TYPE && AppData.settings.value.ignorePageType },
                    presets = pddPreset,
                    limits = rule.defaults.capture,
                    ocrFallback = rule.defaults.ocrFallback,
                )
            },
            executor = executor,
            budget = budget,
            tickRandom = engineRandom,
            clock = clock,
            popups = popupHandler,
            log = log,
            counters = counters,
            ruleEnabled = ::isRuleEnabled,
            state = RunStateHub.state,
            dispatch = RunStateHub::dispatch,
            expectLeave = guard::expectLeave,
            onTasksDone = { _stopCause.value = StopCause.TASKS_DONE },
            onStale = { r, t ->
                _gestureIssue.value = "规则可能失效：${r.name} · ${t.name}（10 分钟内 3 次重启仍未恢复）"
                DebugLog.write("[RUN $tag] rule stale: ${r.id} task=${t.id}")
            },
            observer = observer,
            _context = sharedContext,
            planLabel = planLabel,
        ) }
        val planRunner = plan?.let { p ->
            com.pddhelper.autoswipe.automation.plan.DayPlanRunner(
                plan = p,
                rules = rules,
                ruleEnabled = ::isRuleEnabled,
                healthy = { health(it).healthy },
                runnerFor = { rule, label ->
                    tracker.apps.cut()
                    makeRunner(RuleSet(listOf(rule), globalPopups = rules.globalPopups), label)
                },
                device = object : com.pddhelper.autoswipe.automation.plan.PlanDevice {
                    override suspend fun home() = actuator.home()
                    override suspend fun launch(packages: List<String>) = actuator.launch(packages)
                },
                budget = budget,
                progress = com.pddhelper.autoswipe.data.CounterPrefs.planProgress(appCtx),
                counters = counters,
                random = engineRandom,
                log = log,
                expectLeave = guard::expectLeave,
                onIssue = { _gestureIssue.value = it; DebugLog.write("[RUN $tag] plan issue") },
                onItem = { r ->
                    tracker.apps.cut()
                    tracker.apps.setResult(r.item.ruleId, r.ruleName ?: r.item.ruleId, r.item.taskId, r.taskName ?: r.item.taskId, r.status)
                    _planReports.value = _planReports.value + r
                    DebugLog.write("[RUN $tag] plan item ${r.item.id} ${r.item.ruleId}/${r.item.taskId} -> ${r.status.name}")
                },
                onPlanDone = { _stopCause.value = StopCause.PLAN_DONE },
            )
        }
        val runner = makeRunner(rules, null)
        // 版本变化提示（2.10）：只写日志，界面上由主界面显示并让用户确认
        val versionRules = plan?.enabledItems?.mapNotNull { rules.byId(it.ruleId) } ?: rules.rules.filter { !it.isWildcard && isRuleEnabled(it) && it.canClick }
        versionNotices(versionRules).forEach { (pkg, _) -> DebugLog.write("[RUN $tag] app version changed: $pkg") }
        DebugLog.write("[RUN $tag] engine rules=" + rules.rules.joinToString(",") { "${it.id}@${it.version}" })
        _stats.value = SchedulerStats()
        runStartedAtMs = clock.nowMs()
        val deviceRun = DeviceRun(startedWall, clock.nowMs())
        job = scope.launch {
            val forward = launch { stats.collect { _stats.value = it } }
            val countdown = launch { budget.nextSwipeAtMs.collect { _nextSwipeAtMs.value = it } }
            val context = launch { sharedContext.collect { _runContext.value = it } }
            val guardJob = launch { guard.run() }
            val timer = launch { runStopTimer(stopSchedule) }
            // 第 13 轮：设备监测（内存/线程/句柄/电量/温度）+ 设备保护（过热暂停、低电量停止）
            val monitor = launch { runDeviceMonitor(tag, appCtx, deviceRun) }
            // 统计：状态变化累计暂停次数/原因；每 30 秒落盘一次，进程被杀也留有记录（重启后记为"被系统终止"）
            val recorder = launch {
                launch {
                    RunStateHub.state.collect { st ->
                        if (tracker.onState(st) && st is RunState.AutoPaused) DebugLog.write("[RUN $tag] pause AUTO reason=${st.reason}")
                        // 用户回到桌面/本应用：解除对目标 App 的锁定，回来时按前台重新选规则（第 9 轮）
                        if (st is RunState.AutoPaused && st.reason == com.pddhelper.autoswipe.state.AutoPauseReason.LEFT_APP) runner.releasePin()
                    }
                }
                while (true) {
                    planRunner?.checkpoint()
                    health.flush()
                    SessionRepository.upsert(tracker.snapshot(stats.value, System.currentTimeMillis(), EndCause.RUNNING))
                    delay(30_000)
                }
            }
            // 运行中切换/编辑方案：下一次滑动起按新参数（drop(1) 跳过启动时的初值）
            val switcher = launch {
                combine(AppData.profiles, AppData.activeId, AppData.settings.map { it.dwellOverride }.distinctUntilChanged()) { st, id, _ -> st.find(id) ?: st.default }
                    .drop(1)
                    .collect { p ->
                        if (ProfileValidator.validate(p).isNotEmpty()) return@collect
                        planner.update(p.gesture, p.scheduler.shortSwipeDistance)
                        feed.updateParams(effectiveScheduler(p))
                        _profileName.value = p.name
                        Log.d(TAG, "profile switched -> ${p.name}; applies from the next swipe")
                    }
            }
            try {
                if (planRunner != null) planRunner.run() else runner.run()
            } finally {
                health.flush()
                vision.stats.summary()?.let { DebugLog.write("[RUN $tag] $it") }
                vision.close()
                guardJob.cancel(); timer.cancel(); switcher.cancel(); countdown.cancel(); recorder.cancel(); context.cancel(); monitor.cancel()
                finishLongRun(tag, appCtx, deviceRun)
                if (this@SchedulerController.guard === guard) this@SchedulerController.guard = null
                forward.cancel()
                _stats.value = stats.value
                _nextSwipeAtMs.value = null
                _runContext.value = RunContext()
                // 没有人标记原因而状态已是"已停止" = 调度器自己到了总运行上限
                if (RunStateHub.state.value == RunState.Stopped && _stopCause.value == null) _stopCause.value = StopCause.LIMIT
                // 任务全部完成：onTasksDone 先于状态变化写入了原因；停止事件被拒（如已暂停）时不算完成
                if (RunStateHub.state.value != RunState.Stopped && (_stopCause.value == StopCause.TASKS_DONE || _stopCause.value == StopCause.PLAN_DONE)) _stopCause.value = null
                finishRecord(tracker, tag, stats.value, appCtx)
            }
        }
        return null
    }

    /** 运行结束：落盘最终统计、写 END 日志行（计数与统计页一致，供抽查）、结束断线守护。 */
    private fun finishRecord(tracker: SessionTracker, tag: String, stats: SchedulerStats, ctx: android.content.Context) {
        val st = RunStateHub.state.value
        val cause = when {
            st == RunState.Stopped -> when (_stopCause.value) {
                StopCause.TIMER -> EndCause.TIMER
                StopCause.LIMIT -> EndCause.LIMIT
                StopCause.TASKS_DONE -> EndCause.TASKS_DONE
                StopCause.PLAN_DONE -> EndCause.PLAN_DONE
                StopCause.BATTERY -> EndCause.LOW_BATTERY
                else -> EndCause.USER
            }
            st is RunState.Error -> EndCause.FAULT
            else -> EndCause.USER
        }
        val rec = tracker.snapshot(stats, System.currentTimeMillis(), cause)
        SessionRepository.upsert(rec)
        DebugLog.write(
            "[RUN $tag] END cause=${cause.name} swipes=${rec.swipes} revisits=${rec.revisits} longDwells=${rec.longDwells} " +
                "shortSwipes=${rec.shortSwipes} autoPauses=${rec.autoPauses} manualPauses=${rec.manualPauses} " +
                "gestureCancels=${rec.gestureCancels} rests=${rec.rests} durationMs=${rec.durationMs}",
        )
        // 第 11 轮：按 App / 任务的明细（与统计页逐项对照；只有 id、计数、时长）
        for (a in rec.apps) {
            DebugLog.write(
                "[RUN $tag] END app=${a.ruleId}/${a.taskId} runningMs=${a.runningMs} " +
                    "counts=${a.counts.entries.joinToString(",") { "${it.key}:${it.value}" }} " +
                    "recoveries=${a.recoveries.entries.joinToString(",") { "L${it.key}:${it.value}" }} " +
                    "pauses=${a.pauses.values.sum()} result=${a.result?.name ?: "-"}",
            )
        }
        // 无障碍断开导致的中断：保持守护，进程被杀后闹钟仍会提醒；其他结束一律解除
        val keep = st is RunState.Error && st.reason == FaultReason.ACCESSIBILITY_DISCONNECTED
        if (!keep) RunGuardian.disarm(ctx)
    }

    /** 一次运行的设备监测数据（第 13 轮）。 */
    private class DeviceRun(val startedWall: Long, val startedMono: Long) {
        val samples = com.pddhelper.autoswipe.monitor.SampleBuffer()
        @Volatile var overheatPauses = 0
        @Volatile var lowBatteryStop = false
    }

    private val _lastSample = MutableStateFlow<com.pddhelper.autoswipe.monitor.DeviceSample?>(null)
    /** 最近一次设备采样（运行中；界面可显示电量/温度）。 */
    val lastSample: StateFlow<com.pddhelper.autoswipe.monitor.DeviceSample?> = _lastSample.asStateFlow()

    /**
     * 第 13 轮：每 30 秒采样一次；每 5 分钟写一行 `HEALTH` 日志。
     * 过热 → 自动暂停（OVERHEAT，守卫不会恢复它），降温后由这里自动继续；低电量（未充电）→ 自动停止并通知。
     */
    private suspend fun runDeviceMonitor(tag: String, ctx: android.content.Context, run: DeviceRun) {
        val probe = com.pddhelper.autoswipe.monitor.DeviceProbe(ctx)
        val protection = com.pddhelper.autoswipe.monitor.DeviceProtection { AppData.settings.value.deviceGuard }
        var n = 0
        while (true) {
            val sample = runCatching { probe.sample(clock.nowMs() - run.startedMono) }.getOrNull()
            if (sample != null) {
                run.samples.add(sample)
                _lastSample.value = sample
                if (n % com.pddhelper.autoswipe.monitor.DeviceMonitor.LOG_EVERY == 0) DebugLog.write("[RUN $tag] ${sample.logLine()}")
                n++
                when (val a = protection.evaluate(sample, RunStateHub.state.value)) {
                    is com.pddhelper.autoswipe.monitor.DeviceAction.PauseOverheat -> {
                        if (RunStateHub.dispatch(RunEvent.AutoPause(com.pddhelper.autoswipe.state.AutoPauseReason.OVERHEAT))) {
                            run.overheatPauses++
                            val cfg = AppData.settings.value.deviceGuard
                            _gestureIssue.value = "电池温度 ${a.tempDeciC / 10.0} ℃，已暂停降温；降到 ${cfg.overheatC - com.pddhelper.autoswipe.monitor.DeviceGuardConfig.COOL_MARGIN_C} ℃ 以下约 3 分钟后自动继续"
                            DebugLog.write("[RUN $tag] device overheat temp=${a.tempDeciC / 10.0} -> pause")
                        }
                    }
                    is com.pddhelper.autoswipe.monitor.DeviceAction.ResumeCooled -> {
                        val st = RunStateHub.state.value
                        if (st is RunState.AutoPaused && st.reason == com.pddhelper.autoswipe.state.AutoPauseReason.OVERHEAT && RunStateHub.dispatch(RunEvent.AutoResume)) {
                            _gestureIssue.value = null
                            DebugLog.write("[RUN $tag] device cooled temp=${a.tempDeciC / 10.0} -> resume")
                        }
                    }
                    is com.pddhelper.autoswipe.monitor.DeviceAction.StopLowBattery -> {
                        run.lowBatteryStop = true
                        DebugLog.write("[RUN $tag] device low battery ${a.pct}% -> stop")
                        stopInternal(StopCause.BATTERY)
                        return
                    }
                    com.pddhelper.autoswipe.monitor.DeviceAction.None -> Unit
                }
            }
            delay(com.pddhelper.autoswipe.monitor.DeviceMonitor.SAMPLE_INTERVAL_MS)
        }
    }

    /** 运行结束：长稳报告写日志并保存（统计页"长稳报告"）。 */
    private fun finishLongRun(tag: String, ctx: android.content.Context, run: DeviceRun) {
        _lastSample.value = null
        val r = com.pddhelper.autoswipe.monitor.LongRunReport.of(
            run.startedWall, clock.nowMs() - run.startedMono, run.samples.all(), run.overheatPauses, run.lowBatteryStop,
        ) ?: return
        DebugLog.write("[RUN $tag] ${r.logLine()}")
        // 不到 1 分钟的运行（误点开始又停止）不保存报告，免得冲掉有用的长时间记录
        if (r.durationMs >= 60_000) com.pddhelper.autoswipe.monitor.LongRunStore.save(ctx, r)
    }

    /**
     * 定时停止（R-14）：开始时把"X 分钟 / 到某时刻"换算成时长，之后只看单调时钟，
     * 每秒检查一次（系统休眠、改时间都不影响）。到点发出停止并标记原因，由服务发通知。
     */
    private suspend fun runStopTimer(schedule: StopSchedule) {
        val delayMs = StopSchedule.delayMs(schedule, LocalDateTime.now()) ?: return
        val deadline = clock.nowMs() + delayMs
        while (true) {
            val left = deadline - clock.nowMs()
            if (left <= 0) break
            delay(minOf(left, 1000L))
        }
        stopInternal(StopCause.TIMER)
    }

    /** 先发停止意图，再取消协程：之后不会再有新手势发出（已在途的手势最多再走完一段，< 1 秒）。 */
    fun stop() = stopInternal(StopCause.USER)

    @Synchronized
    private fun stopInternal(cause: StopCause) {
        if (RunStateHub.dispatch(RunEvent.Stop)) _stopCause.value = cause
        job?.cancel()
        job = null
    }

    /** 无障碍服务检测到用户触摸/滚动时调用（2.4）。 */
    fun onUserIntervention() { guard?.onUserIntervention() }

    private const val FIXED_SEED = 20260101L
    private const val ENGINE_SEED_SALT = 0x5EEDL

    fun pause() { RunStateHub.dispatch(RunEvent.ManualPause) }
    fun resume() { RunStateHub.dispatch(RunEvent.ManualResume) }
}
