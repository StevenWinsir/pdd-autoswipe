package com.pddhelper.autoswipe.automation.runner

import com.pddhelper.autoswipe.automation.action.ActionExecutor
import com.pddhelper.autoswipe.automation.action.ActionOutcome
import com.pddhelper.autoswipe.automation.action.ExecContext
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotProvider
import com.pddhelper.autoswipe.automation.popup.PopupInterceptor
import com.pddhelper.autoswipe.automation.popup.PopupOutcome
import com.pddhelper.autoswipe.automation.recovery.Recovery
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.automation.scene.SceneMatcher
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleSet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 当前运行到哪儿了（交接书 2.13）：规则 · 任务 · 场景。第 9 轮起在悬浮窗/通知显示。 */
data class RunContext(
    val ruleId: String? = null,
    val ruleName: String? = null,
    val taskId: String? = null,
    /** null = 未知场景（或前台不是任何规则的目标）。 */
    val sceneId: String? = null,
)

/**
 * 单 App 场景循环（交接书 2.1 运行层 / 2.2）。每一轮固定顺序：
 * 1. 闸门：全局状态不是"运行中"就挂起（暂停时间不计入会话/总上限）；
 * 2. 采集快照（前台包名、Activity；节点树按需采集）；
 * 3. 前台检查：选不到规则 → 恢复阶梯（本轮空实现）并空转；
 * 4. 弹窗拦截第 1 层：App 专属弹窗（第 8 轮），命中即处理、本轮结束；
 * 5. 场景识别：取优先级最高的命中，歧义写日志；
 *    之后是弹窗拦截第 2、3 层与未知弹窗（全局弹窗库 →"×"启发式），本轮场景自己会点击时让路；
 * 6. 执行场景动作（swipeFeed 的停留就在这里，长动作期间仍受闸门约束；tap 找不到目标则空转一个间隔）；
 * 7. 喂看门狗（本轮空实现）。
 *
 * 规则按前台包名逐轮选取（第 7 轮的"只跑当前 App"）：用户在运行中从抖音切到拼多多，下一轮就换成拼多多规则，
 * 与 v1.1 一样。动作执行完后立即进入下一轮（swipeFeed 的停留就是节奏），只有空转时才等待
 * `defaults.tickMs`（默认 500～900 ms）——因此用内置规则时，上滑节奏与 v1 `Scheduler` 逐毫秒一致。
 */
class AppRunner(
    private val rules: RuleSet,
    private val snapshots: SnapshotProvider,
    /** v1.1 守卫的"视频 App"判定（通配规则是否适用）。 */
    private val eligibleForWildcard: (ScreenSnapshot) -> Boolean,
    /** 每轮的条件求值环境（设置值、预设、采集限量）。 */
    private val env: (Rule) -> MatchEnv,
    private val executor: ActionExecutor,
    private val budget: RunBudget,
    /** 空转间隔的随机数（与 swipeFeed 的随机流分开，空转不会打乱上滑节奏的可复现性）。 */
    private val tickRandom: RandomSource,
    private val clock: MonotonicClock,
    private val popups: PopupInterceptor = PopupInterceptor.NONE,
    private val recovery: Recovery = Recovery.NONE,
    private val log: SchedulerLog = SchedulerLog.NONE,
) {
    private val _context = MutableStateFlow(RunContext())
    val context: StateFlow<RunContext> = _context.asStateFlow()

    /** 在"运行中"状态下调用；返回时状态已不再属于本次运行（停止/异常/上限）。 */
    suspend fun run() {
        budget.start()
        while (true) {
            if (!budget.awaitRunning()) return
            if (!tick()) return
        }
    }

    /** @return false = 本次运行结束。 */
    private suspend fun tick(): Boolean {
        val t0 = clock.nowMs()
        val snap = try { snapshots.capture() } catch (e: RuntimeException) {
            log.log("tick capture failed: ${e.javaClass.simpleName}")
            null
        }
        val rule = snap?.let { rules.select(it.foregroundPackage, eligibleForWildcard(it)) }
        if (snap == null || rule == null) {
            _context.value = RunContext()
            log.log("tick fg=${snap?.foregroundPackage ?: "?"} rule=- scene=- (no rule for foreground)")
            snap?.let { recovery.onForeignForeground(it) }
            return idle(rule)
        }
        val e = env(rule)
        afterPopup(popups.appPopups(snap, rule, e), rule)?.let { return it }

        val task = rule.defaultTask
        val m = SceneMatcher.match(snap, rule.scenesOf(task), e)
        _context.value = RunContext(rule.id, rule.name, task.id, m.scene?.id)
        log.log(describe(snap, rule, m.scene?.id, clock.nowMs() - t0) + if (m.ambiguous.isNotEmpty()) " ambiguous=${m.ambiguous}" else "")
        afterPopup(popups.genericPopups(snap, rule, m.scene, e), rule)?.let { return it }
        val scene = m.scene ?: run {
            recovery.onUnknownScene(snap, rule)
            return idle(rule)
        }
        val outcome = executor.execute(scene.actions, budget, ExecContext(rule, snap, snapshots))
        if (outcome == ActionOutcome.DONE) recovery.onProgress(snap, rule, scene.id)
        if (outcome == ActionOutcome.NOT_FOUND) return idle(rule)
        return handle(outcome)
    }

    /** 弹窗处理后：处理了 → 等一个间隔再看（让弹窗关闭动画走完）；被拦截/失败 → 回到循环顶部等待恢复；没有 → null 继续。 */
    private suspend fun afterPopup(o: PopupOutcome, rule: Rule): Boolean? = when (o) {
        PopupOutcome.NONE -> null
        PopupOutcome.HANDLED -> idle(rule)
        PopupOutcome.STOPPED -> true
    }

    /** 没有可执行的动作：等一个随机间隔再看（只在运行中计时，会话/总上限到点照常处理）。 */
    private suspend fun idle(rule: Rule?): Boolean {
        val r = rule?.defaults?.tickMs ?: DEFAULT_TICK_MS
        val ms = tickRandom.uniformInt(r.first.toInt(), r.last.toInt()).toLong()
        return handle(
            when (budget.sleepRunning(ms, interruptible = true, countdown = false)) {
                Wait.DONE -> ActionOutcome.DONE
                Wait.SESSION_END -> ActionOutcome.SESSION_END
                Wait.TOTAL_END -> ActionOutcome.TOTAL_END
                Wait.TERMINATED -> ActionOutcome.TERMINATED
            },
        )
    }

    private suspend fun handle(o: ActionOutcome): Boolean = when (o) {
        ActionOutcome.TERMINATED -> false
        ActionOutcome.TOTAL_END -> { budget.finishTotal(); false }
        ActionOutcome.SESSION_END -> budget.rest()
        ActionOutcome.DONE, ActionOutcome.INTERRUPTED, ActionOutcome.NOT_FOUND -> true
    }

    /** 调试日志（第 7 轮验收）：每一轮的 场景 id + 采集耗时 + 节点数。 */
    private fun describe(snap: ScreenSnapshot, rule: Rule, sceneId: String?, tickMs: Long): String {
        val cap = snap.captured
        val nodes = cap?.let { "${it.nodeCount}${if (it.truncated) "+" else ""}" } ?: "-"
        val capture = cap?.captureMs?.let { "${it}ms" } ?: "-"
        val slow = if ((cap?.captureMs ?: 0) > SLOW_CAPTURE_MS) " SLOW" else ""
        return "tick rule=${rule.id} scene=${sceneId ?: "?"} capture=$capture nodes=$nodes match=${tickMs}ms$slow"
    }

    companion object {
        val DEFAULT_TICK_MS = 500L..900L
        const val SLOW_CAPTURE_MS = 150L
    }
}
