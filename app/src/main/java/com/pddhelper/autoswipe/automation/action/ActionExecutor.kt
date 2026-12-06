package com.pddhelper.autoswipe.automation.action

import com.pddhelper.autoswipe.automation.runner.RunBudget
import com.pddhelper.autoswipe.automation.runner.Wait
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.rules.RuleAction
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.flow.StateFlow

/**
 * 动作执行器（交接书 2.1 执行层）：按顺序执行一个场景的动作序列；任何一步没完成就停止本序列。
 * 第 7 轮实现 `swipeFeed` / `wait` / `back`；点击类动作在第 8 轮加入，届时必经安全闸门。
 */
class ActionExecutor(
    /** 方案名 → swipeFeed 实例（null = 当前方案）。同一方案在一次运行里复用同一实例，停留历史与随机流跨轮保留。 */
    private val feeds: (profile: String?) -> SwipeFeed,
    private val actuator: Actuator,
    /** `wait` 等引擎自身的随机等待（与 swipeFeed 的随机流分开，不影响上滑节奏的可复现性）。 */
    private val random: RandomSource,
    private val state: StateFlow<RunState>,
    private val dispatch: (RunEvent) -> Boolean,
    private val log: SchedulerLog = SchedulerLog.NONE,
) {
    suspend fun execute(actions: List<RuleAction>, budget: RunBudget): ActionOutcome {
        for (a in actions) {
            val r = executeOne(a, budget)
            if (r != ActionOutcome.DONE) return r
        }
        return ActionOutcome.DONE
    }

    private suspend fun executeOne(a: RuleAction, budget: RunBudget): ActionOutcome = when (a) {
        is RuleAction.SwipeFeed -> feeds(a.profile).round(budget)
        is RuleAction.Wait -> {
            val ms = (random.uniform(a.minS, a.maxS) * 1000.0).toLong()
            log.log("wait ${ms}ms")
            budget.sleepRunning(ms, interruptible = true, countdown = false).toOutcome()
        }
        RuleAction.Back -> back()
    }

    private suspend fun back(): ActionOutcome {
        if (state.value != RunState.Running) return ActionOutcome.INTERRUPTED
        val ok = actuator.back()
        log.log("back -> $ok")
        if (ok) return ActionOutcome.DONE
        // 不确定就暂停；状态已被守卫改成更具体的原因时不覆盖
        if (state.value == RunState.Running) dispatch(RunEvent.AutoPause(AutoPauseReason.GESTURE_UNAVAILABLE))
        return ActionOutcome.INTERRUPTED
    }

    private fun Wait.toOutcome() = when (this) {
        Wait.DONE -> ActionOutcome.DONE
        Wait.SESSION_END -> ActionOutcome.SESSION_END
        Wait.TOTAL_END -> ActionOutcome.TOTAL_END
        Wait.TERMINATED -> ActionOutcome.TERMINATED
    }
}
