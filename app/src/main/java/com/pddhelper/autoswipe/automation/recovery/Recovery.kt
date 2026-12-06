package com.pddhelper.autoswipe.automation.recovery

import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.rules.RecoveryConfig

/**
 * 恢复阶梯给出的下一步（交接书 2.7）。由 AppRunner 执行（返回/拉起/重启都经执行器，受全局闸门约束）。
 */
sealed interface RecoveryStep {
    /** 级别（日志与悬浮窗显示）：0～4。 */
    val level: Int

    /** L0：等一会儿再看（可能在加载）。 */
    data class Wait(val ms: Long) : RecoveryStep { override val level = 0 }

    /** L1/L2：按一次返回键。 */
    data class Back(override val level: Int) : RecoveryStep

    /** L2：拉起目标 App。 */
    data object Launch : RecoveryStep { override val level = 2 }

    /** L3：回桌面 → 等 2 秒 → 拉起 → 重新执行任务入口。 */
    data object Restart : RecoveryStep { override val level = 3 }

    /** L4：结束当前任务，记"规则可能失效"。 */
    data object GiveUp : RecoveryStep { override val level = 4 }
}

/**
 * 进度看门狗（交接书 2.5）：同一场景连续执行动作超过 `sameSceneMaxRepeat` 次、且快照指纹不变 = 无效循环
 * （例如"关闭"点了没反应）。只统计**会点击**的场景：上滑/等待类场景本来就停在同一画面（任意视频规则甚至不采集节点树），
 * 不能算"没进展"。
 */
class ProgressWatchdog(private val maxRepeat: Int) {
    private var lastScene: String? = null
    private var lastFingerprint: Long? = null
    private var repeats = 0

    /** @return true = 判定为无效循环（计数已清零，下一次重新开始数）。 */
    fun feed(sceneId: String, fingerprint: Long?, clicky: Boolean): Boolean {
        if (!clicky || fingerprint == null) { reset(); return false }
        if (sceneId == lastScene && fingerprint == lastFingerprint) repeats++ else repeats = 1
        lastScene = sceneId
        lastFingerprint = fingerprint
        if (repeats > maxRepeat) { reset(); return true }
        return false
    }

    fun reset() {
        lastScene = null
        lastFingerprint = null
        repeats = 0
    }
}

/**
 * 恢复阶梯（交接书 2.7，纯逻辑，时间由调用方传入）。每一级失败才进入下一级：
 *
 * | 级别 | 触发 | 动作 |
 * |---|---|---|
 * | L0 等待 | 未知场景（可能在加载） | 等 2～4 秒再看 |
 * | L1 返回 | 未知场景持续超过 `unknownSceneMaxS` 的一半，或无效循环、tap.expect 落空、waitUntil 超时 | 返回键，每段异常最多 2 次 |
 * | L2 跳出 | 前台变成了其他 App（广告跳转、应用商店） | 返回 2 次；仍不是目标 App 则拉起 |
 * | L3 重启 | 以上都无效（未知场景超过 `unknownSceneMaxS`、拉起后仍不在目标 App），或连续 3 次 L1/L2 | 回桌面 → 等 2 秒 → 拉起 → 任务入口 |
 * | L4 放弃 | 同一任务 10 分钟内第 3 次 L3 | 结束当前任务，记"规则可能失效" |
 *
 * "连续"指两次 L1/L2 之间没有真正的进展（[onProgress]：认出了场景且动作执行完成）。
 * 回到桌面/本应用、灭屏、用户触摸仍由全局守卫暂停，阶梯不介入——它只处理"程序自己跑偏了"。
 */
class RecoveryLadder(
    private val config: RecoveryConfig,
    private val random: RandomSource,
) {
    /** 当前这段异常开始的时刻（未知场景/目标找不到/前台不对）；null = 没有异常。 */
    private var episodeSince: Long? = null
    private var episodeBacks = 0
    private var launchedAt: Long? = null
    private var lastBackAt = Long.MIN_VALUE / 2

    /** 连续的 L1/L2 次数（有进展即清零）。 */
    private var escalations = 0

    /** 本任务 L3 的时刻（10 分钟窗口）。 */
    private val restarts = ArrayDeque<Long>()

    /** 最近一次给出的级别（悬浮窗显示）；0 = 正常。 */
    var level: Int = 0
        private set

    private val unknownMaxMs get() = config.unknownSceneMaxS * 1000L

    /**
     * 未知场景（[stalled] = false）或认出了场景但必需的 tap 目标找不到（[stalled] = true）。
     * 后者的 L0 只是普通空转（返回 null，由调用方按 tickMs 等待），以免目标稍后才出现时反应变慢。
     */
    fun onUnknown(now: Long, stalled: Boolean = false): RecoveryStep? {
        val since = episodeSince ?: now.also { episodeSince = it; episodeBacks = 0; launchedAt = null }
        val elapsed = now - since
        return when {
            elapsed >= unknownMaxMs && episodeBacks >= MAX_BACKS -> restart(now)
            elapsed >= unknownMaxMs / 2 && episodeBacks < MAX_BACKS && now - lastBackAt >= BACK_SPACING_MS -> {
                episodeBacks++
                lastBackAt = now
                // 一段异常只算一次 L1（第一次返回时），连续第 3 段直接 L3
                (if (episodeBacks == 1) escalate(now) else null) ?: RecoveryStep.Back(1).also { level = 1 }
            }
            stalled -> null
            else -> wait()
        }
    }

    /** 无效循环 / tap.expect 落空 / waitUntil 超时：L1 返回一次（连续第 3 次直接 L3）。 */
    fun onNoEffect(now: Long): RecoveryStep = escalate(now) ?: RecoveryStep.Back(1).also { level = 1 }

    /**
     * 前台是别的 App（规则已锁定在目标 App）：L2 先返回 2 次，再拉起；拉起后 [LAUNCH_GRACE_MS] 内还没回来就 L3。
     */
    fun onForeign(now: Long): RecoveryStep {
        if (episodeSince == null) { episodeSince = now; episodeBacks = 0; launchedAt = null }
        val launched = launchedAt
        return when {
            launched != null && now - launched >= LAUNCH_GRACE_MS -> restart(now)
            launched != null -> wait()
            episodeBacks < MAX_BACKS -> {
                episodeBacks++
                if (episodeBacks == 1) escalate(now)?.let { return it }
                RecoveryStep.Back(2).also { level = 2 }
            }
            else -> { launchedAt = now; level = 2; RecoveryStep.Launch }
        }
    }

    /** 认出了场景并执行完成：这段异常结束，连续计数清零。 */
    fun onProgress() {
        episodeSince = null
        episodeBacks = 0
        launchedAt = null
        escalations = 0
        level = 0
    }

    /** 换任务：全部清零（L3 窗口按任务计）。 */
    fun resetForTask() {
        onProgress()
        restarts.clear()
    }

    /** L1/L2 计数；连续第 [MAX_ESCALATIONS] 次时升级为 L3（或 L4）。 */
    private fun escalate(now: Long): RecoveryStep? {
        escalations++
        if (escalations >= MAX_ESCALATIONS) return restart(now)
        return null
    }

    private fun restart(now: Long): RecoveryStep {
        while (restarts.isNotEmpty() && now - restarts.first() > RESTART_WINDOW_MS) restarts.removeFirst()
        // 重启后重新开始一段：给重启后的页面完整的 unknownSceneMaxS
        episodeSince = null
        episodeBacks = 0
        launchedAt = null
        escalations = 0
        if (restarts.size >= MAX_RESTARTS - 1) {
            restarts.clear()
            level = 4
            return RecoveryStep.GiveUp
        }
        restarts.addLast(now)
        level = 3
        return RecoveryStep.Restart
    }

    /** L0：级别保持（悬浮窗显示这段异常到过的最高级别，有进展才清零）。 */
    private fun wait(): RecoveryStep {
        return RecoveryStep.Wait(random.uniformInt(L0_MIN_MS, L0_MAX_MS).toLong())
    }

    companion object {
        const val L0_MIN_MS = 2_000
        const val L0_MAX_MS = 4_000
        const val MAX_BACKS = 2
        const val MAX_ESCALATIONS = 3
        const val MAX_RESTARTS = 3
        const val RESTART_WINDOW_MS = 10 * 60_000L
        const val LAUNCH_GRACE_MS = 6_000L

        /** 同一段异常里两次返回之间至少间隔（给页面反应时间）。 */
        const val BACK_SPACING_MS = 3_000L

        /** L3：回桌面后等待的时长。 */
        const val RESTART_HOME_WAIT_MS = 2_000L
    }
}
