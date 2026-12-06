package com.pddhelper.autoswipe.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import com.pddhelper.autoswipe.data.AppData
import com.pddhelper.autoswipe.data.AppSettings
import com.pddhelper.autoswipe.data.ProfilesState
import com.pddhelper.autoswipe.data.Disclaimer
import com.pddhelper.autoswipe.data.StartGate
import com.pddhelper.autoswipe.data.StopSchedule
import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
import com.pddhelper.autoswipe.service.foreground.RunForegroundService
import com.pddhelper.autoswipe.service.foreground.SchedulerController
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.RunStateHub
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val checker = PermissionChecker(app)

    private val _permissions = MutableStateFlow(checker.snapshot())
    val permissions: StateFlow<PermissionSnapshot> = _permissions.asStateFlow()

    /** 全局状态机状态，主界面只读订阅（与悬浮窗、通知订阅同一个源，因此天然同步）。 */
    val runState: StateFlow<RunState> = RunStateHub.state

    val schedulerStats: StateFlow<SchedulerStats> = SchedulerController.stats
    val gestureIssue: StateFlow<String?> = SchedulerController.gestureIssue

    val profiles: StateFlow<ProfilesState> = AppData.profiles
    val activeId: StateFlow<String> = AppData.activeId
    val settings: StateFlow<AppSettings> = AppData.settings

    /** 临时调试开关（第 3 轮遗留）：会话 2 分钟/休息 1 分钟；固定种子。 */
    val quickTest: StateFlow<Boolean> = SchedulerController.quickTest
    val fixedSeed: StateFlow<Boolean> = SchedulerController.fixedSeed

    private val _runMessage = MutableStateFlow<String?>(null)
    val runMessage: StateFlow<String?> = _runMessage.asStateFlow()

    fun setQuickTest(v: Boolean) { SchedulerController.quickTest.value = v }
    fun setFixedSeed(v: Boolean) { SchedulerController.fixedSeed.value = v }

    fun startRun() {
        // 前台服务负责常驻通知与悬浮窗；先拉起它，再开始运行
        val err = RunForegroundService.ensureRunning(getApplication())
        _runMessage.value = err ?: SchedulerController.startWithActiveProfile()
    }

    /** 第 11 轮：按每日计划运行。 */
    fun startPlan() {
        val err = RunForegroundService.ensureRunning(getApplication())
        _runMessage.value = err ?: SchedulerController.startPlan()
        refreshToday()
    }

    fun stopRun() { _runMessage.value = null; SchedulerController.stop() }
    fun pauseRun() = SchedulerController.pause()
    fun resumeRun() = SchedulerController.resume()

    /** 运行中也可切换，下一次滑动起生效。 */
    fun selectProfile(id: String) { AppData.selectActive(id) }

    /** 打开悬浮球：已有权限才拉起服务；没有权限由界面引导去系统设置。 */
    fun setOverlayEnabled(on: Boolean) {
        AppData.updateSettings { it.copy(overlayEnabled = on) }
        if (on && permissions.value.overlayGranted) RunForegroundService.ensureRunning(getApplication())
    }

    fun setDwellOverride(o: com.pddhelper.autoswipe.data.DwellOverride) = AppData.updateSettings { it.copy(dwellOverride = o) }

    fun setIgnorePageType(on: Boolean) = AppData.updateSettings { it.copy(ignorePageType = on) }

    /** 第 9 轮：任务规则（会点击的内置规则）列表与今日进度。 */
    private val _taskRules = MutableStateFlow<List<TaskRuleInfo>>(emptyList())
    val taskRules: StateFlow<List<TaskRuleInfo>> = _taskRules.asStateFlow()
    val runContext: StateFlow<com.pddhelper.autoswipe.automation.runner.RunContext> = SchedulerController.runContext

    fun refreshTaskRules() {
        val counters = com.pddhelper.autoswipe.data.CounterPrefs.counters(getApplication())
        _taskRules.value = SchedulerController.optInRules().map { r ->
            TaskRuleInfo(r.id, r.name, r.packages, r.tasks.map { t ->
                val b = t.budget
                if (b?.counter != null && b.dailyMax != null) "${t.name} ${counters.get(r.id, b.counter)}/${b.dailyMax}" else t.name
            })
        }
    }

    fun setRuleEnabled(id: String, on: Boolean) = AppData.updateSettings { s ->
        s.copy(enabledRules = if (on) s.enabledRules + id else s.enabledRules - id)
    }

    fun setHideOverlayWhenRunning(on: Boolean) = AppData.updateSettings { it.copy(hideOverlayWhenRunning = on) }

    fun setStopSchedule(s: StopSchedule) = AppData.updateSettings { it.copy(stopSchedule = s) }

    /** 界面进入前台时：若悬浮球已开启且有权限，确保服务在（重启 App 后悬浮球回来）。 */
    fun ensureServiceIfNeeded() {
        if (StartGate.blockReason(AppData.settings.value) == null && AppData.settings.value.overlayEnabled && checker.snapshot().overlayGranted) {
            RunForegroundService.ensureRunning(getApplication())
        }
    }

    fun acceptDisclaimer() = AppData.updateSettings { it.copy(acceptedDisclaimerVersion = Disclaimer.VERSION) }

    // ------------------------------------------------------------ 第 11 轮：今日进度

    val plan: StateFlow<com.pddhelper.autoswipe.automation.plan.DayPlan> = AppData.plan
    val runMode: StateFlow<SchedulerController.RunMode?> = SchedulerController.runMode

    private val _todayRows = MutableStateFlow<List<PlanRow>>(emptyList())
    /** 计划每一项的今日进度（计数器/目标、完成状态、健康度警告）。 */
    val todayRows: StateFlow<List<PlanRow>> = _todayRows.asStateFlow()

    private val _versionNotices = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    /** 目标 App 版本变化提示（包名, 文字）。 */
    val versionNotices: StateFlow<List<Pair<String, String>>> = _versionNotices.asStateFlow()

    fun refreshToday() {
        val ctx = getApplication<Application>()
        val rules = SchedulerController.ruleSet().first
        val progress = com.pddhelper.autoswipe.data.CounterPrefs.planProgress(ctx)
        val counters = com.pddhelper.autoswipe.data.CounterPrefs.counters(ctx)
        _todayRows.value = PlanRows.of(AppData.plan.value, rules, { progress.get(it) }, counters::get, SchedulerController::isRuleEnabled, SchedulerController::health)
    }

    private fun refreshVersions() {
        val rules = SchedulerController.ruleSet().first ?: return
        val used = (AppData.plan.value.enabledItems.mapNotNull { rules.byId(it.ruleId) } + rules.optIn.filter(SchedulerController::isRuleEnabled)).distinctBy { it.id }
        _versionNotices.value = SchedulerController.versionNotices(used)
    }

    fun acknowledgeVersion(pkg: String) {
        SchedulerController.acknowledgeVersion(pkg)
        _versionNotices.value = _versionNotices.value.filterNot { it.first == pkg }
    }

    init {
        // 计划改动、运行中计数/场景变化（RunContext 更新）时刷新今日进度
        viewModelScope.launch {
            combine(AppData.plan, AppData.settings, SchedulerController.runContext, RunStateHub.state) { _, _, _, _ -> }.collect { refreshToday() }
        }
    }

    fun refresh() {
        refreshTaskRules()
        refreshToday()
        refreshVersions()
        _permissions.value = checker.snapshot()
    }
}
