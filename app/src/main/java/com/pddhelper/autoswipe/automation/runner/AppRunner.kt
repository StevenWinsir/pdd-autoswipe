package com.pddhelper.autoswipe.automation.runner

import com.pddhelper.autoswipe.automation.action.ActionExecutor
import com.pddhelper.autoswipe.automation.action.ActionOutcome
import com.pddhelper.autoswipe.automation.action.ExecContext
import com.pddhelper.autoswipe.automation.action.ExecHooks
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotFingerprint
import com.pddhelper.autoswipe.automation.perception.SnapshotProvider
import com.pddhelper.autoswipe.automation.popup.PopupInterceptor
import com.pddhelper.autoswipe.automation.popup.PopupOutcome
import com.pddhelper.autoswipe.automation.recovery.ProgressWatchdog
import com.pddhelper.autoswipe.automation.recovery.RecoveryLadder
import com.pddhelper.autoswipe.automation.recovery.RecoveryStep
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.automation.scene.SceneMatcher
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleAction
import com.pddhelper.autoswipe.rules.RuleSet
import com.pddhelper.autoswipe.rules.RuleTask
import com.pddhelper.autoswipe.rules.Scene
import com.pddhelper.autoswipe.rules.clicks
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 当前运行到哪儿了（交接书 2.13）：规则 · 任务 · 场景 · 等待倒计时 · 恢复级别。悬浮窗/通知显示（第 9 轮）。 */
data class RunContext(
    val ruleId: String? = null,
    val ruleName: String? = null,
    val taskId: String? = null,
    /** null = 未知场景（或前台不是任何规则的目标）。 */
    val sceneId: String? = null,
    val taskName: String? = null,
    /** 正在等待（倒计时/条件）的预计结束时刻（单调时钟毫秒）。 */
    val waitUntilMs: Long? = null,
    /** 恢复阶梯级别：0 = 正常。 */
    val recoveryLevel: Int = 0,
    /** 本任务预算计数器的今日值与上限，如 `3/10`。 */
    val progress: String? = null,
    /** 按计划运行时的进度（第 11 轮），如 `计划 2/3`。 */
    val plan: String? = null,
) {
    /**
     * 一行说明，如"示例视频极速版 · 看广告 3/10 · ad_playing 23s"；不在规则里时为 null。
     * [nowMs] 为 null 时不显示等待秒数（通知栏不逐秒刷新）。
     */
    fun describe(nowMs: Long?): String? {
        val name = ruleName ?: return plan
        val parts = listOfNotNull(plan, name).toMutableList()
        taskName?.let { parts += it + (progress?.let { p -> " $p" } ?: "") }
        val wait = if (nowMs == null) null else waitUntilMs?.let { ((it - nowMs + 999) / 1000).coerceAtLeast(0) }
        parts += (sceneId ?: "未识别") + (wait?.let { " ${it}s" } ?: "")
        if (recoveryLevel > 0) parts += "恢复 L$recoveryLevel"
        return parts.joinToString(" · ")
    }
}

/**
 * 单 App 场景循环（交接书 2.1 运行层 / 2.2）。每一轮固定顺序：
 * 1. 闸门：全局状态不是"运行中"就挂起（暂停时间不计入会话/总上限/任务预算）；
 * 2. 采集快照（前台包名、Activity；节点树按需采集）；
 * 3. 前台检查：会点击的规则一旦开始就**锁定**目标 App，前台跳到别的 App → 恢复阶梯 L2；
 *    只上滑的规则按前台包名逐轮选取（v1.1 行为）；选不到规则就空转；
 * 4. 任务：第一次进入规则时执行任务入口（`entry`）；预算（分钟/今日计数上限）用完 → 下一个任务；
 * 5. 弹窗拦截第 1 层：App 专属弹窗，命中即处理、本轮结束；
 * 6. 场景识别：取优先级最高的命中（横屏只认 allowLandscape 的场景），歧义写日志；
 *    之后是弹窗拦截第 2、3 层与未知弹窗（全局弹窗库 →"×"启发式），本轮场景自己会点击时让路；
 * 7. 执行场景动作（长动作期间仍受闸门约束并处理弹窗）；
 * 8. 看门狗：无效循环、目标找不到、expect 落空、等待超时、未知场景 → 恢复阶梯（L0 等待 → L1 返回 → L3 重启 → L4 放弃）。
 *
 * 只上滑的内置规则没有入口、预算，也不会点击：多出来的步骤不遍历节点树、不消耗随机数，上滑节奏与 v1 `Scheduler` 逐毫秒一致。
 */
class AppRunner(
    private val rules: RuleSet,
    private val snapshots: SnapshotProvider,
    /** v1.1 守卫的"视频 App"判定（通配规则是否适用；锁定时"前台是别的 App"的判定）。 */
    private val eligibleForWildcard: (ScreenSnapshot) -> Boolean,
    /** 每轮的条件求值环境（设置值、预设、采集限量）；计数器、停留时长、横屏默认值由本类补上。 */
    private val env: (Rule) -> MatchEnv,
    private val executor: ActionExecutor,
    private val budget: RunBudget,
    /** 空转间隔、恢复阶梯 L0 的随机数（与 swipeFeed 的随机流分开，空转不会打乱上滑节奏的可复现性）。 */
    private val tickRandom: RandomSource,
    private val clock: MonotonicClock,
    private val popups: PopupInterceptor = PopupInterceptor.NONE,
    private val log: SchedulerLog = SchedulerLog.NONE,
    /** 按天计数（第 9 轮）。 */
    private val counters: DailyCounters = DailyCounters(CounterStore.Memory()),
    /** 规则是否启用（会点击的规则需要用户手动启用）。 */
    private val ruleEnabled: (Rule) -> Boolean = { true },
    private val state: StateFlow<RunState>? = null,
    private val dispatch: (RunEvent) -> Boolean = { false },
    /** L3 回桌面前调用：告诉全局守卫接下来 [ms] 毫秒内前台是桌面属于预期，不要按"离开 App"暂停。 */
    private val expectLeave: (ms: Long) -> Unit = {},
    /** 规则的任务全部完成（运行随后结束）。 */
    private val onTasksDone: (Rule) -> Unit = {},
    /** L4：规则可能失效（悬浮窗/通知显示，交给用户）。 */
    private val onStale: (Rule, RuleTask) -> Unit = { _, _ -> },
    /** 第 11 轮：按 App / 按任务的统计与规则健康度。 */
    private val observer: RunObserver = RunObserver.NONE,
    /** 第 11 轮：按计划运行时多个 AppRunner 共用同一个上下文流（悬浮窗/通知只订阅一个）。 */
    private val _context: MutableStateFlow<RunContext> = MutableStateFlow(RunContext()),
    /** 第 11 轮：计划进度（如"计划 2/3"），显示在上下文最前面。 */
    private val planLabel: String? = null,
) {
    val context: StateFlow<RunContext> = _context.asStateFlow()

    /** 第 11 轮：只跑计划里的一项（[runItem]）。任务全部完成/L4 放弃时返回结果，而不是结束整个运行。 */
    private var itemMode = false
    private var itemResult: ItemResult? = null

    /** 一条规则在本次运行里的进度。 */
    private inner class RuleRun(val rule: Rule) {
        var taskIndex = 0
        var started = false
        var taskStartMs = 0L
        var taskLimitMs: Long? = null
        var sceneId: String? = null
        var sceneSince = 0L

        /** L3 重启后重新进入任务：保留任务计时与 L3 次数（10 分钟内第 3 次才 L4）。 */
        var restarting = false
        val ladder = RecoveryLadder(rule.recovery, tickRandom)
        val watchdog = ProgressWatchdog(rule.recovery.sameSceneMaxRepeat)
        val task: RuleTask? get() = rule.tasks.getOrNull(taskIndex)

        /** 会出现在日志里的"任务"信息：只对有入口/预算或会点击的规则输出（内置上滑规则的日志与第 8 轮相同）。 */
        val verbose: Boolean get() = rule.canClick || rule.tasks.any { it.entry.isNotEmpty() || it.budget != null }
    }

    private val runs = HashMap<String, RuleRun>()

    /** 锁定的目标规则（会点击的规则开始后）。 */
    @Volatile
    private var pinned: Rule? = null

    /** 用户主动离开（守卫因回到桌面/本应用而暂停）：解除锁定，回来时按前台重新选规则。 */
    fun releasePin() {
        if (itemMode) return // 计划项固定在目标 App：用户回来后（守卫恢复运行）接着跑
        if (pinned != null) log.log("pin released (user left the app)")
        pinned = null
    }

    /** 在"运行中"状态下调用；返回时状态已不再属于本次运行（停止/异常/上限/任务完成）。 */
    suspend fun run() {
        budget.start()
        while (true) {
            if (!budget.awaitRunning()) return
            if (!tick()) return
        }
    }

    /**
     * 第 11 轮（编排器调用）：只跑 [rule]（计划项派生出的规则，通常只含一个任务）。开始前不调用 `budget.start()`
     * （整个计划共用一份会话/休息/总上限）；从第一轮起就锁定目标 App（前台是别的 App → L2，桌面 → 空转等守卫）。
     * 任务全部完成 → [ItemResult.COMPLETED]；L4 放弃 → [ItemResult.FAILED]（不暂停，交给编排器跳到下一项）；
     * 整个运行结束（停止/上限/异常）→ [ItemResult.ENDED]。
     */
    suspend fun runItem(rule: Rule): ItemResult {
        itemMode = true
        itemResult = null
        pinned = rule
        log.log("item start rule=${rule.id} tasks=${rule.tasks.joinToString(",") { it.id }}")
        while (true) {
            if (!budget.awaitRunning()) return ItemResult.ENDED
            if (!tick()) return itemResult ?: ItemResult.ENDED
        }
    }

    /** @return false = 本次运行结束。 */
    private suspend fun tick(): Boolean {
        val t0 = clock.nowMs()
        val snap = try { snapshots.capture() } catch (e: RuntimeException) {
            log.log("tick capture failed: ${e.javaClass.simpleName}")
            null
        }
        val pin = pinned
        val rule = when {
            snap == null -> null
            pin == null -> rules.select(snap.foregroundPackage, eligibleForWildcard(snap), ruleEnabled)
            snap.foregroundPackage in pin.packages -> pin
            else -> {
                // 锁定中前台是别的 App：广告跳转、应用商店 → 恢复阶梯 L2；桌面/本应用/取不到 → 空转（全局守卫负责暂停）
                if (eligibleForWildcard(snap)) return foreign(snap, pin)
                null
            }
        }
        if (snap == null || rule == null) {
            _context.value = RunContext(plan = planLabel)
            log.log("tick fg=${snap?.foregroundPackage ?: "?"} rule=- scene=- (no rule for foreground)")
            return idle(rule)
        }
        if (rule.canClick && pinned == null) {
            pinned = rule
            log.log("pin ${rule.id}")
        }
        val rr = runs.getOrPut(rule.id) { RuleRun(rule) }
        if (!rr.started) startTask(rr, snap)?.let { return it }
        val task = rr.task ?: return idle(rule)
        budgetLeft(rr, task)?.let { why -> return finishTask(rr, why) }

        val e = matchEnv(rr)
        afterPopup(popups.appPopups(snap, rule, e), rule)?.let { return it }

        val m = SceneMatcher.match(snap, rule.scenesOf(task), e)
        val now = clock.nowMs()
        if (m.scene?.id != rr.sceneId) {
            rr.sceneId = m.scene?.id
            rr.sceneSince = now
        }
        publish(rr)
        observer.onTick(rule, task, m.scene?.id, budget.runningMs())
        log.log(describe(snap, rule, m.scene?.id, now - t0) + (if (m.ambiguous.isNotEmpty()) " ambiguous=${m.ambiguous}" else "") + if (rr.verbose) " task=${task.id}" else "")
        afterPopup(popups.genericPopups(snap, rule, m.scene, e), rule)?.let { return it }
        val scene = m.scene ?: return recover(rr, rr.ladder.onUnknown(now), "unknown scene")

        val outcome = executor.execute(scene.actions, budget, ExecContext(rule, snap, snapshots, task, scene.id, e, hooks(rr, scene)))
        return when (outcome) {
            ActionOutcome.DONE -> {
                rr.ladder.onProgress()
                val clicky = scene.actions.any { it.clicks() }
                val fp = if (clicky) SnapshotFingerprint.of(snap.windows(rule.defaults.capture).windows) else null
                if (rr.watchdog.feed(scene.id, fp, clicky)) {
                    log.log("watchdog: scene ${scene.id} repeated ${rule.recovery.sameSceneMaxRepeat}+ times without change")
                    return recover(rr, rr.ladder.onNoEffect(clock.nowMs()), "no effect")
                }
                budgetLeft(rr, task)?.let { why -> return finishTask(rr, why) }
                publish(rr)
                true
            }
            ActionOutcome.NOT_FOUND -> recover(rr, rr.ladder.onUnknown(clock.nowMs(), stalled = true), "target not found")
            ActionOutcome.RECOVER -> recover(rr, rr.ladder.onNoEffect(clock.nowMs()), "no effect")
            ActionOutcome.FINISH_TASK -> finishTask(rr, "finishTask")
            else -> handle(outcome)
        }
    }

    // ---------------------------------------------------------------- 任务

    /** 开始当前任务：跳过今日计数已满的任务，执行入口。@return null = 没有入口，本轮接着做场景识别。 */
    private suspend fun startTask(rr: RuleRun, snap: ScreenSnapshot): Boolean? {
        while (true) {
            val t = rr.task ?: return allDone(rr)
            val b = t.budget
            if (b?.counter != null && b.dailyMax != null && counters.get(rr.rule.id, b.counter) >= b.dailyMax) {
                log.log("task ${t.id} skipped: ${b.counter} already ${b.dailyMax}/${b.dailyMax} today")
                rr.taskIndex++
                continue
            }
            break
        }
        val task = rr.task!!
        rr.started = true
        if (rr.restarting) {
            rr.restarting = false
            rr.ladder.onProgress()
            log.log("task ${task.id} re-enter after restart")
        } else {
            rr.taskStartMs = budget.runningMs()
            rr.taskLimitMs = task.budget?.minutes?.let { (tickRandom.uniform(it.start, it.endInclusive) * 60_000).toLong() }
            rr.ladder.resetForTask()
            if (rr.verbose) log.log("task ${task.id} start" + (rr.taskLimitMs?.let { " limit=${it / 1000}s" } ?: ""))
        }
        rr.watchdog.reset()
        rr.sceneId = null
        publish(rr)
        if (task.entry.isEmpty()) return null
        return runEntry(rr, task, snap)
    }

    private suspend fun runEntry(rr: RuleRun, task: RuleTask, snap: ScreenSnapshot): Boolean {
        log.log("task ${task.id} entry")
        val o = executor.execute(task.entry, budget, ExecContext(rr.rule, snap, snapshots, task, null, matchEnv(rr), hooks(rr, null)))
        return when (o) {
            // 入口的目标找不到：多半已经在任务起点了（或页面还在加载），交给场景识别与恢复阶梯
            ActionOutcome.DONE, ActionOutcome.NOT_FOUND -> idle(rr.rule)
            ActionOutcome.RECOVER -> recover(rr, rr.ladder.onNoEffect(clock.nowMs()), "entry no effect")
            ActionOutcome.FINISH_TASK -> finishTask(rr, "finishTask")
            else -> handle(o)
        }
    }

    /** 预算用完的原因；null = 还有。 */
    private fun budgetLeft(rr: RuleRun, task: RuleTask): String? {
        rr.taskLimitMs?.let { if (budget.runningMs() - rr.taskStartMs >= it) return "time budget" }
        val b = task.budget ?: return null
        if (b.counter != null && b.dailyMax != null) {
            val v = counters.get(rr.rule.id, b.counter)
            if (v >= b.dailyMax) return "${b.counter} reached $v/${b.dailyMax}"
        }
        return null
    }

    private suspend fun finishTask(rr: RuleRun, why: String): Boolean {
        log.log("task ${rr.task?.id} finished ($why)")
        rr.task?.let { observer.onTaskEnd(rr.rule, it, stale = false) }
        rr.taskIndex++
        rr.started = false
        rr.restarting = false
        rr.sceneId = null
        publish(rr)
        if (rr.task == null) return allDone(rr)
        return true
    }

    /** 规则的任务全部完成：结束本次运行。 */
    private fun allDone(rr: RuleRun): Boolean {
        log.log("rule ${rr.rule.id}: all tasks done")
        if (itemMode) {
            if (itemResult == null) itemResult = ItemResult.COMPLETED
            return false
        }
        onTasksDone(rr.rule)
        budget.finishTasks()
        return false
    }

    // ---------------------------------------------------------------- 恢复

    private suspend fun foreign(snap: ScreenSnapshot, pin: Rule): Boolean {
        val rr = runs.getOrPut(pin.id) { RuleRun(pin) }
        _context.update { it.copy(sceneId = null) }
        log.log("tick fg=${snap.foregroundPackage} rule=${pin.id} (pinned) foreign app")
        return recover(rr, rr.ladder.onForeign(clock.nowMs()), "foreign app")
    }

    /** 执行恢复阶梯给出的一步；null = 普通空转。 */
    private suspend fun recover(rr: RuleRun, step: RecoveryStep?, why: String): Boolean {
        publish(rr)
        if (step == null) return idle(rr.rule)
        if (step !is RecoveryStep.Wait) {
            log.log("recovery L${step.level} ${step.javaClass.simpleName.lowercase()} ($why)")
            observer.onRecovery(rr.rule, rr.task ?: rr.rule.defaultTask, step.level)
        }
        val ctx by lazy { ExecContext(rr.rule, snapshots.capture(), snapshots, rr.task ?: rr.rule.defaultTask, null, matchEnv(rr), hooks(rr, null)) }
        return when (step) {
            is RecoveryStep.Wait -> handle(sleep(step.ms))
            is RecoveryStep.Back -> after(executor.recoveryAction(RuleAction.Back, budget, ctx), rr)
            RecoveryStep.Launch -> after(executor.recoveryAction(RuleAction.Launch, budget, ctx), rr)
            RecoveryStep.Restart -> {
                expectLeave(RecoveryLadder.RESTART_HOME_WAIT_MS + RecoveryLadder.LAUNCH_GRACE_MS)
                var o = executor.recoveryAction(RuleAction.Home, budget, ctx)
                if (o == ActionOutcome.DONE) o = sleep(RecoveryLadder.RESTART_HOME_WAIT_MS)
                if (o == ActionOutcome.DONE) o = executor.recoveryAction(RuleAction.Launch, budget, ctx)
                if (o != ActionOutcome.DONE) return handle(o)
                // 下一轮重新执行任务入口（任务计时与 L3 次数保留）
                rr.started = false
                rr.restarting = true
                handle(sleep(RecoveryLadder.RESTART_HOME_WAIT_MS))
            }
            RecoveryStep.GiveUp -> {
                val task = rr.task ?: rr.rule.defaultTask
                log.log("recovery L4 give up: rule ${rr.rule.id} task ${task.id} may be stale")
                onStale(rr.rule, task)
                observer.onTaskEnd(rr.rule, task, stale = true)
                rr.taskIndex++
                rr.started = false
                rr.sceneId = null
                publish(rr)
                if (itemMode) {
                    // 计划项：记为失败，交给编排器跳到下一项（不暂停）
                    itemResult = ItemResult.FAILED
                    return rr.task != null
                }
                if (rr.task != null) return true
                // 没有下一个任务可跑：交给用户（不自动恢复）
                if (state?.value == RunState.Running) dispatch(RunEvent.AutoPause(AutoPauseReason.RULE_STALE))
                true
            }
        }
    }

    private suspend fun after(o: ActionOutcome, rr: RuleRun): Boolean =
        if (o == ActionOutcome.DONE) idle(rr.rule) else handle(o)

    // ---------------------------------------------------------------- 环境

    private fun matchEnv(rr: RuleRun): MatchEnv = env(rr.rule).copy(
        counter = { counters.get(rr.rule.id, it) },
        elapsedS = { id -> if (id == null || id == rr.sceneId) (clock.nowMs() - rr.sceneSince) / 1000.0 else 0.0 },
        allowLandscape = rr.rule.defaults.allowLandscape,
    )

    private fun hooks(rr: RuleRun, scene: Scene?) = object : ExecHooks {
        override suspend fun popups(snapshot: ScreenSnapshot): PopupOutcome {
            val e = matchEnv(rr)
            val a = popups.appPopups(snapshot, rr.rule, e)
            if (a != PopupOutcome.NONE) return a
            return popups.genericPopups(snapshot, rr.rule, scene, e)
        }

        override fun count(name: String): Int = counters.increment(rr.rule.id, name).also {
            publish(rr)
            observer.onCount(rr.rule, rr.task ?: rr.rule.defaultTask, name, it)
        }

        override fun expectResult(ok: Boolean) = observer.onExpect(rr.rule, ok)

        override fun waiting(untilMs: Long?) { _context.update { it.copy(waitUntilMs = untilMs) } }

        override fun nowMs(): Long = clock.nowMs()
    }

    private fun publish(rr: RuleRun) {
        val task = rr.task
        val b = task?.budget
        val progress = if (b?.counter != null && b.dailyMax != null) "${counters.get(rr.rule.id, b.counter)}/${b.dailyMax}" else null
        _context.update {
            RunContext(rr.rule.id, rr.rule.name, task?.id, rr.sceneId, task?.name, it.waitUntilMs.takeIf { _ -> it.ruleId == rr.rule.id }, rr.ladder.level, progress, planLabel)
        }
    }

    // ---------------------------------------------------------------- 节奏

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
        return handle(sleep(ms))
    }

    private suspend fun sleep(ms: Long): ActionOutcome = when (budget.sleepRunning(ms, interruptible = true, countdown = false)) {
        Wait.DONE -> ActionOutcome.DONE
        Wait.SESSION_END -> ActionOutcome.SESSION_END
        Wait.TOTAL_END -> ActionOutcome.TOTAL_END
        Wait.TERMINATED -> ActionOutcome.TERMINATED
    }

    private suspend fun handle(o: ActionOutcome): Boolean = when (o) {
        ActionOutcome.TERMINATED -> false
        ActionOutcome.TOTAL_END -> { budget.finishTotal(); false }
        ActionOutcome.SESSION_END -> budget.rest()
        ActionOutcome.DONE, ActionOutcome.INTERRUPTED, ActionOutcome.NOT_FOUND, ActionOutcome.RECOVER, ActionOutcome.FINISH_TASK -> true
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
