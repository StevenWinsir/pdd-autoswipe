package com.pddhelper.autoswipe.automation.plan

import com.pddhelper.autoswipe.automation.recovery.RecoveryLadder
import com.pddhelper.autoswipe.automation.runner.AppRunner
import com.pddhelper.autoswipe.automation.runner.DailyCounters
import com.pddhelper.autoswipe.automation.runner.ItemResult
import com.pddhelper.autoswipe.automation.runner.RunBudget
import com.pddhelper.autoswipe.automation.runner.Wait
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleSet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 编排器在项与项之间用到的设备操作（Android 上是 `AccessibilityActuator`，同样先过守卫的发前确认）。 */
interface PlanDevice {
    suspend fun home(): Boolean
    suspend fun launch(packages: List<String>): Boolean
}

/** 一项的结果（通知、统计、日志）。[note] 是给用户看的说明（跳过原因等）。 */
data class PlanItemReport(
    val item: PlanItem,
    val ruleName: String?,
    val taskName: String?,
    val status: ItemStatus,
    val note: String? = null,
)

/**
 * 多 App 编排（交接书 2.11 / 第 11 轮）：按每日计划依次执行各项，一项 = 一个 App 的一个任务。
 *
 * 每一项：
 * 1. 今天已完成 → 跳过（进程被杀后重开、当天再点一次"按计划运行"都不重跑）；
 * 2. 检查（规则不存在/未启用/通配/没有会结束的预算 → 跳过并说明原因；健康度有警告且计划设置了"跳过" → 跳过）；
 * 3. 今日次数已满 / 今日时长已用完 → 记为完成，不打开 App；
 * 4. 不是第一个要打开的 App：回桌面 → 随机等 `gapS` 秒（只在运行中计时，期间到会话时长照常休息）；
 * 5. 拉起目标 App（失败时提示用户手动打开，打开后自动继续：引擎锁定在目标 App，前台是桌面时只空转，守卫负责暂停/恢复）；
 * 6. 交给一个新的 [AppRunner.runItem]（派生规则：只含本项任务、预算按本项覆盖、时长扣掉今天已用的）；
 * 7. 结果：完成 → DONE；L4 放弃 → FAILED，接着下一项；整个运行结束（停止/上限/定时/异常）→ 保存已用时长后退出。
 *
 * 全部项处理完：回桌面、[onPlanDone]、发出"任务完成"事件结束运行（通知由服务发）。
 * v1 的会话/休息/总运行上限/定时停止仍作用于整个计划（共用一份 [RunBudget]）。
 */
class DayPlanRunner(
    private val plan: DayPlan,
    private val rules: RuleSet,
    private val ruleEnabled: (Rule) -> Boolean,
    /** 规则健康度没有警告（2.10）。 */
    private val healthy: (Rule) -> Boolean,
    /** 为一项创建引擎（派生规则, 显示用的"计划 2/3"）；各项共用执行器、预算、计数器、上下文流。 */
    private val runnerFor: (Rule, String) -> AppRunner,
    private val device: PlanDevice,
    private val budget: RunBudget,
    private val progress: PlanProgress,
    private val counters: DailyCounters,
    private val random: RandomSource,
    private val log: SchedulerLog = SchedulerLog.NONE,
    /** 回桌面/拉起前调用：接下来 [ms] 毫秒内前台是桌面属于预期，守卫不要按"离开 App"暂停。 */
    private val expectLeave: (ms: Long) -> Unit = {},
    /** 拉起失败等需要用户知道的事（悬浮窗/通知显示）。 */
    private val onIssue: (String) -> Unit = {},
    private val onItem: (PlanItemReport) -> Unit = {},
    private val onPlanDone: (List<PlanItemReport>) -> Unit = {},
) {
    private val _reports = MutableStateFlow<List<PlanItemReport>>(emptyList())
    val reports: StateFlow<List<PlanItemReport>> = _reports.asStateFlow()

    /** 正在跑的项（定时保存已用时长用）。 */
    private var current: PlanItem? = null
    private var currentStartMs = 0L
    private var currentBaseUsedMs = 0L

    suspend fun run() {
        budget.start()
        val items = plan.enabledItems
        log.log("plan start items=${items.joinToString(",") { "${it.id}:${it.ruleId}/${it.taskId}" }}")
        var launchedAny = false
        for ((i, item) in items.withIndex()) {
            if (!budget.awaitRunning()) return
            val label = "计划 ${i + 1}/${items.size}"
            val prepared = prepare(item) ?: continue
            if (launchedAny) {
                if (!gap()) return
            }
            launchedAny = true
            val result = runItem(item, prepared, label)
            when (result) {
                ItemResult.COMPLETED -> report(item, prepared, ItemStatus.DONE)
                ItemResult.FAILED -> report(item, prepared, ItemStatus.FAILED, "恢复阶梯多次重启仍未恢复，规则可能失效")
                ItemResult.ENDED -> {
                    log.log("plan ended during ${item.id}")
                    return
                }
            }
        }
        val done = _reports.value
        log.log("plan done " + done.joinToString(" ") { "${it.item.id}=${it.status.name}" })
        if (launchedAny) {
            expectLeave(GRACE_MS)
            device.home()
        }
        onPlanDone(done)
        budget.finishTasks()
    }

    /**
     * 打开 App 之前的检查。@return 派生规则；null = 本项不用跑（已记录结果）。
     */
    private fun prepare(item: PlanItem): Rule? {
        val rule = rules.byId(item.ruleId)
        val task = rule?.tasks?.firstOrNull { it.id == item.taskId }
        fun skip(st: ItemStatus, note: String, record: Boolean = true): Rule? {
            log.log("plan item ${item.id} ${st.name.lowercase()}: $note")
            if (record) progress.setStatus(item.id, st)
            publish(PlanItemReport(item, rule?.name, task?.name, st, note))
            return null
        }
        val p = progress.get(item.id)
        if (p.status == ItemStatus.DONE) return skip(ItemStatus.DONE, "今日已完成", record = false)
        PlanCheck.issues(item, rule, ruleEnabled).firstOrNull()?.let { return skip(ItemStatus.SKIPPED, it) }
        rule!!
        if (plan.skipUnhealthy && !healthy(rule)) return skip(ItemStatus.SKIPPED, "规则健康度低（近 7 天），已按设置跳过")
        val derived = PlanCheck.derive(rule, item, p.usedMs) ?: return skip(ItemStatus.DONE, "今日时长已用完")
        val b = derived.defaultTask.budget
        if (b?.counter != null && b.dailyMax != null) {
            val v = counters.get(rule.id, b.counter)
            if (v >= b.dailyMax) return skip(ItemStatus.DONE, "今日次数已满（$v/${b.dailyMax}）")
        }
        return derived
    }

    /** 项间：回桌面 → 随机等待。@return false = 运行结束。 */
    private suspend fun gap(): Boolean {
        val ms = (random.uniform(plan.gapS.start, plan.gapS.endInclusive) * 1000).toLong()
        log.log("plan gap ${ms}ms")
        expectLeave(ms + GRACE_MS)
        device.home()
        return when (budget.sleepRunning(ms, interruptible = true, countdown = false)) {
            Wait.DONE -> true
            Wait.SESSION_END -> budget.rest()
            Wait.TOTAL_END -> { budget.finishTotal(); false }
            Wait.TERMINATED -> false
        }
    }

    private suspend fun runItem(item: PlanItem, rule: Rule, label: String): ItemResult {
        if (!budget.awaitRunning()) return ItemResult.ENDED
        val pkgs = rule.packages.filter { it != Rule.WILDCARD }
        log.log("plan item ${item.id} start rule=${rule.id} task=${rule.defaultTask.id}" + (rule.defaultTask.budget?.minutes?.let { " minutes=${"%.1f".format(it.start)}..${"%.1f".format(it.endInclusive)}" } ?: ""))
        // 休息/暂停之后守卫的"预期离开"窗口可能已过：拉起前重新声明
        expectLeave(GRACE_MS)
        if (!device.launch(pkgs)) {
            log.log("plan item ${item.id} launch failed")
            onIssue("无法自动打开“${rule.name}”，请手动打开它，打开后会自动继续")
        }
        synchronized(this) {
            current = item
            currentStartMs = budget.runningMs()
            currentBaseUsedMs = progress.get(item.id).usedMs
        }
        val result = try {
            runnerFor(rule, label).runItem(rule)
        } finally {
            checkpoint()
            synchronized(this) { current = null }
        }
        log.log("plan item ${item.id} result=${result.name}")
        return result
    }

    /** 保存当前项今天已用的运行时长（运行中每 30 秒调用一次；进程被杀后重开只跑剩下的时长）。 */
    fun checkpoint() {
        val (item, used) = synchronized(this) {
            val it = current ?: return
            it to currentBaseUsedMs + (budget.runningMs() - currentStartMs).coerceAtLeast(0)
        }
        progress.setUsed(item.id, used)
    }

    private fun report(item: PlanItem, rule: Rule, st: ItemStatus, note: String? = null) {
        progress.setStatus(item.id, st)
        publish(PlanItemReport(item, rule.name, rule.defaultTask.name, st, note))
    }

    private fun publish(r: PlanItemReport) {
        _reports.value = _reports.value + r
        onItem(r)
    }

    companion object {
        /** 拉起后给目标 App 出现在前台的时间（与恢复阶梯 L2 的宽限相同）。 */
        const val GRACE_MS = RecoveryLadder.LAUNCH_GRACE_MS + RecoveryLadder.RESTART_HOME_WAIT_MS
    }
}
