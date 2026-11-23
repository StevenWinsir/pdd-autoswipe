package com.pddhelper.autoswipe.service.accessibility

import android.os.Build
import android.widget.Toast
import com.pddhelper.autoswipe.PddApp
import com.pddhelper.autoswipe.data.AppData
import com.pddhelper.autoswipe.data.LogExporter
import com.pddhelper.autoswipe.guard.LearnResult
import com.pddhelper.autoswipe.guard.PageClassifier
import com.pddhelper.autoswipe.guard.PageFeatures
import com.pddhelper.autoswipe.guard.PageKind
import com.pddhelper.autoswipe.guard.VideoRuleLearner
import com.pddhelper.autoswipe.guard.WinLite
import com.pddhelper.autoswipe.guard.WindowPicker
import android.view.accessibility.AccessibilityNodeInfo
import com.pddhelper.autoswipe.service.foreground.SchedulerController
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.RunStateHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 页面校准：用户切到拼多多的视频页（或非视频页）后，倒计时结束时连续采 3 份页面结构，
 * 学出"本机视频页"的规则并保存（见 [VideoRuleLearner]）。只读结构，不读文字，不点击任何控件。
 * 同时把采到的页面结构写进诊断文件（不含文字内容），用户可导出交给开发者。
 */
object PageCalibrator {
    data class CalState(val running: Boolean = false, val countdown: Int = 0, val message: String = "")

    const val COUNTDOWN_S = 8
    private const val SAMPLES = 3
    private const val WAIT_TARGET_S = 20
    private const val DUMP_MAX_BYTES = 1_500_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private val _state = MutableStateFlow(CalState())
    val state: StateFlow<CalState> = _state.asStateFlow()

    private fun toast(msg: String) = scope.launch(Dispatchers.Main) {
        Toast.makeText(PddApp.instance, msg, Toast.LENGTH_LONG).show()
    }

    @Synchronized
    fun start(isVideoPage: Boolean) {
        if (job?.isActive == true) return
        val st = RunStateHub.state.value
        if (st == RunState.Running || st is RunState.AutoPaused || st == RunState.ManualPaused || st == RunState.Resting) {
            _state.value = CalState(message = "请先停止运行，再进行页面校准。")
            return
        }
        if (SwipeAccessibilityService.instance == null) {
            _state.value = CalState(message = "无障碍服务未连接，无法采集。")
            return
        }
        val what = if (isVideoPage) "视频页" else "非视频页（如首页/商品页）"
        job = scope.launch {
            toast("${COUNTDOWN_S} 秒后开始采集：请现在切换到拼多多的$what，并保持不动（倒计时结束时会震动，之后最多再等 ${WAIT_TARGET_S} 秒让拼多多出现在前台）")
            for (i in COUNTDOWN_S downTo 1) {
                _state.value = CalState(true, i, "请切换到拼多多的$what，${i} 秒后采集…")
                delay(1000)
            }
            _state.value = CalState(true, 0, "采集中…（正在等拼多多出现在前台，最多 ${WAIT_TARGET_S} 秒）")
            VibrateAlert(PddApp.instance).alert(AutoPauseReason.NOT_VIDEO_PAGE)
            val msg = try { capture(isVideoPage) } catch (e: Exception) { "采集失败：${e.message}" }
            _state.value = CalState(false, 0, msg)
            toast(msg)
        }
    }

    private class Found(val root: AccessibilityNodeInfo?, val summary: String, val via: String)

    /** 先看窗口列表（不依赖"活动窗口"），再退回活动窗口；轮询至多 [maxWaitS] 秒。取到的 root 由调用方回收。 */
    private suspend fun awaitTarget(svc: SwipeAccessibilityService, maxWaitS: Int): Found {
        val target = SchedulerController.guardConfig.targetPackage
        var last = Found(null, "（未取到）", "none")
        val deadline = System.currentTimeMillis() + maxWaitS * 1000L
        while (true) {
            last = findOnce(svc, target)
            if (last.root != null || System.currentTimeMillis() >= deadline) return last
            delay(500)
        }
    }

    private fun findOnce(svc: SwipeAccessibilityService, target: String): Found {
        val wins = try { svc.windows.orEmpty() } catch (_: RuntimeException) { emptyList() }
        val roots = wins.map { w -> try { w.root } catch (_: RuntimeException) { null } }
        val lite = wins.mapIndexed { i, w -> WinLite(w.type, w.layer, roots[i]?.packageName?.toString(), w.isActive) }
        val idx = WindowPicker.pickTarget(lite, target)
        val summary = WindowPicker.summary(lite)
        var chosen: AccessibilityNodeInfo? = null
        if (idx != null) chosen = roots[idx]
        roots.forEachIndexed { i, r -> if (r != null && r !== chosen) NodeCapture.recycleCompat(r) }
        wins.forEach { try { it.recycle() } catch (_: RuntimeException) { } }
        if (chosen != null) return Found(chosen, summary, "windows")
        // 退回活动窗口
        val active = try { svc.rootInActiveWindow } catch (_: RuntimeException) { null }
        if (active != null) {
            if (active.packageName?.toString() == target) return Found(active, summary, "active")
            NodeCapture.recycleCompat(active)
        }
        return Found(null, summary, "none")
    }

    private suspend fun capture(isVideoPage: Boolean): String {
        val samples = ArrayList<PageFeatures>()
        val dumpSb = StringBuilder()
        var builtIn: PageKind? = null
        repeat(SAMPLES) { i ->
            val svc = SwipeAccessibilityService.instance ?: return "无障碍服务已断开，采集中止。"
            // 第一份样本：最多等 WAIT_TARGET_S 秒，等拼多多出现在前台（切换动画/开屏页/桌面手势层都可能让前台慢一拍）
            val found = awaitTarget(svc, if (i == 0) WAIT_TARGET_S else 3)
            val root = found.root ?: return "没有在前台找到拼多多（已等待 ${if (i == 0) WAIT_TARGET_S else 3} 秒）。" +
                "系统看到的窗口：${found.summary}。请确认已切换到拼多多视频页后重试；若一直如此，请把这行文字告诉开发者。"
            try {
                val lite = NodeCapture.toLite(root)
                val f = PageFeatures.extract(lite)
                samples += f
                if (i == 0) {
                    builtIn = PageClassifier.classify(lite).kind
                    dumpSb.append("=== ").append(if (isVideoPage) "VIDEO" else "NON-VIDEO").append(" sample ")
                        .append(System.currentTimeMillis()).append(" builtInKind=").append(builtIn)
                        .append(" via=").append(found.via).append(" windows=").append(found.summary).append('\n')
                        .append("features=").append(f.encode()).append('\n')
                        .append(NodeCapture.dump(root)).append('\n')
                }
            } finally {
                NodeCapture.recycleCompat(root)
            }
            if (i < SAMPLES - 1) delay(700)
        }
        withContext(Dispatchers.IO) { appendDump(dumpSb.toString()) }

        val cur = AppData.settings.value
        val pos = if (isVideoPage) VideoRuleLearner.capped(cur.calibPositives, samples) else cur.calibPositives
        val neg = if (!isVideoPage) VideoRuleLearner.capped(cur.calibNegatives, samples) else cur.calibNegatives
        val result = VideoRuleLearner.learn(pos, neg)
        AppData.updateSettings {
            it.copy(
                calibPositives = pos, calibNegatives = neg,
                learnedRule = if (result is LearnResult.Ok) result.rule else it.learnedRule,
            )
        }
        val head = "已采集 ${samples.size} 份${if (isVideoPage) "视频页" else "非视频页"}样本（视频 ${pos.size} / 非视频 ${neg.size}）。"
        return head + when (result) {
            is LearnResult.Ok -> "校准成功：本机视频页特征＝${result.rule.describe()}。"
            is LearnResult.Fail -> if (!isVideoPage && cur.learnedRule == null && pos.size < VideoRuleLearner.MIN_POSITIVES) "接下来请采集“视频页”样本。" else result.reason
        } + if (isVideoPage && builtIn != null && builtIn != PageKind.VIDEO && builtIn != PageKind.UNKNOWN)
            "（注意：内置规则把该页判为“${builtIn!!.name}”，若确实是视频页，请导出诊断文件。）" else ""
    }

    /** 清除校准：回到内置规则。 */
    fun reset() {
        AppData.updateSettings { it.copy(learnedRule = null, calibPositives = emptyList(), calibNegatives = emptyList()) }
        _state.value = CalState(message = "已清除校准，恢复使用内置规则。")
    }

    // ------------------------------------------------------------ 诊断文件

    private fun dumpFile() = File(PddApp.instance.filesDir, "page-structure.txt")

    private fun appendDump(text: String) {
        val f = dumpFile()
        if (f.exists() && f.length() > DUMP_MAX_BYTES) f.delete()
        f.appendText(text, Charsets.UTF_8)
    }

    fun hasDump(): Boolean = dumpFile().let { it.exists() && it.length() > 0 }

    fun clearDump() { dumpFile().delete() }

    /** 导出页面结构诊断文件到“下载”（Android 8/9 为应用专属目录）。 */
    fun exportDump(): LogExporter.Result {
        val f = dumpFile()
        if (!f.exists() || f.length() == 0L) return LogExporter.Result(false, "还没有诊断数据。请先做一次采集。")
        val header = "# 页面结构诊断（不含文字内容） Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) ${Build.MANUFACTURER} ${Build.MODEL}\n"
        return LogExporter.exportText(PddApp.instance, "autoswipe-page-structure", header + f.readText(Charsets.UTF_8))
    }
}
