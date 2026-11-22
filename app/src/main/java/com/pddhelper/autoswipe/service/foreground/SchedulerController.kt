package com.pddhelper.autoswipe.service.foreground

import android.os.SystemClock
import android.util.Log
import com.pddhelper.autoswipe.engine.gesture.GestureGenerator
import com.pddhelper.autoswipe.engine.gesture.GestureParams
import com.pddhelper.autoswipe.engine.gesture.GestureParamsValidator
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.engine.scheduler.Scheduler
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParams
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParamsValidator
import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
import com.pddhelper.autoswipe.engine.scheduler.SwipePlanner
import com.pddhelper.autoswipe.service.accessibility.AccessibilitySwipeActuator
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.RunStateHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 进程级调度控制器：把状态机、调度器、真实执行器接起来，供主界面（第 3 轮临时按钮）
 * 和之后的悬浮窗/通知（第 5 轮）调用。入口只发"意图"事件，状态仍由状态机裁决。
 * 生命周期独立于界面：Activity 关闭不影响运行。
 */
object SchedulerController {
    private const val TAG = "PddScheduler"

    /** 临时：点开始后留给用户切到拼多多的时间；第 4 轮前台检测上线后应删除。 */
    const val START_DELAY_MS = 5_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    private val _stats = MutableStateFlow(SchedulerStats())
    val stats: StateFlow<SchedulerStats> = _stats.asStateFlow()

    private val clock = MonotonicClock { SystemClock.elapsedRealtime() }

    /** @return null = 已开始；否则为不能开始的原因（界面直接展示）。 */
    @Synchronized
    fun start(params: SchedulerParams, gestureParams: GestureParams = GestureParams()): String? {
        val errors = SchedulerParamsValidator.validate(params) + GestureParamsValidator.validate(gestureParams)
        if (errors.isNotEmpty()) return errors.first().message
        if (job?.isActive == true) return "已在运行"
        if (RunStateHub.state.value == RunState.Stopped) RunStateHub.dispatch(RunEvent.Reset)
        if (!RunStateHub.dispatch(RunEvent.Start)) return "当前状态不能开始：${RunStateHub.state.value}"

        val seed = params.debugSeed
        val random = if (seed != null) RandomSource.withSeed(seed) else RandomSource.create()
        val planner = SwipePlanner(GestureGenerator(random), gestureParams, params.shortSwipeDistance)
        val scheduler = Scheduler(
            params = params,
            random = random,
            clock = clock,
            actuator = AccessibilitySwipeActuator(planner),
            state = RunStateHub.state,
            dispatch = RunStateHub::dispatch,
            log = { Log.d(TAG, it) },
        )
        _stats.value = SchedulerStats()
        job = scope.launch {
            val forward = launch { scheduler.stats.collect { _stats.value = it } }
            try {
                delay(START_DELAY_MS)
                scheduler.run()
            } finally {
                forward.cancel()
                _stats.value = scheduler.stats.value
            }
        }
        return null
    }

    /** 先发停止意图，再取消协程：之后不会再有新手势发出（已在途的手势最多再走完一段，< 1 秒）。 */
    @Synchronized
    fun stop() {
        RunStateHub.dispatch(RunEvent.Stop)
        job?.cancel()
        job = null
    }

    fun pause() { RunStateHub.dispatch(RunEvent.ManualPause) }
    fun resume() { RunStateHub.dispatch(RunEvent.ManualResume) }
}
