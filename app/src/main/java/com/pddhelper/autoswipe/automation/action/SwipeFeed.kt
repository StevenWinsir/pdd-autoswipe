package com.pddhelper.autoswipe.automation.action

import com.pddhelper.autoswipe.automation.runner.RunBudget
import com.pddhelper.autoswipe.automation.runner.Wait
import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.Behavior
import com.pddhelper.autoswipe.engine.scheduler.DwellSampler
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParams
import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
import com.pddhelper.autoswipe.engine.scheduler.SwipeActuator
import com.pddhelper.autoswipe.engine.scheduler.SwipeKind
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** 动作（及一轮 swipeFeed）的执行结果。 */
enum class ActionOutcome {
    /** 动作完成（swipeFeed：停留 + 滑动完成）。 */
    DONE,

    /** 滑动没完成（暂停/出错），回到循环顶部重新等待。 */
    INTERRUPTED,

    /** 停留中会话到点：调用方应休息。 */
    SESSION_END,

    /** 停留中到达总运行上限：调用方应结束。 */
    TOTAL_END,

    /** 状态已是停止/空闲/异常。 */
    TERMINATED,

    /** 找不到 tap 的目标（第 8 轮）：本序列到此为止，引擎空转一个间隔后重新看屏幕（第 9 轮：持续找不到交给恢复阶梯）。 */
    NOT_FOUND,

    /** 第 9 轮：动作没有达到效果（tap.expect 落空、waitUntil 超时）：交给恢复阶梯（L1 返回）。 */
    RECOVER,

    /** 第 9 轮：`finishTask`（或 waitUntil 超时选择结束任务）：结束当前任务。 */
    FINISH_TASK,
}

/**
 * 内置动作 `swipeFeed`（第 7 轮从 v1 `Scheduler` 原样搬入）：一轮 = 抽偶发行为 → 停留 → 执行滑动。
 *
 * - 偶发行为：单次抽样 + 累计阈值，固定顺序 回看 → 长停留 → 短滑，同一轮只会是其中之一（2.2）。
 * - 停留：截断对数正态（[DwellSampler]，含"过于规律则重抽"），长停留在区间内均匀取值。
 * - 手势无法执行（null / 忙 / 被拒）最多试 3 次，仍不行自动暂停（"不确定就暂停"）。
 *
 * 状态（停留历史、随机数流）跨轮保留：同一次运行里，所有用同一方案的 swipeFeed 共用一个实例。
 */
class SwipeFeed(
    params: SchedulerParams,
    private val random: RandomSource,
    private val actuator: SwipeActuator,
    private val state: StateFlow<RunState>,
    private val dispatch: (RunEvent) -> Boolean,
    private val stats: MutableStateFlow<SchedulerStats>,
    private val log: SchedulerLog = SchedulerLog.NONE,
) {
    @Volatile
    var params: SchedulerParams = params
        private set

    private val sampler = DwellSampler(params, random)

    /**
     * 运行中切换方案：下一轮停留/偶发行为抽样起按新参数；已在进行的这一轮不受影响。
     */
    fun updateParams(p: SchedulerParams) {
        params = p
        sampler.p = p
    }

    /** 抽取本轮偶发行为：单次抽样 + 累计阈值，固定顺序 回看 → 长停留 → 短滑，各自频率恰为设定概率。 */
    fun rollBehavior(): Behavior {
        val p = params
        val u = random.uniform(0.0, 100.0)
        val a = p.revisitProb
        val b = a + p.longDwellProb
        val c = b + p.shortSwipeProb
        return when {
            u < a -> Behavior.REVISIT
            u < b -> Behavior.LONG_DWELL
            u < c -> Behavior.SHORT_SWIPE
            else -> Behavior.NORMAL
        }
    }

    /** 在"运行中"状态下调用：执行一轮 停留 → 滑动。 */
    suspend fun round(budget: RunBudget): ActionOutcome {
        val behavior = rollBehavior()
        val p = params
        val dwell = if (behavior == Behavior.LONG_DWELL) secToMs(random.uniform(p.longDwellS.min, p.longDwellS.max))
        else sampler.next()
        stats.update { it.copy(lastDwellMs = dwell) }
        log.log("dwell=${dwell}ms behavior=$behavior")

        when (budget.sleepRunning(dwell, interruptible = true)) {
            Wait.TERMINATED -> return ActionOutcome.TERMINATED
            Wait.TOTAL_END -> return ActionOutcome.TOTAL_END
            Wait.SESSION_END -> return ActionOutcome.SESSION_END
            Wait.DONE -> Unit
        }
        return if (perform(behavior, budget)) ActionOutcome.DONE else ActionOutcome.INTERRUPTED
    }

    /** @return false = 本轮中断（暂停/出错）；true = 本轮完成。 */
    private suspend fun perform(behavior: Behavior, budget: RunBudget): Boolean {
        when (behavior) {
            Behavior.NORMAL, Behavior.LONG_DWELL -> {
                if (!act(SwipeKind.NEXT)) return false
                if (behavior == Behavior.LONG_DWELL) stats.update { it.copy(longDwells = it.longDwells + 1) }
            }
            Behavior.REVISIT -> {
                if (!act(SwipeKind.BACK)) return false
                if (budget.sleepRunning(secToMs(random.uniform(params.revisitPauseS.min, params.revisitPauseS.max)), false) != Wait.DONE) return false
                if (!act(SwipeKind.NEXT)) return false
                stats.update { it.copy(revisits = it.revisits + 1) }
            }
            Behavior.SHORT_SWIPE -> {
                if (!act(SwipeKind.SHORT)) return false
                if (budget.sleepRunning(secToMs(random.uniform(params.shortRetryDelayS.min, params.shortRetryDelayS.max)), false) != Wait.DONE) return false
                if (!act(SwipeKind.NEXT)) return false
                stats.update { it.copy(shortSwipes = it.shortSwipes + 1) }
            }
        }
        return true
    }

    /**
     * 发一次手势。发之前再确认一次"运行中"，保证停止后不再有新手势。
     *
     * "没能发出去"（null / BUSY / 被拒）常是瞬时的（页面切换瞬间取不到窗口、上一个手势刚收尾等），
     * 所以最多尝试 [MAX_ATTEMPTS] 次、每次间隔 [RETRY_DELAY_MS]；仍不行才暂停（"不确定就暂停"）。
     * 重试期间状态一变（守卫已发出更具体的暂停原因、用户暂停/停止）立即放弃，不覆盖那个原因。
     * 手势一旦开始（含中途失败）不会重试：中途失败按"被取消"处理，避免连滑两个视频。
     */
    private suspend fun act(kind: SwipeKind): Boolean {
        var attempt = 0
        while (true) {
            if (state.value != RunState.Running) return false
            val result = actuator.swipe(kind)
            log.log("swipe $kind -> $result" + if (attempt > 0) " (attempt ${attempt + 1})" else "")
            when (result) {
                GestureResult.COMPLETED -> {
                    if (kind == SwipeKind.NEXT) stats.update { it.copy(swipes = it.swipes + 1) }
                    return true
                }
                GestureResult.CANCELLED -> {
                    dispatch(RunEvent.AutoPause(AutoPauseReason.GESTURE_CANCELLED))
                    return false
                }
                else -> { // null / BUSY / REJECTED
                    if (state.value != RunState.Running) return false
                    if (++attempt >= MAX_ATTEMPTS) {
                        dispatch(RunEvent.AutoPause(AutoPauseReason.GESTURE_UNAVAILABLE))
                        return false
                    }
                    withTimeoutOrNull(RETRY_DELAY_MS) { state.first { it != RunState.Running } }
                }
            }
        }
    }

    private fun secToMs(s: Double) = (s * 1000.0).toLong()

    companion object {
        const val MAX_ATTEMPTS = 3
        const val RETRY_DELAY_MS = 600L
    }
}
