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
