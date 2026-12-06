package com.pddhelper.autoswipe.app.ui

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pddhelper.autoswipe.automation.action.Actuator
import com.pddhelper.autoswipe.automation.action.Clicker
import com.pddhelper.autoswipe.automation.action.TapOutcome
import com.pddhelper.autoswipe.automation.perception.SnapshotProvider
import com.pddhelper.autoswipe.automation.popup.PopupHandler
import com.pddhelper.autoswipe.automation.popup.PopupOutcome
import com.pddhelper.autoswipe.automation.popup.PopupSampleSink
import com.pddhelper.autoswipe.automation.safety.ClickSafety
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.automation.selector.SelectorEvaluator
import com.pddhelper.autoswipe.engine.gesture.GestureGenerator
import com.pddhelper.autoswipe.engine.gesture.GestureParams
import com.pddhelper.autoswipe.engine.gesture.DoubleRange
import com.pddhelper.autoswipe.engine.gesture.TapPlanner
import com.pddhelper.autoswipe.engine.random.RandomSource
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.engine.scheduler.SchedulerLog
import com.pddhelper.autoswipe.engine.scheduler.SwipePlanner
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleRepository
import com.pddhelper.autoswipe.rules.RuleTask
import com.pddhelper.autoswipe.rules.Scene
import com.pddhelper.autoswipe.rules.Selector
import com.pddhelper.autoswipe.service.accessibility.AccessibilityActuator
import com.pddhelper.autoswipe.service.accessibility.AccessibilitySnapshotProvider
import com.pddhelper.autoswipe.service.accessibility.SwipeAccessibilityService
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.vision.RunVision
import com.pddhelper.autoswipe.vision.VisionSupport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 点击测试页逻辑（第 8 轮验收）。用与运行时相同的 [Clicker] → [ClickSafety] → [AccessibilityActuator] 与 [PopupHandler]，
 * 只是规则的目标包是本应用自己——这是代码里给测试页开的唯一口子（`ClickSafety.selfTestPackage`），规则无法打开它；
 * 禁点词、窗口、频率等其余检查全部照常。不影响全局运行状态（用本地状态流）。
 */
class ClickTestViewModel : ViewModel() {
    enum class Target { NORMAL, ICON, PAY, LATER, CLOSE, DRAWN_CLAIM, DRAWN_DOWNLOAD }
    enum class FakeDialog { LATER, CLOSE_ICON }

    data class Line(val text: String, val ok: Boolean?)
    data class Ui(
        val counts: Map<Target, Int> = emptyMap(),
        val dialog: FakeDialog? = null,
        val lines: List<Line> = listOf(Line("就绪。需要先开启无障碍服务。", null)),
        val busy: Boolean = false,
    )

    private val _ui = MutableStateFlow(Ui())
    val ui: StateFlow<Ui> = _ui.asStateFlow()

    fun hit(t: Target) = _ui.update { it.copy(counts = it.counts + (t to ((it.counts[t] ?: 0) + 1))) }
    fun showDialog(d: FakeDialog) = _ui.update { it.copy(dialog = d) }
    fun dismissDialog() = _ui.update { it.copy(dialog = null) }

    private fun line(text: String, ok: Boolean? = null) = _ui.update { it.copy(lines = it.lines + Line(text, ok)) }
    private fun count(t: Target) = _ui.value.counts[t] ?: 0

    fun runAll() {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true, lines = emptyList(), dialog = null) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { runSteps() }
            } catch (e: RuntimeException) {
                line("测试中断：${e.javaClass.simpleName} ${e.message}", false)
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    private suspend fun runSteps() {
        val svc = SwipeAccessibilityService.instance ?: run { line("无障碍服务未连接", false); return }
        val pkg = svc.packageName
        val clock = MonotonicClock { SystemClock.elapsedRealtime() }
        // 第 12 轮：快照可以截图（Android 11+），视觉步骤用；其余步骤用不到视觉，不会截图
        val vision = RunVision { android.util.Log.d("PddClickTest", it) }
        val snapshots = SnapshotProvider { AccessibilitySnapshotProvider(svc, vision = vision.sourceFor(svc)).capture() }
        try { steps(svc, pkg, clock, snapshots) } finally {
            vision.stats.summary()?.let { line(it) }
            vision.close()
        }
    }

    private suspend fun steps(svc: SwipeAccessibilityService, pkg: String, clock: MonotonicClock, snapshots: SnapshotProvider) {
        val state = MutableStateFlow<RunState>(RunState.Running)
        val dispatch: (RunEvent) -> Boolean = { e -> if (e is RunEvent.AutoPause) state.value = RunState.AutoPaused(e.reason); true }
        var issue: String? = null
        val random = RandomSource.create()
        val planner = SwipePlanner(GestureGenerator(random), GestureParams(), DoubleRange(8.0, 12.0))
        fun actuator(nodeClick: Boolean) = AccessibilityActuator(planner, TapPlanner(random), onIssue = { issue = it }, nodeClick = nodeClick)
        val safety = ClickSafety(clock, selfTestPackage = pkg)
        val log = SchedulerLog { android.util.Log.d("PddClickTest", it) }
        val rule = Rule(
            schema = Rule.SCHEMA, id = "selftest.click", name = "点击测试", version = "1", packages = listOf(pkg),
            tasks = listOf(RuleTask("t", "t", listOf("s"))), scenes = listOf(Scene("s", actions = emptyList())),
        )

        suspend fun tapStep(name: String, sel: Selector, nodeClick: Boolean, expect: Target) {
            state.value = RunState.Running
            issue = null
            delay(STEP_GAP_MS)
            val snap = snapshots.capture()
            val target = SelectorEvaluator.target(sel, snap, rule.defaults.capture)
                ?: return line("$name：没找到目标（前台=${snap.foregroundPackage}）", false)
            val before = count(expect)
            val r = Clicker(actuator(nodeClick), safety, state, dispatch, log) { issue = it }.tap(target, snap, rule, name)
            delay(SETTLE_MS)
            val ok = r == TapOutcome.DONE && count(expect) == before + 1
            line("$name：$r，计数 ${before}→${count(expect)}" + (issue?.let { "（$it）" } ?: ""), ok)
        }

        suspend fun popupStep(name: String, d: FakeDialog, expect: Target) {
            state.value = RunState.Running
            showDialog(d)
            delay(DIALOG_MS)
            val before = count(expect)
            val clicker = Clicker(actuator(true), safety, state, dispatch, log) { issue = it }
            val handler = PopupHandler(
                RuleRepository.loadBuiltin(svc).globalPopups, clicker, actuator(true), PopupSampleSink.NONE, state, dispatch, log,
            )
            val r = handler.genericPopups(snapshots.capture(), rule, null, MatchEnv())
            delay(SETTLE_MS)
            val ok = r == PopupOutcome.HANDLED && count(expect) == before + 1 && _ui.value.dialog == null
            line("$name：$r，计数 ${before}→${count(expect)}，弹窗${if (_ui.value.dialog == null) "已关闭" else "仍在"}", ok)
            dismissDialog()
        }

        val total = if (VisionSupport.sdkSupported) 8 else 6
        line("1/$total 节点点击")
        tapStep("普通按钮（节点点击）", Selector(text = NORMAL_TEXT), nodeClick = true, expect = Target.NORMAL)
        line("2/$total 手势点按兜底")
        tapStep("普通按钮（手势点按）", Selector(text = NORMAL_TEXT), nodeClick = false, expect = Target.NORMAL)
        line("3/$total 按描述点图标")
        tapStep("图标按钮（desc）", Selector(desc = ICON_DESC), nodeClick = true, expect = Target.ICON)
        line("4/$total 全局弹窗库")
        popupStep("假弹窗 A → “以后再说”", FakeDialog.LATER, Target.LATER)
        line("5/$total “×”启发式")
        popupStep("假弹窗 B → “×”", FakeDialog.CLOSE_ICON, Target.CLOSE)

        line("6/$total 禁点词")
        state.value = RunState.Running
        issue = null
        delay(STEP_GAP_MS)
        val snap = snapshots.capture()
        val target = SelectorEvaluator.target(Selector(text = PAY_TEXT), snap, rule.defaults.capture)
        if (target == null) {
            line("“立即支付”：没找到目标", false)
        } else {
            val before = count(Target.PAY)
            val r = Clicker(actuator(true), safety, state, dispatch, log) { issue = it }.tap(target, snap, rule, "pay")
            delay(SETTLE_MS)
            val ok = r == TapOutcome.BLOCKED && count(Target.PAY) == before && state.value is RunState.AutoPaused
            line("“立即支付”：$r，状态 ${(state.value as? RunState.AutoPaused)?.reason?.label ?: state.value}，显示“${issue ?: "-"}”", ok)
        }
        // 第 12 轮：视觉兜底（Android 11+）——自绘区里的文字节点树里看不到，只能截图 OCR
        if (VisionSupport.sdkSupported) {
            // 日志文字里不要出现目标原文：OCR 也会读到本页的日志
            line("7/$total 视觉：OCR 点自绘按钮 A（节点里没有文字）")
            visionStep("自绘按钮 A", DRAWN_CLAIM, Target.DRAWN_CLAIM, expectBlocked = false, state, snapshots, rule, safety, log, ::actuator) { issue = it }
            line("8/$total 视觉：自绘按钮 B（禁点词）必须被安全闸门拦截")
            visionStep("自绘按钮 B", DRAWN_DOWNLOAD, Target.DRAWN_DOWNLOAD, expectBlocked = true, state, snapshots, rule, safety, log, ::actuator) { issue = it }
        } else {
            line("视觉兜底：本机 Android 版本低于 11，跳过第 7、8 项")
        }
        val failed = _ui.value.lines.count { it.ok == false }
        line(if (failed == 0) "全部通过" else "有 $failed 项未通过", failed == 0)
    }

    private suspend fun visionStep(
        name: String,
        text: String,
        expect: Target,
        expectBlocked: Boolean,
        state: MutableStateFlow<RunState>,
        snapshots: SnapshotProvider,
        rule: Rule,
        safety: ClickSafety,
        log: SchedulerLog,
        actuator: (Boolean) -> AccessibilityActuator,
        onIssue: (String) -> Unit,
    ) {
        state.value = RunState.Running
        var shown: String? = null
        delay(STEP_GAP_MS)
        val snap = snapshots.capture()
        val t0 = SystemClock.elapsedRealtime()
        val target = SelectorEvaluator.target(Selector(preset = Selector.PRESET_OCR_PREFIX + text), snap, rule.defaults.capture)
        val ms = SystemClock.elapsedRealtime() - t0
        if (target == null) return line("$name：OCR 没找到（截图+识别 ${ms}ms；${VisionSupport.problem() ?: "识别结果里没有这几个字"}）", false)
        val before = count(expect)
        val r = Clicker(actuator(false), safety, state, { e -> if (e is RunEvent.AutoPause) state.value = RunState.AutoPaused(e.reason); true }, log) {
            shown = it; onIssue(it)
        }.tap(target, snap, rule, name)
        delay(SETTLE_MS)
        val ok = if (expectBlocked) r == TapOutcome.BLOCKED && count(expect) == before && state.value is RunState.AutoPaused
        else r == TapOutcome.DONE && count(expect) == before + 1
        line("$name：$r（截图+识别 ${ms}ms），计数 ${before}→${count(expect)}" + (shown?.let { "，显示“$it”" } ?: ""), ok)
    }

    companion object {
        /** 第 12 轮：自绘区的文字（Canvas 直接画，无障碍节点里没有）。 */
        const val DRAWN_CLAIM = "领取奖励"
        const val DRAWN_DOWNLOAD = "立即下载"
        const val NORMAL_TEXT = "普通按钮"
        const val ICON_DESC = "图标按钮"
        const val PAY_TEXT = "立即支付"
        private const val STEP_GAP_MS = 1_300L
        private const val SETTLE_MS = 700L
        private const val DIALOG_MS = 1_000L
    }
}
