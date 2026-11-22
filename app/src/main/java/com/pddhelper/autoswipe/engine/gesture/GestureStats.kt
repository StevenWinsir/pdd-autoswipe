package com.pddhelper.autoswipe.engine.gesture

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 手势执行结果。 */
enum class GestureResult {
    /** 系统回调"完成"。 */
    COMPLETED,

    /** 系统回调"被取消"（多为用户触摸或系统打断，2.1 / 2.4）。 */
    CANCELLED,

    /** 已有手势在执行，本次被拒绝（同一时间只允许一个）。 */
    BUSY,

    /** 系统拒绝分发（服务未连接、坐标非法等）。 */
    REJECTED,
}

data class GestureCounters(
    val completed: Int = 0,
    val cancelled: Int = 0,
    val busy: Int = 0,
    val rejected: Int = 0,
    val last: GestureResult? = null,
)

/** 进程内手势计数（第 6 轮会并入运行统计；这里先满足"取消回调要记录"）。 */
object GestureStats {
    private val _counters = MutableStateFlow(GestureCounters())
    val counters: StateFlow<GestureCounters> = _counters.asStateFlow()

    fun record(result: GestureResult) = _counters.update {
        when (result) {
            GestureResult.COMPLETED -> it.copy(completed = it.completed + 1, last = result)
            GestureResult.CANCELLED -> it.copy(cancelled = it.cancelled + 1, last = result)
            GestureResult.BUSY -> it.copy(busy = it.busy + 1, last = result)
            GestureResult.REJECTED -> it.copy(rejected = it.rejected + 1, last = result)
        }
    }

    fun reset() {
        _counters.value = GestureCounters()
    }
}
