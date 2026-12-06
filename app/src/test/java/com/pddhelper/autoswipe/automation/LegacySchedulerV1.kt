package com.pddhelper.autoswipe.automation

import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.Behavior
import com.pddhelper.autoswipe.engine.scheduler.DwellSampler
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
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
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

// =====================================================================================================
// 冻结的对照基线：v1.1.0（提交 15e6c9d）的 engine/scheduler/Scheduler.kt，**逐字复制**，仅把类名改为
// LegacySchedulerV1。第 7 轮验收"固定种子下新引擎 swipeFeed 与 v1 Scheduler 的停留/偶发行为序列完全一致"
// 用它做参照。不要修改本文件——它的意义就在于不随新代码变化。
// =====================================================================================================

/**
 * 调度器（1.4 / 2.2）：停留 → 滑动 → 停留的随机节奏循环。
 *
 * - 只在状态为"运行中"时动作；暂停时挂起；停止/空闲/异常时退出 [run]。
 * - 所有状态变更通过 [dispatch] 发事件（休息开始/结束、到达上限、手势异常暂停），不直接改状态。
 * - 计时：协程 delay 只负责"睡"，剩余时间永远用 [clock] 重算（系统休眠/时间调整不会错乱）。
 * - 会话时长只统计"运行中"时间；总运行上限统计"运行 + 休息"时间；暂停时间两者都不计。
 * - 手势无法执行（null / 忙 / 被拒）一律自动暂停（"不确定就暂停"）。
 */
class LegacySchedulerV1(
    params: SchedulerParams,
    private val random: RandomSource,
    private val clock: MonotonicClock,
    private val actuator: SwipeActuator,
    private val state: StateFlow<RunState>,
    private val dispatch: (RunEvent) -> Boolean,
    private val log: SchedulerLog = SchedulerLog.NONE,
) {
    @Volatile
    private var params: SchedulerParams = params

    private val _stats = MutableStateFlow(SchedulerStats())
    val stats: StateFlow<SchedulerStats> = _stats.asStateFlow()

    private val sampler = DwellSampler(params, random)

    /** 下一次滑动的预计时刻（单调时钟毫秒）；暂停/休息/空档时为 null。供悬浮窗倒计时（2.5）。 */
    private val _nextSwipeAtMs = MutableStateFlow<Long?>(null)
    val nextSwipeAtMs: StateFlow<Long?> = _nextSwipeAtMs.asStateFlow()

    /**
     * 运行中切换方案：下一轮停留/偶发行为抽样起按新参数；已在进行的这一轮不受影响。
     * 会话/休息/总上限的截止时间已按旧参数定下，不重算。
     */
    fun updateParams(p: SchedulerParams) {
        params = p
        sampler.p = p
    }
    private var sessionDeadline = 0L
    private var totalDeadline = 0L

    private enum class Wait { DONE, SESSION_END, TOTAL_END, TERMINATED }

    /** 抽取本轮偶发行为：单次抽样 + 累计阈值，固定顺序 回看 → 长停留 → 短滑，各自频率恰为设定概率。 */
    internal fun rollBehavior(): Behavior {
        val u = random.uniform(0.0, 100.0)
        val a = params.revisitProb
        val b = a + params.longDwellProb
        val c = b + params.shortSwipeProb
        return when {
            u < a -> Behavior.REVISIT
            u < b -> Behavior.LONG_DWELL
            u < c -> Behavior.SHORT_SWIPE
            else -> Behavior.NORMAL
        }
    }

    /** 在"运行中"状态下调用；返回时状态已不再属于本次运行（停止/异常/上限）。 */
    suspend fun run() {
        totalDeadline = clock.nowMs() + minToMs(params.totalLimitMin)
        startSession()
        while (true) {
            if (!awaitRunning()) return
            val behavior = rollBehavior()
            val dwell = if (behavior == Behavior.LONG_DWELL) secToMs(random.uniform(params.longDwellS.min, params.longDwellS.max))
            else sampler.next()
            _stats.update { it.copy(lastDwellMs = dwell) }
            log.log("dwell=${dwell}ms behavior=$behavior")

            when (sleepRunning(dwell, interruptible = true)) {
                Wait.TERMINATED -> return
                Wait.TOTAL_END -> { finishTotal(); return }
                Wait.SESSION_END -> { if (!rest()) return; continue }
                Wait.DONE -> Unit
            }
            if (!perform(behavior)) continue
        }
    }

    /** @return false = 本轮中断（暂停/出错），回到循环顶部重新等待；true = 本轮完成。 */
    private suspend fun perform(behavior: Behavior): Boolean {
        when (behavior) {
            Behavior.NORMAL, Behavior.LONG_DWELL -> {
                if (!act(SwipeKind.NEXT)) return false
                if (behavior == Behavior.LONG_DWELL) _stats.update { it.copy(longDwells = it.longDwells + 1) }
            }
            Behavior.REVISIT -> {
                if (!act(SwipeKind.BACK)) return false
                if (sleepRunning(secToMs(random.uniform(params.revisitPauseS.min, params.revisitPauseS.max)), false) != Wait.DONE) return false
                if (!act(SwipeKind.NEXT)) return false
                _stats.update { it.copy(revisits = it.revisits + 1) }
            }
            Behavior.SHORT_SWIPE -> {
                if (!act(SwipeKind.SHORT)) return false
                if (sleepRunning(secToMs(random.uniform(params.shortRetryDelayS.min, params.shortRetryDelayS.max)), false) != Wait.DONE) return false
                if (!act(SwipeKind.NEXT)) return false
                _stats.update { it.copy(shortSwipes = it.shortSwipes + 1) }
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
                    if (kind == SwipeKind.NEXT) _stats.update { it.copy(swipes = it.swipes + 1) }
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

    private fun startSession() {
        val len = minToMs(random.uniform(params.sessionMin.min, params.sessionMin.max))
        sessionDeadline = clock.nowMs() + len
        _stats.update { it.copy(sessions = it.sessions + 1) }
        log.log("session start, length=${len}ms")
    }

    /** @return false = 运行结束（到达总上限或被终止）。 */
    private suspend fun rest(): Boolean {
        if (!dispatch(RunEvent.RestStarted)) return true // 状态已变（如暂停），回到循环顶部处理
        val restMs = minToMs(random.uniform(params.restMin.min, params.restMin.max))
        _stats.update { it.copy(rests = it.rests + 1) }
        log.log("rest start, length=${restMs}ms")
        val restDeadline = clock.nowMs() + restMs
        while (state.value == RunState.Resting) {
            val now = clock.nowMs()
            if (now >= totalDeadline) { finishTotal(); return false }
            if (now >= restDeadline) break
            val slice = minOf(restDeadline, totalDeadline) - now
            withTimeoutOrNull(slice) { state.first { it != RunState.Resting } }
        }
        if (state.value == RunState.Resting) dispatch(RunEvent.RestFinished)
        // 休息被暂停打断时也开新会话：休息的目的已达到，且暂停时长会被顺延计入
        startSession()
        return true
    }

    private fun finishTotal() {
        log.log("total limit reached")
        dispatch(RunEvent.LimitReached)
    }

    /**
     * 等到状态为"运行中"。暂停期间挂起，并把会话/总上限的截止时间顺延暂停时长。
     * @return false = 状态已是停止/空闲/异常，本次运行应退出。
     */
    private suspend fun awaitRunning(): Boolean {
        var pausedAt: Long? = null
        while (true) {
            when (val s = state.value) {
                RunState.Running -> {
                    pausedAt?.let {
                        val d = clock.nowMs() - it
                        sessionDeadline += d
                        totalDeadline += d
                    }
                    return true
                }
                is RunState.AutoPaused, RunState.ManualPaused, RunState.Resting -> {
                    if (pausedAt == null) pausedAt = clock.nowMs()
                    state.first { it != s }
                }
                else -> return false
            }
        }
    }

    /**
     * 只在"运行中"累计地睡 [ms]：暂停期间不计时，恢复后接着睡剩余部分；状态一变化立刻醒来。
     * [interruptible] 为 true 时，会话/总上限到点会提前返回；回看/补滑中的短等待不可被打断，
     * 以免停在"半个动作"中间。
     */
    private suspend fun sleepRunning(ms: Long, interruptible: Boolean): Wait {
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
            if (interruptible) _nextSwipeAtMs.value = now + remaining
            withTimeoutOrNull(slice) { state.first { it != RunState.Running } }
            remaining -= clock.nowMs() - now
            if (interruptible) _nextSwipeAtMs.value = null
        }
        if (interruptible) {
            val now = clock.nowMs()
            if (now >= totalDeadline) return Wait.TOTAL_END
            if (now >= sessionDeadline) return Wait.SESSION_END
        }
        return Wait.DONE
    }

    private fun minToMs(min: Double) = (min * 60_000.0).toLong()
    private fun secToMs(s: Double) = (s * 1000.0).toLong()

    private companion object {
        const val MAX_ATTEMPTS = 3
        const val RETRY_DELAY_MS = 600L
    }
}
