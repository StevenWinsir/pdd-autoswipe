package com.pddhelper.autoswipe.automation.runner

import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleTask

/**
 * 引擎事件（第 11 轮）：按 App / 按任务的统计（2.11）与规则健康度（2.10）都从这里取数。
 * 只有 id、计数和时长，不含任何页面文字。回调在引擎协程里同步调用，实现必须很快（只改内存，落盘由调用方定时做）。
 */
interface RunObserver {
    /**
     * 每一轮认场景之后：[sceneId] 为 null = 未知场景；[runningMs] = 本次运行"运行中"的累计时长（不含暂停/休息），
     * 统计用两次之间的差值把时长记到当前（规则, 任务）名下。
     */
    fun onTick(rule: Rule, task: RuleTask, sceneId: String?, runningMs: Long) {}

    /** 恢复阶梯执行了一步（L1～L4；L0 等待不报）。 */
    fun onRecovery(rule: Rule, task: RuleTask, level: Int) {}

    /** `tap.expect` 的结果：点后在超时内进入了期望场景（含重试一次后成功）= true；重试后仍没进入 = false。 */
    fun onExpect(rule: Rule, ok: Boolean) {}

    /** 今日计数器 +1 之后。 */
    fun onCount(rule: Rule, task: RuleTask, name: String, value: Int) {}

    /** 任务结束（预算用完 / 今日次数已满 / finishTask）；[stale] = 恢复阶梯 L4 放弃（规则可能失效）。 */
    fun onTaskEnd(rule: Rule, task: RuleTask, stale: Boolean) {}

    /** 未知弹窗（三层都没处理掉、自动保存了采样）。 */
    fun onUnknownPopup(rule: Rule) {}

    companion object {
        val NONE = object : RunObserver {}

        /** 依次通知多个观察者。 */
        fun of(vararg all: RunObserver): RunObserver = object : RunObserver {
            override fun onTick(rule: Rule, task: RuleTask, sceneId: String?, runningMs: Long) = all.forEach { it.onTick(rule, task, sceneId, runningMs) }
            override fun onRecovery(rule: Rule, task: RuleTask, level: Int) = all.forEach { it.onRecovery(rule, task, level) }
            override fun onExpect(rule: Rule, ok: Boolean) = all.forEach { it.onExpect(rule, ok) }
            override fun onCount(rule: Rule, task: RuleTask, name: String, value: Int) = all.forEach { it.onCount(rule, task, name, value) }
            override fun onTaskEnd(rule: Rule, task: RuleTask, stale: Boolean) = all.forEach { it.onTaskEnd(rule, task, stale) }
            override fun onUnknownPopup(rule: Rule) = all.forEach { it.onUnknownPopup(rule) }
        }
    }
}

/** 计划里一项（单个 App 的单个任务）在 [AppRunner.runItem] 里的结果。 */
enum class ItemResult {
    /** 任务预算用完 / 今日次数已满 / finishTask。 */
    COMPLETED,

    /** 恢复阶梯 L4：规则可能失效，编排器跳到下一项。 */
    FAILED,

    /** 整个运行结束（用户停止、到达总上限/定时、异常），编排器也随之结束。 */
    ENDED,
}
