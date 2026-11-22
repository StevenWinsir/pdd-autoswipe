package com.pddhelper.autoswipe.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pddhelper.autoswipe.engine.gesture.GestureGenerator
import com.pddhelper.autoswipe.engine.gesture.GestureParams
import com.pddhelper.autoswipe.engine.gesture.GestureParamsValidator
import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.gesture.ParamError
import com.pddhelper.autoswipe.engine.gesture.ScreenArea
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.overlay.OverlayZones
import com.pddhelper.autoswipe.service.accessibility.ScreenAreaResolver
import com.pddhelper.autoswipe.service.accessibility.SwipeAccessibilityService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class GestureTestUiState(
    val params: GestureParams = GestureParams(),
    val errors: List<ParamError> = emptyList(),
    val busy: Boolean = false,
    val message: String = "就绪",
    /** 连续执行进度，如 "12/50"；非连续时为空。 */
    val progress: String = "",
)

/**
 * 手势测试页逻辑。参数只保存在内存（持久化与方案管理是第 5 轮的任务）。
 * 这里的"连续 50 次"只用固定的短间隔，真正的停留时长调度是第 3 轮。
 */
class GestureTestViewModel : ViewModel() {
    private val random = RandomSource.create()
    private val generator = GestureGenerator(random)
    private val _ui = MutableStateFlow(GestureTestUiState())
    val ui: StateFlow<GestureTestUiState> = _ui.asStateFlow()
    private var job: Job? = null

    fun updateParams(p: GestureParams) {
        _ui.update { it.copy(params = p, errors = GestureParamsValidator.validate(p)) }
    }

    fun resetParams() = updateParams(GestureParams())

    /** 在测试页画布上执行一次。[area] 由画布的屏幕坐标提供。 */
    fun runOnce(area: () -> ScreenArea?) = launchJob {
        val r = executeOne(area())
        setMessage(describe(r))
    }

    /** 在测试页画布上连续执行 [count] 次。 */
    fun runBatch(count: Int, area: () -> ScreenArea?) = launchJob {
        var done = 0
        while (done < count) {
            _ui.update { it.copy(progress = "${done + 1}/$count") }
            val r = executeOne(area())
            if (r == null || r == GestureResult.BUSY || r == GestureResult.REJECTED) {
                setMessage("连续执行中断：${describe(r)}")
                return@launchJob
            }
            done++
            delay(random.uniformInt(350, 800).toLong())
        }
        setMessage("连续执行完成：$count 次")
    }

    /** 倒计时后在"当前前台应用"上执行一次（用于真机拼多多验证）。用户需在倒计时内切到目标页面。 */
    fun runOnForeground(delaySec: Int) = launchJob {
        for (s in delaySec downTo 1) {
            setMessage("${s} 秒后在前台应用执行一次，请立即切换到目标页面")
            delay(1000)
        }
        val svc = SwipeAccessibilityService.instance
        val area = svc?.let { ScreenAreaResolver.resolve(it) }
        setMessage(describe(executeOne(area)))
    }

    fun stop() {
        job?.cancel()
        setMessage("已停止")
    }

    private suspend fun executeOne(area: ScreenArea?): GestureResult? {
        val svc = SwipeAccessibilityService.instance ?: run { setMessage("无障碍服务未连接"); return null }
        if (area == null) return null
        val plan = generator.generate(_ui.value.params, area, OverlayZones.zones()) ?: return null
        return svc.gestureDispatcher.dispatch(plan)
    }

    private fun describe(r: GestureResult?) = when (r) {
        GestureResult.COMPLETED -> "完成"
        GestureResult.CANCELLED -> "被取消（已记录）"
        GestureResult.BUSY -> "上一个手势尚未结束，已拒绝"
        GestureResult.REJECTED -> "系统拒绝分发手势"
        null -> "未执行：服务未连接、区域未知或避不开禁区（不确定就不滑）"
    }

    private fun launchJob(block: suspend () -> Unit) {
        if (job?.isActive == true) return
        _ui.update { it.copy(busy = true, progress = "") }
        job = viewModelScope.launch {
            try {
                block()
            } finally {
                _ui.update { it.copy(busy = false, progress = "") }
            }
        }
    }

    private fun setMessage(m: String) = _ui.update { it.copy(message = m) }
}
