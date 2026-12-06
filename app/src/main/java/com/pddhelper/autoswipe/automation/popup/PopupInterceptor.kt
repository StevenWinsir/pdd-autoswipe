package com.pddhelper.autoswipe.automation.popup

import com.pddhelper.autoswipe.automation.action.Actuator
import com.pddhelper.autoswipe.automation.action.Clicker
import com.pddhelper.autoswipe.automation.action.TapOutcome
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotFingerprint
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.automation.scene.SceneMatcher
import com.pddhelper.autoswipe.automation.selector.CloseIcon
import com.pddhelper.autoswipe.automation.selector.SelectorEvaluator
import com.pddhelper.autoswipe.automation.selector.TapTarget
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.rules.PopupRule
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleAction
import com.pddhelper.autoswipe.rules.Scene
import com.pddhelper.autoswipe.rules.flatten
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import kotlinx.coroutines.flow.StateFlow

/** 弹窗拦截的结果。 */
enum class PopupOutcome {
    /** 没有要处理的弹窗：继续场景逻辑。 */
    NONE,

    /** 处理了一个弹窗（点了按钮/按了返回）：本轮结束，稍等再看。 */
    HANDLED,

    /** 点击被拦截或执行失败，状态已暂停：本轮结束。 */
    STOPPED,
}

/**
 * 弹窗拦截（交接书 2.6）。分两步接入 AppRunner 的一轮：
 * 1. [appPopups]：App 专属弹窗（规则 `popups`），在场景识别**之前**，命中即处理；
 * 2. [genericPopups]：全局弹窗库 → "×"启发式 → 未知弹窗，在场景识别之后、动作之前。
 *    本轮场景要点的按钮就在这个弹窗里（如"奖励弹窗"场景点“开心收下”）时让路，交给场景处理；
 *    场景要点的按钮被弹窗盖在下面时，先关弹窗。规则关闭了 `defaults.globalPopups`、或是通配规则（不允许点击）时不做。
 */
interface PopupInterceptor {
    suspend fun appPopups(snapshot: ScreenSnapshot, rule: Rule, env: MatchEnv): PopupOutcome = PopupOutcome.NONE

    suspend fun genericPopups(snapshot: ScreenSnapshot, rule: Rule, scene: Scene?, env: MatchEnv): PopupOutcome = PopupOutcome.NONE

    companion object {
        val NONE: PopupInterceptor = object : PopupInterceptor {}
    }
}

/** 未知弹窗自动采样（2.6 / 第 8 轮任务 5）：保存快照到私有目录，统计页可导出。 */
fun interface PopupSampleSink {
    fun save(snapshot: ScreenSnapshot, rule: Rule)

    companion object {
        val NONE = PopupSampleSink { _, _ -> }
    }
}

/**
 * [PopupInterceptor] 的实现（纯逻辑，依赖 [Clicker] / [Actuator] 接口，JVM 可测）。
 *
 * 未知弹窗（检测到"确定的"弹窗形态，三层都没命中，且没认出场景、或认出的场景要点的按钮被弹窗盖住）：
 * 先按一次返回键；下一轮仍是未知弹窗就不再按返回，保存一份采样（同一画面只存一次）交给恢复阶梯（第 9 轮）。
 * 认出了不点击的场景（如等广告倒计时）时不按返回，避免把广告页当弹窗退出去。
 */
class PopupHandler(
    private val global: List<PopupRule>,
    private val clicker: Clicker,
    private val actuator: Actuator,
    private val samples: PopupSampleSink,
    private val state: StateFlow<RunState>,
    private val dispatch: (RunEvent) -> Boolean,
    private val log: SchedulerLog = SchedulerLog.NONE,
) : PopupInterceptor {
    private var backTried = false
    private val sampled = HashSet<Long>()

    override suspend fun appPopups(snapshot: ScreenSnapshot, rule: Rule, env: MatchEnv): PopupOutcome {
        for (p in rule.popups) {
            if (p.match != null && !SceneMatcher.eval(p.match, snapshot, env)) continue
            if (p.back) return back("popup ${p.id}")
            val target = p.tap?.let { SelectorEvaluator.target(it, snapshot, rule.defaults.capture, rule.defaults.ocrFallback) }
            if (target == null) { log.log("popup ${p.id} matched but button not found"); continue }
            return tap(target, snapshot, rule, "popup ${p.id}")
        }
        return PopupOutcome.NONE
    }

    override suspend fun genericPopups(snapshot: ScreenSnapshot, rule: Rule, scene: Scene?, env: MatchEnv): PopupOutcome {
        if (!rule.defaults.globalPopups || rule.isWildcard || scene?.interceptPopups == false) return PopupOutcome.NONE
        val limits = rule.defaults.capture
        val index = snapshot.index(limits)
        val form = PopupDetector.detect(snapshot, index) ?: run { backTried = false; return PopupOutcome.NONE }
        val sceneTap = scene?.let { sceneTapPlace(it, snapshot, rule, form) } ?: SceneTap.NONE
        if (sceneTap == SceneTap.ON_POPUP) { backTried = false; return PopupOutcome.NONE }

        // 第 2 层：全局弹窗库，只在弹窗范围内找按钮
        for (p in global) {
            if (p.match != null && !SceneMatcher.eval(p.match, snapshot, env)) continue
            val sel = p.tap ?: continue
            val hit = SelectorEvaluator.resolve(sel, snapshot, limits) { form.covers(index, it) }.firstOrNull() ?: continue
            backTried = false
            return tap(TapTarget.Node(hit), snapshot, rule, "global ${p.id} form=${form.kind}")
        }
        // 第 3 层："×"启发式
        CloseIcon.candidates(index, snapshot.screenWidth, snapshot.screenHeight, form).firstOrNull()?.let {
            backTried = false
            return tap(TapTarget.Node(it), snapshot, rule, "closeIcon form=${form.kind}")
        }
        // 第 3 层兜底（第 12 轮）：节点里没有"×"时在截图上做模板比对。只对"确定的"弹窗形态（独立窗口/Dialog 类名）：
        // "居中卡片"只是几何推测，不值得为它每轮截图，更不该据此点击
        if (form.strong) {
            SelectorEvaluator.visualCloseIcon(CLOSE_ICON, snapshot, form)?.let {
                backTried = false
                return tap(it, snapshot, rule, "closeIcon template form=${form.kind}")
            }
        }
        // 未知弹窗：只对"确定的"弹窗形态；认出了不点击的场景时不处理
        if (!form.strong || (scene != null && sceneTap == SceneTap.NONE)) return PopupOutcome.NONE
        if (!backTried) {
            backTried = true
            return back("unknown popup form=${form.kind}")
        }
        val fp = SnapshotFingerprint.of(index.windows)
        if (sampled.add(fp)) {
            log.log("unknown popup form=${form.kind} -> sample saved")
            samples.save(snapshot, rule)
        }
        return PopupOutcome.NONE
    }

    private enum class SceneTap { NONE, ON_POPUP, BENEATH }

    private companion object {
        val CLOSE_ICON = com.pddhelper.autoswipe.rules.Selector(preset = com.pddhelper.autoswipe.rules.Selector.PRESET_CLOSE_ICON)
    }

    /** 场景的第一个 tap 要点哪儿：没有 tap / 在弹窗这一层上 / 被弹窗盖住（或找不到）。 */
    private fun sceneTapPlace(scene: Scene, snapshot: ScreenSnapshot, rule: Rule, form: PopupForm): SceneTap {
        val tap = scene.actions.flatten().firstOrNull { it is RuleAction.Tap } as RuleAction.Tap? ?: return SceneTap.NONE
        return when (val t = SelectorEvaluator.target(tap.selector, snapshot, rule.defaults.capture, rule.defaults.ocrFallback)) {
            is TapTarget.Node -> if (form.onTop(t.entry)) SceneTap.ON_POPUP else SceneTap.BENEATH
            is TapTarget.Point -> if (form.bounds.contains(t.x, t.y)) SceneTap.ON_POPUP else SceneTap.BENEATH
            is TapTarget.Visual -> if (form.bounds.contains(t.x, t.y)) SceneTap.ON_POPUP else SceneTap.BENEATH
            null -> SceneTap.BENEATH
        }
    }

    private suspend fun tap(target: TapTarget, snapshot: ScreenSnapshot, rule: Rule, why: String): PopupOutcome =
        if (clicker.tap(target, snapshot, rule, why) == TapOutcome.DONE) PopupOutcome.HANDLED else PopupOutcome.STOPPED

    private suspend fun back(why: String): PopupOutcome {
        if (state.value != RunState.Running) return PopupOutcome.STOPPED
        val ok = actuator.back()
        log.log("back ($why) -> $ok")
        if (ok) return PopupOutcome.HANDLED
        if (state.value == RunState.Running) dispatch(RunEvent.AutoPause(AutoPauseReason.GESTURE_UNAVAILABLE))
        return PopupOutcome.STOPPED
    }
}
