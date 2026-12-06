package com.pddhelper.autoswipe.automation.action

import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.safety.ClickSafety
import com.pddhelper.autoswipe.automation.selector.TapTarget
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.flow.StateFlow

/** 一次点击的结果。 */
enum class TapOutcome {
    /** 已点击。 */
    DONE,

    /** 安全闸门拦截：没点，已自动暂停（SAFETY_BLOCKED / CLICK_RATE）。 */
    BLOCKED,

    /** 没能点（不在运行中、执行器失败）：失败时已按"无法执行手势"暂停。 */
    FAILED,
}

/**
 * 点击的唯一入口（场景的 tap 动作与弹窗拦截共用）：运行中确认 → [ClickSafety] → 执行器。
 * 被拦截时不点、写日志、通过 [onIssue] 把被拦截的文字交给悬浮窗/通知，并自动暂停。
 */
class Clicker(
    private val actuator: Actuator,
    private val safety: ClickSafety,
    private val state: StateFlow<RunState>,
    private val dispatch: (RunEvent) -> Boolean,
    private val log: SchedulerLog = SchedulerLog.NONE,
    private val onIssue: (String) -> Unit = {},
) {
    suspend fun tap(target: TapTarget, snapshot: ScreenSnapshot, rule: Rule, why: String): TapOutcome {
        if (state.value != RunState.Running) return TapOutcome.FAILED
        return when (val v = safety.check(target, snapshot, rule)) {
            is ClickSafety.Verdict.Blocked -> {
                log.log("tap BLOCKED ($why) reason=${v.reason} ${v.log}")
                onIssue(v.detail)
                dispatch(RunEvent.AutoPause(v.reason))
                TapOutcome.BLOCKED
            }
            is ClickSafety.Verdict.Approved -> {
                val ok = actuator.tap(v.tap)
                log.log("tap ($why) ${v.tap.label} -> $ok")
                if (ok) TapOutcome.DONE
                else {
                    // 不确定就暂停；状态已被守卫改成更具体的原因时不覆盖
                    if (state.value == RunState.Running) dispatch(RunEvent.AutoPause(AutoPauseReason.GESTURE_UNAVAILABLE))
                    TapOutcome.FAILED
                }
            }
        }
    }
}
