package com.pddhelper.autoswipe.automation.runner

import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParams
import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** 一次"只在运行中计时"的等待结果。 */
enum class Wait { DONE, SESSION_END, TOTAL_END, TERMINATED }

/**
 * 一次运行的时间预算（第 7 轮从 v1 `Scheduler` 原样拆出，逻辑不变）：
 * 会话时长 / 休息 / 总运行上限，以及"只在运行中计时"的等待。
 *
 * - 计时：协程 delay 只负责"睡"，剩余时间永远用 [clock] 重算（系统休眠/时间调整不会错乱）。
 * - 会话时长只统计"运行中"时间；总运行上限统计"运行 + 休息"时间；暂停时间两者都不计。
 * - 随机数消耗顺序与 v1 完全一致（开始时抽会话时长；休息时抽休息时长；休息后抽新会话时长），
 *   保证固定种子下与 v1 产生相同的序列。
 *
 * [Scheduler]（v1 兼容入口）与 [AppRunner]（规则引擎）共用同一实现。
 */
class RunBudget(
    private val params: () -> SchedulerParams,
    private val random: RandomSource,
    private val clock: MonotonicClock,
    private val state: StateFlow<RunState>,
    private val dispatch: (RunEvent) -> Boolean,
    private val stats: MutableStateFlow<SchedulerStats>,
    private val log: SchedulerLog = SchedulerLog.NONE,
) {
    private var sessionDeadline = 0L
    private var totalDeadline = 0L
    private var startedAt = 0L

    /** 暂停与休息的累计时长（第 9 轮：任务预算只计运行中时间）。 */
    private var notRunningMs = 0L

    /** 正在暂停/休息的起点（第 11 轮：运行中别的协程读 [runningMs] 时扣掉进行中的这一段）。 */
    @Volatile
    private var idleSince: Long? = null

    private val _nextSwipeAtMs = MutableStateFlow<Long?>(null)

    /** 下一次滑动的预计时刻（单调时钟毫秒）；暂停/休息/空档时为 null。供悬浮窗倒计时（2.5）。 */
    val nextSwipeAtMs: StateFlow<Long?> get() = _nextSwipeAtMs

    /** 在"运行中"状态下、主循环开始前调用一次：定下总上限并开始第一个会话。 */
    fun start() {
        startedAt = clock.nowMs()
        totalDeadline = clock.nowMs() + minToMs(params().totalLimitMin)
        startSession()
    }

    private fun startSession() {
        val p = params()
        val len = minToMs(random.uniform(p.sessionMin.min, p.sessionMin.max))
        sessionDeadline = clock.nowMs() + len
        stats.update { it.copy(sessions = it.sessions + 1) }
        log.log("session start, length=${len}ms")
    }

    /** 会话到点：休息。@return false = 运行结束（到达总上限或被终止）。 */
    suspend fun rest(): Boolean {
        if (!dispatch(RunEvent.RestStarted)) return true // 状态已变（如暂停），回到循环顶部处理
        val p = params()
        val restMs = minToMs(random.uniform(p.restMin.min, p.restMin.max))
        stats.update { it.copy(rests = it.rests + 1) }
        log.log("rest start, length=${restMs}ms")
        val restStart = clock.nowMs()
        idleSince = restStart
        val restDeadline = restStart + restMs
        try {
            while (state.value == RunState.Resting) {
                val now = clock.nowMs()
                if (now >= totalDeadline) { finishTotal(); return false }
                if (now >= restDeadline) break
                val slice = minOf(restDeadline, totalDeadline) - now
                withTimeoutOrNull(slice) { state.first { it != RunState.Resting } }
            }
        } finally {
            notRunningMs += clock.nowMs() - restStart
            idleSince = null
        }
        if (state.value == RunState.Resting) dispatch(RunEvent.RestFinished)
        // 休息被暂停打断时也开新会话：休息的目的已达到，且暂停时长会被顺延计入
        startSession()
        return true
    }

    fun finishTotal() {
        log.log("total limit reached")
        dispatch(RunEvent.LimitReached)
    }

    /** 第 9 轮：规则的任务全部完成，结束本次运行（与到达总上限同一个状态事件）。 */
    fun finishTasks() {
        log.log("all tasks finished")
        dispatch(RunEvent.LimitReached)
    }

    /** 本次运行"运行中"的累计时长（不含暂停与休息），任务的分钟预算用它计时。 */
    fun runningMs(): Long {
        val now = clock.nowMs()
        return now - startedAt - notRunningMs - (idleSince?.let { now - it } ?: 0L)
    }

    /**
     * 等到状态为"运行中"。暂停期间挂起，并把会话/总上限的截止时间顺延暂停时长。
     * @return false = 状态已是停止/空闲/异常，本次运行应退出。
     */
    suspend fun awaitRunning(): Boolean {
        var pausedAt: Long? = null
        while (true) {
            when (val s = state.value) {
                RunState.Running -> {
                    pausedAt?.let {
                        val d = clock.nowMs() - it
                        sessionDeadline += d
                        totalDeadline += d
                        notRunningMs += d
                        idleSince = null
                    }
                    return true
                }
                is RunState.AutoPaused, RunState.ManualPaused, RunState.Resting -> {
                    if (pausedAt == null) pausedAt = clock.nowMs().also { if (idleSince == null) idleSince = it }
                    state.first { it != s }
                }
                else -> return false
            }
        }
    }

    /**
     * 只在"运行中"累计地睡 [ms]：暂停期间不计时，恢复后接着睡剩余部分；状态一变化立刻醒来。
     * [interruptible] 为 true 时，会话/总上限到点会提前返回；回看/补滑中的短等待不可被打断，
     * 以免停在"半个动作"中间。[countdown] 为 true 时把预计结束时刻发布到 [nextSwipeAtMs]
     * （停留等待用；引擎空转等待不显示倒计时）。
     */
    suspend fun sleepRunning(ms: Long, interruptible: Boolean, countdown: Boolean = interruptible): Wait {
        var remaining = ms
        while (remaining > 0) {
            if (!awaitRunning()) return Wait.TERMINATED
            val now = clock.nowMs()
            var slice = remaining
            if (interruptible) {
                if (now >= totalDeadline) return Wait.TOTAL_END
                if (now >= sessionDeadline) return Wait.SESSION_END
                slice = minOf(slice, totalDeadline - now, sessionDeadline - now)
            }
            if (countdown) _nextSwipeAtMs.value = now + remaining
            withTimeoutOrNull(slice) { state.first { it != RunState.Running } }
            remaining -= clock.nowMs() - now
            if (countdown) _nextSwipeAtMs.value = null
        }
        if (interruptible) {
            val now = clock.nowMs()
            if (now >= totalDeadline) return Wait.TOTAL_END
            if (now >= sessionDeadline) return Wait.SESSION_END
        }
        return Wait.DONE
    }

    private fun minToMs(min: Double) = (min * 60_000.0).toLong()
}
