package com.pddhelper.autoswipe.state

/**
 * 状态机的"意图/事件"。悬浮窗、通知栏、主界面、守卫、调度器只发事件，
 * 由 [StateMachine] 统一裁决，禁止任何地方直接改状态（1.4）。
 */
sealed interface RunEvent {
    // —— 服务/权限（驱动 空闲 ⇄ 异常）——
    data object AccessibilityConnected : RunEvent
    data object AccessibilityDisconnected : RunEvent
    data object OverlayPermissionLost : RunEvent
    data object OverlayPermissionRestored : RunEvent

    // —— 用户意图 ——
    data object Start : RunEvent
    data object ManualPause : RunEvent
    data object ManualResume : RunEvent
    data object Stop : RunEvent
    /** 已停止 → 空闲（用户确认查看完统计后重置）。 */
    data object Reset : RunEvent

    // —— 守卫（第 4 轮）——
    data class AutoPause(val reason: AutoPauseReason) : RunEvent
    data object AutoResume : RunEvent

    // —— 调度器（第 3 轮）——
    data object RestStarted : RunEvent
    data object RestFinished : RunEvent
    /** 到达定时/总运行上限，等价于停止。 */
    data object LimitReached : RunEvent
}
