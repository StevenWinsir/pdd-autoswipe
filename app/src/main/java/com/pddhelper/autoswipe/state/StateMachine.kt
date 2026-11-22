package com.pddhelper.autoswipe.state

import com.pddhelper.autoswipe.state.RunState.AutoPaused
import com.pddhelper.autoswipe.state.RunState.Error
import com.pddhelper.autoswipe.state.RunState.Idle
import com.pddhelper.autoswipe.state.RunState.ManualPaused
import com.pddhelper.autoswipe.state.RunState.Resting
import com.pddhelper.autoswipe.state.RunState.Running
import com.pddhelper.autoswipe.state.RunState.Stopped

/**
 * 纯逻辑状态机：给定当前状态和事件，返回新状态；非法流转返回 null（被拒绝，状态不变）。
 *
 * 关键规则：
 * - 异常优先：任何非异常状态收到"无障碍断开/悬浮窗丢失"都进入异常。
 * - 异常恢复只回到"空闲"，**不自动恢复运行**，由用户重新确认（第 6 轮亦要求）。
 * - 手动暂停只能由 [RunEvent.ManualResume] 恢复；守卫的自动暂停/自动恢复对其无效。
 * - 自动恢复只对自动暂停有效。
 * - 不确定时倾向暂停：自动暂停可在运行中和休息中之外的状态被拒绝，但永不"误继续"。
 */
object StateMachine {

    fun reduce(state: RunState, event: RunEvent): RunState? = when (event) {
        // ---------- 服务/权限 ----------
        RunEvent.AccessibilityDisconnected -> when (state) {
            is Error -> if (state.reason == FaultReason.ACCESSIBILITY_DISCONNECTED) null
            else Error(FaultReason.ACCESSIBILITY_DISCONNECTED) // 升级：无障碍断开比悬浮窗丢失更根本
            else -> Error(FaultReason.ACCESSIBILITY_DISCONNECTED)
        }
        RunEvent.AccessibilityConnected ->
            if (state is Error && state.reason == FaultReason.ACCESSIBILITY_DISCONNECTED) Idle else null

        RunEvent.OverlayPermissionLost ->
            if (state is Error) null else Error(FaultReason.OVERLAY_PERMISSION_LOST)
        RunEvent.OverlayPermissionRestored ->
            if (state is Error && state.reason == FaultReason.OVERLAY_PERMISSION_LOST) Idle else null

        // ---------- 用户意图 ----------
        RunEvent.Start -> if (state == Idle) Running else null
        RunEvent.ManualPause -> when (state) {
            Running, is AutoPaused, Resting -> ManualPaused
            else -> null
        }
        RunEvent.ManualResume -> if (state == ManualPaused) Running else null
        RunEvent.Stop, RunEvent.LimitReached -> when (state) {
            Running, is AutoPaused, ManualPaused, Resting -> Stopped
            else -> null
        }
        RunEvent.Reset -> if (state == Stopped) Idle else null

        // ---------- 守卫 ----------
        is RunEvent.AutoPause -> when (state) {
            Running -> AutoPaused(event.reason)
            is AutoPaused -> if (state.reason == event.reason) null else AutoPaused(event.reason) // 更新原因
            else -> null // 手动暂停/休息/空闲/停止/异常：不受自动暂停影响
        }
        RunEvent.AutoResume -> if (state is AutoPaused) Running else null

        // ---------- 调度器 ----------
        RunEvent.RestStarted -> if (state == Running) Resting else null
        RunEvent.RestFinished -> if (state == Resting) Running else null
    }
}
