package com.pddhelper.autoswipe.guard

import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/** 环境采样（Android 实现在 service/accessibility，测试里用假的）。 */
fun interface GuardEnvironment {
    fun capture(): GuardSnapshot
}

/** 页面类暂停时的提醒（震动）。 */
fun interface GuardAlert {
    fun alert(reason: AutoPauseReason)

    companion object { val NONE = GuardAlert { } }
}

/**
 * 安全守卫（1.4 / 2.3 / 2.4）。只发 AutoPause / AutoResume 事件，状态由状态机裁决：
 * - 运行中且条件不满足 → AutoPause(原因)；自动暂停中原因变了 → 更新原因。
 * - 自动暂停中，条件连续 N 次满足且用户介入暂停期已过 → AutoResume。
 * - 手动暂停/休息中不碰：状态机本身拒绝对它们的自动事件，因此手动暂停不会被自动恢复。
 * - "无法执行手势"、"安全闸门已拦截"、"点击过于频繁"（[AutoPauseReason.sticky]）的暂停不自动恢复，也不被别的原因覆盖：交给用户。
 * - 自动暂停中只做轻量采样；手动暂停/休息/其它状态完全不采样，省 CPU。
 */
class GuardController(
    private val config: GuardConfig,
    private val env: GuardEnvironment,
    private val clock: MonotonicClock,
    private val random: RandomSource,
    private val state: StateFlow<RunState>,
    private val dispatch: (RunEvent) -> Boolean,
    private val alert: GuardAlert = GuardAlert.NONE,
    /** 第 9 轮：前台包名的规则是否允许横屏（有 allowLandscape 的场景）。 */
    private val landscapeAllowed: (String?) -> Boolean = { false },
) {
    private var holdUntilMs = Long.MIN_VALUE

    /** 恢复阶梯 L3 回桌面重启目标 App 期间：前台是桌面属于预期，不按"离开 App"暂停。 */
    @Volatile
    private var leaveOkUntilMs = Long.MIN_VALUE

    /** 接下来 [ms] 毫秒内前台离开目标 App（回桌面再拉起）是引擎自己做的，不暂停。 */
    fun expectLeave(ms: Long) { leaveOkUntilMs = clock.nowMs() + ms }

    private fun evaluate(): GuardVerdict {
        val raw = env.capture()
        val snap = if (raw.landscape) raw.copy(landscapeAllowed = landscapeAllowed(raw.foregroundPackage)) else raw
        val v = GuardEvaluator.evaluate(snap, config)
        if (v is GuardVerdict.Pause && v.reason == AutoPauseReason.LEFT_APP && clock.nowMs() < leaveOkUntilMs) return GuardVerdict.Ok
        return v
    }
    private var okStreak = 0
    private var prevHoldPause = false
    private var unknownStreak = 0

    /** 循环到状态不再属于本次运行（停止/空闲/异常）为止。 */
    suspend fun run() {
        while (true) {
            when (state.value) {
                RunState.Stopped, RunState.Idle, is RunState.Error -> return
                else -> tick()
            }
            delay(config.tickMs)
        }
    }

    /** 检测到用户介入（触摸/滚动，2.4）：暂停 8～15 s，之后无新操作才恢复；介入期间再次操作会顺延。 */
    @Synchronized
    fun onUserIntervention() {
        val s = state.value
        val holdPaused = s is RunState.AutoPaused && s.reason in HOLD_REASONS
        if (s != RunState.Running && !holdPaused) return
        holdUntilMs = clock.nowMs() + randomHoldMs()
        okStreak = 0
        if (s == RunState.Running) dispatch(RunEvent.AutoPause(AutoPauseReason.USER_TOUCH))
    }

    /**
     * 每次滑动前的最终确认：此刻重新采样，且不在介入暂停期内。不通过则立即发自动暂停。
     * @return true = 可以滑。
     */
    @Synchronized
    fun preSwipeCheck(): Boolean {
        if (clock.nowMs() < holdUntilMs) {
            // 介入暂停期内不滑。若状态还是"运行中"（如用户在暂停期内手动点了"继续"），必须真的暂停，
            // 否则调度器会把这次"没滑"误记成"无法执行手势"，并且永远不会自动恢复。
            if (state.value == RunState.Running) dispatch(RunEvent.AutoPause(AutoPauseReason.USER_TOUCH))
            return false
        }
        val verdict = evaluate()
        if (verdict is GuardVerdict.Pause) {
            pauseFor(verdict.reason)
            return false
        }
        return true
    }

    @Synchronized
    internal fun tick() {
        val s = state.value
        val paused = s as? RunState.AutoPaused
        if (s != RunState.Running && paused == null) {
            okStreak = 0
            prevHoldPause = false
            return
        }
        // 手势被取消等"别处发起"的介入型暂停：刚进入时开始计暂停期
        val holdPause = paused?.reason in HOLD_REASONS
        if (holdPause && !prevHoldPause && holdUntilMs <= clock.nowMs()) holdUntilMs = clock.nowMs() + randomHoldMs()
        prevHoldPause = holdPause

        when (val verdict = evaluate()) {
            is GuardVerdict.Pause -> {
                okStreak = 0
                // “页面未识别”常是翻页动画/加载瞬间的一次性采样，连续几次都认不出才暂停（其他原因仍立即暂停）
                if (verdict.reason == AutoPauseReason.NOT_VIDEO_PAGE && s == RunState.Running) {
                    if (++unknownStreak < UNKNOWN_DEBOUNCE_TICKS) return
                } else {
                    unknownStreak = 0
                }
                pauseFor(verdict.reason)
            }
            GuardVerdict.Ok -> {
                unknownStreak = 0
                if (paused == null || paused.reason.sticky) return
                if (clock.nowMs() < holdUntilMs) { okStreak = 0; return }
                if (++okStreak >= config.resumeStableTicks) {
                    okStreak = 0
                    dispatch(RunEvent.AutoResume)
                }
            }
        }
    }

    private fun pauseFor(reason: AutoPauseReason) {
        val s = state.value
        val changed = when {
            s == RunState.Running -> dispatch(RunEvent.AutoPause(reason))
            s is RunState.AutoPaused && s.reason != reason && !s.reason.sticky ->
                dispatch(RunEvent.AutoPause(reason))
            else -> false
        }
        if (changed && GuardEvaluator.needsAlert(reason)) alert.alert(reason)
    }

    private fun randomHoldMs(): Long =
        (random.uniform(config.interventionHoldS.min, config.interventionHoldS.max) * 1000).toLong()

    private companion object {
        val HOLD_REASONS = setOf(AutoPauseReason.USER_TOUCH, AutoPauseReason.GESTURE_CANCELLED)
        const val UNKNOWN_DEBOUNCE_TICKS = 3
    }
}
