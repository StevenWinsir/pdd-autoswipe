package com.pddhelper.autoswipe.automation.action

import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotProvider
import com.pddhelper.autoswipe.automation.runner.RunBudget
import com.pddhelper.autoswipe.automation.runner.Wait
import com.pddhelper.autoswipe.automation.selector.SelectorEvaluator
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleAction
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.flow.StateFlow

/**
 * 一次场景动作序列的上下文：规则、本轮快照、重新采样的入口。
 * 序列里第一个需要看屏幕的动作用本轮快照；之后屏幕可能已经变了（点过、等过），每次重新采样。
 */
class ExecContext(
    val rule: Rule,
    snapshot: ScreenSnapshot,
    private val snapshots: SnapshotProvider,
) {
    private var current: ScreenSnapshot? = snapshot

    fun snapshot(): ScreenSnapshot = current ?: snapshots.capture().also { current = it }

    /** 动作改变了（或可能改变了）屏幕：下一个动作重新采样。 */
    fun invalidate() { current = null }
}

/**
 * 动作执行器（交接书 2.1 执行层）：按顺序执行一个场景的动作序列；任何一步没完成就停止本序列。
 * 第 7 轮：`swipeFeed` / `wait` / `back`；第 8 轮：`tap`（必经 [Clicker] → 安全闸门）/ `home` / `launch`。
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
    /** 点击入口（第 8 轮）；null = 本执行器不允许点击（tap 一律按"找不到目标"处理）。 */
    private val clicker: Clicker? = null,
) {
    suspend fun execute(actions: List<RuleAction>, budget: RunBudget, ctx: ExecContext? = null): ActionOutcome {
        for (a in actions) {
            val r = executeOne(a, budget, ctx)
            if (r != ActionOutcome.DONE) return r
        }
        return ActionOutcome.DONE
    }

    private suspend fun executeOne(a: RuleAction, budget: RunBudget, ctx: ExecContext?): ActionOutcome = when (a) {
        is RuleAction.SwipeFeed -> feeds(a.profile).round(budget).also { ctx?.invalidate() }
        is RuleAction.Wait -> {
            val ms = (random.uniform(a.minS, a.maxS) * 1000.0).toLong()
            log.log("wait ${ms}ms")
            budget.sleepRunning(ms, interruptible = true, countdown = false).toOutcome().also { ctx?.invalidate() }
        }
        RuleAction.Back -> global("back") { actuator.back() }.also { ctx?.invalidate() }
        RuleAction.Home -> global("home") { actuator.home() }.also { ctx?.invalidate() }
        RuleAction.Launch -> {
            val pkgs = ctx?.rule?.packages.orEmpty().filter { it != Rule.WILDCARD }
            if (pkgs.isEmpty()) ActionOutcome.NOT_FOUND
            else global("launch $pkgs") { actuator.launch(pkgs) }.also { ctx?.invalidate() }
        }
        is RuleAction.Tap -> tap(a, ctx)
    }

    private suspend fun tap(a: RuleAction.Tap, ctx: ExecContext?): ActionOutcome {
        if (state.value != RunState.Running) return ActionOutcome.INTERRUPTED
        val c = clicker
        if (ctx == null || c == null) return ActionOutcome.NOT_FOUND
        val snap = ctx.snapshot()
        val target = SelectorEvaluator.target(a.selector, snap, ctx.rule.defaults.capture)
        if (target == null) {
            log.log("tap target not found" + if (a.optional) " (optional, skipped)" else "")
            return if (a.optional) ActionOutcome.DONE else ActionOutcome.NOT_FOUND
        }
        val r = c.tap(target, snap, ctx.rule, "scene")
        ctx.invalidate()
        return if (r == TapOutcome.DONE) ActionOutcome.DONE else ActionOutcome.INTERRUPTED
    }

    private suspend fun global(name: String, op: suspend () -> Boolean): ActionOutcome {
        if (state.value != RunState.Running) return ActionOutcome.INTERRUPTED
        val ok = op()
        log.log("$name -> $ok")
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
