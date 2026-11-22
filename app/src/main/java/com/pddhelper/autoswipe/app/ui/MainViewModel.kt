package com.pddhelper.autoswipe.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParams
import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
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

    /** 全局状态机状态，主界面只读订阅。 */
    val runState: StateFlow<RunState> = RunStateHub.state

    val schedulerStats: StateFlow<SchedulerStats> = SchedulerController.stats

    /** 临时调试开关（第 5 轮的方案/设置页上线后移除）：会话 2 分钟/休息 1 分钟；固定种子。 */
    private val _quickTest = MutableStateFlow(false)
    val quickTest: StateFlow<Boolean> = _quickTest.asStateFlow()
    private val _fixedSeed = MutableStateFlow(false)
    val fixedSeed: StateFlow<Boolean> = _fixedSeed.asStateFlow()

    private val _runMessage = MutableStateFlow<String?>(null)
    val runMessage: StateFlow<String?> = _runMessage.asStateFlow()

    fun setQuickTest(v: Boolean) { _quickTest.value = v }
    fun setFixedSeed(v: Boolean) { _fixedSeed.value = v }

    fun startRun() {
        var p = SchedulerParams()
        if (_quickTest.value) p = SchedulerParams.quickTest(p)
        if (_fixedSeed.value) p = p.copy(debugSeed = FIXED_SEED)
        _runMessage.value = SchedulerController.start(p)
    }

    fun stopRun() { _runMessage.value = null; SchedulerController.stop() }
    fun pauseRun() = SchedulerController.pause()
    fun resumeRun() = SchedulerController.resume()

    fun refresh() {
        _permissions.value = checker.snapshot()
    }

    private companion object {
        const val FIXED_SEED = 20260101L
    }
}
