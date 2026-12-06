package com.pddhelper.autoswipe.automation.action

import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotProvider
import com.pddhelper.autoswipe.automation.popup.PopupOutcome
import com.pddhelper.autoswipe.automation.runner.RunBudget
import com.pddhelper.autoswipe.automation.runner.Wait
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.automation.scene.SceneMatcher
import com.pddhelper.autoswipe.automation.selector.SelectorEvaluator
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.rules.OnTimeout
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleAction
import com.pddhelper.autoswipe.rules.RuleTask
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.flow.StateFlow

/** 动作执行期间需要回到运行层的事（第 9 轮）：长等待里的弹窗处理、计数器、倒计时显示。 */
interface ExecHooks {
    /** 长等待期间每次看屏幕时调用：处理弹窗（App 专属 + 全局库/"×"）。 */
    suspend fun popups(snapshot: ScreenSnapshot): PopupOutcome = PopupOutcome.NONE

    /** 今日计数器 +1，返回新值。 */
    fun count(name: String): Int = 0

    /** 正在等待（倒计时/条件），预计结束时刻（单调时钟毫秒）；null = 等待结束。悬浮窗/通知显示。 */
    fun waiting(untilMs: Long?) {}

    /** 当前时刻（单调时钟毫秒）。 */
    fun nowMs(): Long = 0

    /** `tap.expect` 的结果（第 11 轮，规则健康度用）：true = 进入了期望场景；false = 重试后仍没进入。 */
    fun expectResult(ok: Boolean) {}

    companion object {
        val NONE = object : ExecHooks {}
    }
}

/**
 * 一次场景动作序列的上下文：规则、任务、当前场景、本轮快照、重新采样的入口、条件求值环境。
 * 序列里第一个需要看屏幕的动作用本轮快照；之后屏幕可能已经变了（点过、等过），每次重新采样。
 */
class ExecContext(
    val rule: Rule,
    snapshot: ScreenSnapshot,
    private val snapshots: SnapshotProvider,
    val task: RuleTask = rule.defaultTask,
    /** 当前场景 id（waitCountdown 的退化等待"等到离开当前场景"用）；null = 不在场景里（如任务入口）。 */
    val sceneId: String? = null,
    val env: MatchEnv = MatchEnv(limits = rule.defaults.capture, ocrFallback = rule.defaults.ocrFallback),
    val hooks: ExecHooks = ExecHooks.NONE,
) {
    private var current: ScreenSnapshot? = snapshot

    fun snapshot(): ScreenSnapshot = current ?: snapshots.capture().also { current = it }

    /** 动作改变了（或可能改变了）屏幕：下一个动作重新采样。 */
    fun invalidate() { current = null }

    /** 前台仍是本规则的目标 App（等待期间被广告跳转到别的 App 时，交回运行层的恢复阶梯处理）。 */
    fun inTarget(s: ScreenSnapshot): Boolean =
        s.foregroundPackage != null && (rule.isWildcard || s.foregroundPackage in rule.packages)
}

/**
 * 动作执行器（交接书 2.1 执行层）：按顺序执行一个场景的动作序列；任何一步没完成就停止本序列。
 * 第 7 轮：`swipeFeed` / `wait` / `back`；第 8 轮：`tap`（必经 [Clicker] → 安全闸门）/ `home` / `launch`；
 * 第 9 轮：`swipe` / `waitUntil` / `waitCountdown` / `count` / `ifExists` / `repeat` / `finishTask` 与 `tap.expect`。
 *
 * 长等待（waitUntil / waitCountdown / expect）期间每隔一段时间重新看屏幕：先处理弹窗（[ExecHooks.popups]），
 * 前台离开目标 App 就交回运行层（恢复阶梯 L2）；全局闸门（暂停/休息/停止）由 [RunBudget.sleepRunning] 保证。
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
    /**
     * 带内联停留区间（`swipeFeed.dwellS`，第 10 轮）的 swipeFeed 实例：方案名 + 区间 → 实例（同一组合复用同一实例）。
     * null = 不支持内联区间，退回方案本身的停留设置。
     */
    private val dwellFeeds: ((profile: String?, dwellS: ClosedFloatingPointRange<Double>) -> SwipeFeed)? = null,
) {
    suspend fun execute(actions: List<RuleAction>, budget: RunBudget, ctx: ExecContext? = null): ActionOutcome {
        for (a in actions) {
            val r = executeOne(a, budget, ctx)
            if (r != ActionOutcome.DONE) return r
        }
        return ActionOutcome.DONE
    }

    private suspend fun executeOne(a: RuleAction, budget: RunBudget, ctx: ExecContext?): ActionOutcome = when (a) {
        is RuleAction.SwipeFeed -> {
            val f = a.dwellS?.let { d -> dwellFeeds?.invoke(a.profile, d) } ?: feeds(a.profile)
            f.round(budget).also { ctx?.invalidate() }
        }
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
        is RuleAction.Tap -> tap(a, budget, ctx)
        is RuleAction.Swipe -> global("swipe ${a.dir.name.lowercase()} ${a.distancePct.toInt()}%") { actuator.swipeDir(a.dir, a.distancePct) }.also { ctx?.invalidate() }
        is RuleAction.WaitUntil -> waitUntil(a, budget, ctx)
        is RuleAction.WaitCountdown -> waitCountdown(a, budget, ctx)
        is RuleAction.Count -> {
            val v = ctx?.hooks?.count(a.name) ?: 0
            log.log("count ${a.name} -> $v")
            ActionOutcome.DONE
        }
        is RuleAction.IfExists -> {
            if (ctx == null) ActionOutcome.NOT_FOUND
            else {
                val yes = SceneMatcher.eval(a.cond, ctx.snapshot(), ctx.env)
                log.log("ifExists -> ${if (yes) "then" else "else"}")
                execute(if (yes) a.then else a.otherwise, budget, ctx)
            }
        }
        is RuleAction.Repeat -> repeat(a, budget, ctx)
        RuleAction.FinishTask -> { log.log("finishTask"); ActionOutcome.FINISH_TASK }
    }

    private suspend fun repeat(a: RuleAction.Repeat, budget: RunBudget, ctx: ExecContext?): ActionOutcome {
        val n = minOf(a.times ?: RuleAction.Repeat.MAX, RuleAction.Repeat.MAX)
        for (i in 0 until n) {
            if (a.until != null) {
                if (ctx == null) return ActionOutcome.NOT_FOUND
                if (SceneMatcher.eval(a.until, ctx.snapshot(), ctx.env)) { log.log("repeat until met after $i"); return ActionOutcome.DONE }
            }
            val r = execute(a.body, budget, ctx)
            if (r != ActionOutcome.DONE) return r
        }
        if (a.until != null) log.log("repeat reached the limit of $n without meeting until")
        return ActionOutcome.DONE
    }

    private suspend fun tap(a: RuleAction.Tap, budget: RunBudget, ctx: ExecContext?): ActionOutcome {
        if (state.value != RunState.Running) return ActionOutcome.INTERRUPTED
        val c = clicker
        if (ctx == null || c == null) return ActionOutcome.NOT_FOUND
        val expect = a.expect
        val attempts = if (expect == null) 1 else 2
        for (attempt in 1..attempts) {
            val snap = ctx.snapshot()
            val target = SelectorEvaluator.target(a.selector, snap, ctx.rule.defaults.capture, ctx.rule.defaults.ocrFallback)
            if (target == null) {
                if (attempt == 1) {
                    log.log("tap target not found" + if (a.optional) " (optional, skipped)" else "")
                    return if (a.optional) ActionOutcome.DONE else ActionOutcome.NOT_FOUND
                }
                log.log("tap expect retry: target gone")
                break
            }
            val r = c.tap(target, snap, ctx.rule, if (attempt == 1) "scene" else "scene retry")
            ctx.invalidate()
            if (r != TapOutcome.DONE) return ActionOutcome.INTERRUPTED
            if (expect == null) return ActionOutcome.DONE
            val expected = ctx.rule.scenes.filter { it.id in expect.scenes }
            val w = poll(budget, ctx, expect.timeoutS) { s -> SceneMatcher.match(s, expected, ctx.env).scene != null }
            when (w) {
                Polled.MET -> { ctx.hooks.expectResult(true); return ActionOutcome.DONE }
                Polled.TIMEOUT -> log.log("tap expect ${expect.scenes} not reached in ${expect.timeoutS}s (attempt $attempt)")
                is Polled.Stop -> return w.outcome
            }
        }
        log.log("expect failed")
        ctx.hooks.expectResult(false)
        return ActionOutcome.RECOVER
    }

    private suspend fun waitUntil(a: RuleAction.WaitUntil, budget: RunBudget, ctx: ExecContext?): ActionOutcome {
        if (ctx == null) return ActionOutcome.NOT_FOUND
        log.log("waitUntil timeout=${a.timeoutS}s")
        return when (val w = poll(budget, ctx, a.timeoutS) { s -> SceneMatcher.eval(a.cond, s, ctx.env) }) {
            Polled.MET -> ActionOutcome.DONE
            Polled.TIMEOUT -> {
                log.log("waitUntil timed out -> ${a.onTimeout.name.lowercase()}")
                when (a.onTimeout) {
                    OnTimeout.RECOVER -> ActionOutcome.RECOVER
                    OnTimeout.CONTINUE -> ActionOutcome.DONE
                    OnTimeout.FINISH_TASK -> ActionOutcome.FINISH_TASK
                }
            }
            is Polled.Stop -> w.outcome
        }
    }

    /**
     * 倒计时：解析出秒数就等"剩余 + extraS"（最长 maxS），期间每 [COUNTDOWN_SLICE_MS] 看一次前台与弹窗；
     * 解析不到就退化为"等到离开当前场景"（最长 maxS，超时交给恢复阶梯）。
     */
    private suspend fun waitCountdown(a: RuleAction.WaitCountdown, budget: RunBudget, ctx: ExecContext?): ActionOutcome {
        if (ctx == null) return ActionOutcome.NOT_FOUND
        val snap = ctx.snapshot()
        val secs = readCountdown(snap, a, ctx)
        if (secs == null) {
            log.log("waitCountdown: no countdown text, waiting to leave the scene (max ${a.maxS}s)")
            val scene = ctx.sceneId
            val scenes = ctx.rule.scenesOf(ctx.task)
            return when (val w = poll(budget, ctx, a.maxS) { s -> scene == null || SceneMatcher.match(s, scenes, ctx.env).scene?.id != scene }) {
                Polled.MET -> ActionOutcome.DONE
                Polled.TIMEOUT -> { log.log("waitCountdown fallback timed out"); ActionOutcome.RECOVER }
                is Polled.Stop -> w.outcome
            }
        }
        val totalMs = (minOf(secs + random.uniform(a.extraS.start, a.extraS.endInclusive), a.maxS) * 1000).toLong()
        log.log("waitCountdown ${secs}s -> wait ${totalMs}ms")
        var left = totalMs
        try {
            while (left > 0) {
                ctx.hooks.waiting(ctx.hooks.nowMs() + left)
                val slice = minOf(left, COUNTDOWN_SLICE_MS)
                val w = budget.sleepRunning(slice, interruptible = true, countdown = false)
                if (w != Wait.DONE) return w.toOutcome()
                left -= slice
                if (left <= 0) break
                ctx.invalidate()
                val s = ctx.snapshot()
                if (!ctx.inTarget(s)) { log.log("waitCountdown: left the target app"); return ActionOutcome.INTERRUPTED }
                when (ctx.hooks.popups(s)) {
                    PopupOutcome.STOPPED -> return ActionOutcome.INTERRUPTED
                    PopupOutcome.HANDLED -> ctx.invalidate()
                    PopupOutcome.NONE -> Unit
                }
            }
        } finally {
            ctx.hooks.waiting(null)
        }
        ctx.invalidate()
        return ActionOutcome.DONE
    }

    /** 倒计时文字：命中 textRegex（或任意能解析出秒数）的第一个可见文字/描述。 */
    private fun readCountdown(snap: ScreenSnapshot, a: RuleAction.WaitCountdown, ctx: ExecContext): Int? {
        for (n in snap.allNodes(ctx.rule.defaults.capture)) {
            if (!n.visible) continue
            for (t in listOfNotNull(n.text, n.desc)) {
                if (a.textRegex != null && !a.textRegex.containsMatchIn(t)) continue
                CountdownParser.parse(t, a.textRegex)?.let { return it }
            }
        }
        return null
    }

    private sealed interface Polled {
        data object MET : Polled
        data object TIMEOUT : Polled
        data class Stop(val outcome: ActionOutcome) : Polled
    }

    /**
     * 每隔一个间隔（[POLL_MIN_MS]～[POLL_MAX_MS]）重新采样，直到 [met] 成立或累计等满 [timeoutS] 秒（只计运行中时间）。
     * 每次采样先看前台（离开目标 App → 交回运行层）、再看条件、最后处理弹窗。
     */
    private suspend fun poll(budget: RunBudget, ctx: ExecContext, timeoutS: Double, met: (ScreenSnapshot) -> Boolean): Polled {
        val timeoutMs = (timeoutS * 1000).toLong()
        var waited = 0L
        try {
            while (true) {
                ctx.hooks.waiting(ctx.hooks.nowMs() + (timeoutMs - waited).coerceAtLeast(0))
                val slice = random.uniformInt(POLL_MIN_MS, POLL_MAX_MS).toLong()
                val w = budget.sleepRunning(slice, interruptible = true, countdown = false)
                if (w != Wait.DONE) return Polled.Stop(w.toOutcome())
                waited += slice
                ctx.invalidate()
                val s = ctx.snapshot()
                if (!ctx.inTarget(s)) { log.log("wait: left the target app"); return Polled.Stop(ActionOutcome.INTERRUPTED) }
                // 先看等的东西到了没有：期望的场景本身可能就是弹窗形态（"签到成功""恭喜获得"），先处理弹窗会把它关掉
                if (met(s)) return Polled.MET
                when (ctx.hooks.popups(s)) {
                    PopupOutcome.STOPPED -> return Polled.Stop(ActionOutcome.INTERRUPTED)
                    PopupOutcome.HANDLED -> { ctx.invalidate(); continue }
                    PopupOutcome.NONE -> Unit
                }
                if (waited >= timeoutMs) return Polled.TIMEOUT
            }
        } finally {
            ctx.hooks.waiting(null)
        }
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

    /** 执行单个全局动作（恢复阶梯用：返回、回桌面、拉起），与规则里的同名动作走同一条路径。 */
    suspend fun recoveryAction(a: RuleAction, budget: RunBudget, ctx: ExecContext?): ActionOutcome = executeOne(a, budget, ctx)

    companion object {
        const val POLL_MIN_MS = 500
        const val POLL_MAX_MS = 900
        const val COUNTDOWN_SLICE_MS = 2_000L
    }
}
