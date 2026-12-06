package com.pddhelper.autoswipe.service.foreground

import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.displayText

/** 常驻通知的内容（纯逻辑，便于测试）：文案 + 该显示哪些操作按钮。 */
data class NotificationModel(
    val title: String,
    val text: String,
    val action: Action?,
    val showStop: Boolean,
) {
    enum class Action(val label: String) { PAUSE("暂停"), RESUME("继续") }

    companion object {
        /** @param context 第 9 轮：当前 App · 任务 · 场景（`RunContext.describe`），null = 不在规则任务里。 */
        fun from(state: RunState, stats: SchedulerStats, profileName: String, overlayEnabled: Boolean, issue: String? = null, context: String? = null): NotificationModel {
            val active = state == RunState.Running || state is RunState.AutoPaused ||
                state == RunState.ManualPaused || state == RunState.Resting
            val action = when {
                state == RunState.ManualPaused -> Action.RESUME
                state == RunState.Running || state is RunState.AutoPaused || state == RunState.Resting -> Action.PAUSE
                else -> null
            }
            var base = "方案：$profileName · 已上滑 ${stats.swipes} 次"
            if (active && context != null) base += "\n$context"
            // "无法执行手势"：把具体原因直接放进通知，不用切回本应用就能看到
            if (state is RunState.AutoPaused && state.reason.showsDetail && issue != null) {
                base += "\n原因：$issue"
            }
            val text = if (active && !overlayEnabled) "$base\n悬浮窗已关闭，屏幕可能熄灭" else base
            return NotificationModel(state.displayText(), text, action, showStop = active)
        }
    }
}

/** 第 11 轮：计划结束通知的摘要，如"完成 2 项、失败 1 项（快手极速版 · 浏览任务）"。 */
object PlanSummary {
    fun text(reports: List<com.pddhelper.autoswipe.automation.plan.PlanItemReport>): String {
        if (reports.isEmpty()) return "没有执行任何项"
        val by = reports.groupBy { it.status }
        val parts = mutableListOf<String>()
        by[com.pddhelper.autoswipe.automation.plan.ItemStatus.DONE]?.let { parts += "完成 ${it.size} 项" }
        by[com.pddhelper.autoswipe.automation.plan.ItemStatus.FAILED]?.let { l ->
            parts += "失败 ${l.size} 项（" + l.joinToString("、") { "${it.ruleName ?: it.item.ruleId} · ${it.taskName ?: it.item.taskId}" } + "）"
        }
        by[com.pddhelper.autoswipe.automation.plan.ItemStatus.SKIPPED]?.let { parts += "跳过 ${it.size} 项" }
        return parts.joinToString("，")
    }
}
