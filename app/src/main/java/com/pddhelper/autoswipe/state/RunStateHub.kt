package com.pddhelper.autoswipe.state

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 进程内全局状态中心（手动单例，项目小不上 Hilt）。
 * 所有入口调用 [dispatch] 发事件；状态变更用 CAS 循环保证并发安全。
 *
 * 初始状态为"异常：无障碍已断开"——在无障碍服务真正连上之前，一律视为未就绪，
 * 符合"不确定就不运行"的原则；连接后才进入"空闲"。
 */
object RunStateHub {
    private val _state = MutableStateFlow<RunState>(RunState.Error(FaultReason.ACCESSIBILITY_DISCONNECTED))
    val state: StateFlow<RunState> = _state.asStateFlow()

    /** @return 事件被接受并导致状态变化时为 true；非法流转返回 false，状态不变。 */
    fun dispatch(event: RunEvent): Boolean {
        while (true) {
            val current = _state.value
            val next = StateMachine.reduce(current, event) ?: return false
            if (_state.compareAndSet(current, next)) return true
        }
    }

    /** 仅供测试：重置到初始状态。 */
    internal fun resetForTest() {
        _state.value = RunState.Error(FaultReason.ACCESSIBILITY_DISCONNECTED)
    }
}
