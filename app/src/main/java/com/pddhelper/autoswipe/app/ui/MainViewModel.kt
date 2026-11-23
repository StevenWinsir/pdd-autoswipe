package com.pddhelper.autoswipe.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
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

    fun setLenientPageCheck(on: Boolean) = AppData.updateSettings { it.copy(lenientPageCheck = on) }

    fun setHideOverlayWhenRunning(on: Boolean) = AppData.updateSettings { it.copy(hideOverlayWhenRunning = on) }

    fun setStopSchedule(s: StopSchedule) = AppData.updateSettings { it.copy(stopSchedule = s) }

    /** 界面进入前台时：若悬浮球已开启且有权限，确保服务在（重启 App 后悬浮球回来）。 */
    fun ensureServiceIfNeeded() {
        if (StartGate.blockReason(AppData.settings.value) == null && AppData.settings.value.overlayEnabled && checker.snapshot().overlayGranted) {
            RunForegroundService.ensureRunning(getApplication())
        }
    }

    fun acceptDisclaimer() = AppData.updateSettings { it.copy(acceptedDisclaimerVersion = Disclaimer.VERSION) }

    fun refresh() {
        _permissions.value = checker.snapshot()
    }
}
