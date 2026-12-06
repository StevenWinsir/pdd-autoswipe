package com.pddhelper.autoswipe.engine.scheduler

import com.pddhelper.autoswipe.automation.action.ActionOutcome
import com.pddhelper.autoswipe.automation.action.SwipeFeed
import com.pddhelper.autoswipe.automation.runner.RunBudget
import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 单调时钟（2.2）：计算剩余时间一律以它为准，不用墙上时间；Android 实现见 `elapsedRealtime`。 */
fun interface MonotonicClock {
    fun nowMs(): Long
}

/**
 * 执行一次滑动。返回 null 表示"没法执行"（无服务、取不到区域、生成失败等），调度器会暂停。
 * 第 7 轮起它是通用执行器 `automation.action.Actuator` 的滑动部分。
 */
fun interface SwipeActuator {
    suspend fun swipe(kind: SwipeKind): GestureResult?
}

/** 一轮的偶发行为。同一轮只会是其中之一（2.2）。 */
enum class Behavior { NORMAL, REVISIT, LONG_DWELL, SHORT_SWIPE }

data class SchedulerStats(
    val swipes: Int = 0,
    val revisits: Int = 0,
    val longDwells: Int = 0,
    val shortSwipes: Int = 0,
    val sessions: Int = 0,
    val rests: Int = 0,
    val lastDwellMs: Long = 0,
)

/** 调度过程的可观察事件（调试日志用）。 */
fun interface SchedulerLog {
    fun log(message: String)

    companion object {
        val NONE = SchedulerLog { }
    }
}

/**
 * 调度器（1.4 / 2.2）：停留 → 滑动 → 停留的随机节奏循环（v1 兼容入口）。
 *
 * 第 7 轮起它只是两块共享实现的组合：时间预算 [RunBudget]（会话/休息/总上限、只在运行中计时）
 * 与内置动作 [SwipeFeed]（停留 + 偶发行为 + 手势重试）。正式运行改由规则引擎 `AppRunner` 驱动，
 * 用的是同样两块实现；本类保留给 v1 单测与"固定种子对照"使用。
 *
 * - 只在状态为"运行中"时动作；暂停时挂起；停止/空闲/异常时退出 [run]。
 * - 所有状态变更通过 dispatch 发事件（休息开始/结束、到达上限、手势异常暂停），不直接改状态。
 */
class Scheduler(
    params: SchedulerParams,
    random: RandomSource,
    clock: MonotonicClock,
    actuator: SwipeActuator,
    state: StateFlow<RunState>,
    dispatch: (RunEvent) -> Boolean,
    log: SchedulerLog = SchedulerLog.NONE,
) {
    private val _stats = MutableStateFlow(SchedulerStats())
    val stats: StateFlow<SchedulerStats> = _stats.asStateFlow()

    private val feed = SwipeFeed(params, random, actuator, state, dispatch, _stats, log)
    private val budget = RunBudget({ feed.params }, random, clock, state, dispatch, _stats, log)

    /** 下一次滑动的预计时刻（单调时钟毫秒）；暂停/休息/空档时为 null。供悬浮窗倒计时（2.5）。 */
    val nextSwipeAtMs: StateFlow<Long?> get() = budget.nextSwipeAtMs

    /**
     * 运行中切换方案：下一轮停留/偶发行为抽样起按新参数；已在进行的这一轮不受影响。
     * 会话/休息/总上限的截止时间已按旧参数定下，不重算。
     */
    fun updateParams(p: SchedulerParams) = feed.updateParams(p)

    /** 抽取本轮偶发行为（见 [SwipeFeed.rollBehavior]）。 */
    internal fun rollBehavior(): Behavior = feed.rollBehavior()

    /** 在"运行中"状态下调用；返回时状态已不再属于本次运行（停止/异常/上限）。 */
    suspend fun run() {
        budget.start()
        while (true) {
            if (!budget.awaitRunning()) return
            when (feed.round(budget)) {
                ActionOutcome.TERMINATED -> return
                ActionOutcome.TOTAL_END -> { budget.finishTotal(); return }
                ActionOutcome.SESSION_END -> { if (!budget.rest()) return }
                ActionOutcome.DONE, ActionOutcome.INTERRUPTED, ActionOutcome.NOT_FOUND, ActionOutcome.RECOVER, ActionOutcome.FINISH_TASK -> Unit
            }
        }
    }
}
