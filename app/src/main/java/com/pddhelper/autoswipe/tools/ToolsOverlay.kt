package com.pddhelper.autoswipe.tools

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.pddhelper.autoswipe.app.ui.RuleEditorActivity
import com.pddhelper.autoswipe.app.ui.SamplesActivity
import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.NodeIndex
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.data.SceneSamples
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleParser
import com.pddhelper.autoswipe.service.accessibility.AccessibilitySnapshotProvider
import com.pddhelper.autoswipe.service.accessibility.NodeCapture
import com.pddhelper.autoswipe.service.accessibility.SwipeAccessibilityService
import com.pddhelper.autoswipe.service.foreground.SchedulerController
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.RunStateHub
import com.pddhelper.autoswipe.vision.MlKitOcr
import com.pddhelper.autoswipe.vision.RunVision
import com.pddhelper.autoswipe.vision.Screenshots
import com.pddhelper.autoswipe.vision.VisionFrame
import com.pddhelper.autoswipe.vision.VisionSource
import com.pddhelper.autoswipe.vision.VisionSupport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/**
 * 规则生产工具的悬浮层（第 10 轮，交接书 2.9）：一条可拖动的工具条（检查 / 采样 / 录制 / 关闭），
 * 以及检查器画框层、示教录制状态、试匹配结果卡。
 *
 * 窗口用无障碍服务的 `TYPE_ACCESSIBILITY_OVERLAY`：盖住整个屏幕（含状态栏区域），坐标与节点边界一致，不需要额外权限。
 * **只读**：这里没有任何点击目标 App 的代码（点击只能经过引擎的 Clicker → ClickSafety）。
 * 采集在后台线程，界面在主线程；页面文字只在内存里，只有"采样"会写入应用私有目录。
 */
object ToolsOverlay {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "RuleTools").apply { isDaemon = true } }

    private const val COUNTDOWN_S = 3

    private var service: AccessibilityService? = null
    private var wm: WindowManager? = null
    private var bar: LinearLayout? = null
    private var barLp: WindowManager.LayoutParams? = null
    private lateinit var tvStatus: TextView
    private lateinit var btnInspect: Button
    private lateinit var btnSample: Button
    private lateinit var btnShot: Button
    private lateinit var btnRecord: Button
    private lateinit var btnUndo: Button
    private var inspector: View? = null
    private var resultViews: List<View> = emptyList()
    private var countdown: Runnable? = null

    private val _message = MutableStateFlow<String?>(null)
    /** 工具条最近一条提示（编辑页等也显示）。 */
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _tryMatch = MutableStateFlow<String?>(null)
    /** 最近一次"试匹配"的结论文字（编辑页显示）。 */
    val tryMatchResult: StateFlow<String?> = _tryMatch.asStateFlow()

    val isOpen get() = bar != null

    // ------------------------------------------------------------------ 工具条

    /** 打开工具条。@return null = 成功；否则为原因（无障碍服务没连接）。 */
    fun open(): String? {
        val svc = SwipeAccessibilityService.instance ?: return "无障碍服务未连接：请先在系统设置里开启"
        main.post { if (bar == null) showBar(svc) }
        return null
    }

    fun close() = main.post {
        stopRecording(discard = true)
        removeInspector()
        removeResult()
        cancelCountdown()
        bar?.let { b -> runCatching { wm?.removeView(b) } }
        bar = null
        service = null
    }

    /** 无障碍服务断开时调用：窗口随服务失效，清理状态。 */
    fun onServiceGone() = main.post {
        recording?.running = false
        recording = null
        bar = null; inspector = null; resultViews = emptyList(); service = null; wm = null
        cancelCountdown()
    }

    private fun showBar(svc: AccessibilityService) {
        service = svc
        val w = svc.getSystemService(WindowManager::class.java).also { wm = it }
        val ctx: Context = svc
        tvStatus = text(ctx, "规则工具：切到目标 App 后点按钮（3 秒后采集）", 12f).apply { maxWidth = dp(ctx, 260) }
        btnInspect = button(ctx, "检查") { startCountdown("检查") { inspect() } }
        btnSample = button(ctx, "采样") { startCountdown("采样") { sample(withShot = false) } }
        // 第 12 轮：采样附带截图 + OCR（Android 11+）
        btnShot = button(ctx, "采样+截图") { startCountdown("采样+截图") { sample(withShot = true) } }
            .apply { if (!VisionSupport.sdkSupported) visibility = View.GONE }
        btnRecord = button(ctx, "录制") { if (recording == null) startRecording() else stopRecording(discard = false) }
        btnUndo = button(ctx, "撤销") { undoStep() }.apply { visibility = View.GONE }
        val close = button(ctx, "✕") { close() }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            listOf(btnInspect, btnSample, btnShot, btnRecord, btnUndo, close).forEach { addView(it) }
        }
        val b = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6))
            background = GradientDrawable().apply { cornerRadius = dp(ctx, 12).toFloat(); setColor(0xE6212121.toInt()) }
            addView(tvStatus)
            addView(row)
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(ctx, 12); y = dp(ctx, 96) }
        dragBy(tvStatus, b, lp)
        w.addView(b, lp)
        bar = b
        barLp = lp
    }

    private fun status(msg: String) {
        _message.value = msg
        main.post { if (bar != null) tvStatus.text = msg }
    }

    private fun startCountdown(what: String, action: () -> Unit) {
        cancelCountdown()
        var left = COUNTDOWN_S
        val r = object : Runnable {
            override fun run() {
                if (left <= 0) { countdown = null; status("$what：采集中…"); action(); return }
                status("$what：$left 秒后采集当前页面（请切到目标 App）")
                left--
                main.postDelayed(this, 1000)
            }
        }
        countdown = r
        main.post(r)
    }

    private fun cancelCountdown() { countdown?.let(main::removeCallbacks); countdown = null }

    // ------------------------------------------------------------------ 采集

    private class Capture(val snapshot: ScreenSnapshot, val limits: CaptureLimits, val rule: Rule?)

    /** 在后台线程采集当前页面；前台不是可检查的 App 时给出原因。[vision] 非空 = 快照可以截图（试匹配 ocr: 选择器、采样附带截图）。 */
    private fun capture(svc: AccessibilityService, vision: VisionSource = VisionSource.NONE): Pair<Capture?, String?> {
        val snap = AccessibilitySnapshotProvider(svc, vision = vision).capture()
        val pkg = snap.foregroundPackage ?: return null to "前台 App 未确认，请稍后再试"
        if (pkg == svc.packageName) return null to "当前是本应用：请在倒计时内切到目标 App"
        if (RuleParser.isSystemPackage(pkg) || snap.foregroundIsHome) return null to "当前是系统界面/桌面（$pkg），不采集"
        val rule = SchedulerController.ruleSet().first?.select(pkg, eligibleForWildcard = true)
        val limits = rule?.takeIf { !it.isWildcard }?.defaults?.capture ?: CaptureLimits.DEFAULT
        snap.windows(limits)
        return Capture(snap, limits, rule) to null
    }

    private fun inspect() {
        val svc = service ?: return
        worker.execute {
            val (c, err) = capture(svc)
            if (c == null) { status("检查：$err"); return@execute }
            val model = InspectorModel(c.snapshot, c.limits)
            main.post { showInspector(svc, model) }
            status("检查：${c.snapshot.foregroundPackage} 共 ${model.clickable.size} 个可点击控件，点框查看")
        }
    }

    private fun sample(withShot: Boolean) {
        val svc = service ?: return
        worker.execute {
            // 采样+截图：截图前先藏起工具条（不拍进截图），截图并做 OCR，OCR 结果随快照写进 json，截图另存同名 png
            val shot: Bitmap? = if (withShot && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) takeShotHidingBar(svc) else null
            if (withShot && shot == null) { status("采样+截图：${Screenshots.lastError ?: "截图不可用"}"); return@execute }
            val frame = shot?.let { b -> MlKitOcr.recognize(b).let { r -> VisionFrame(b.width, b.height, 0, null, {}) { r } } }
            val (c, err) = capture(svc, frame?.let { f -> VisionSource { f } } ?: VisionSource.NONE)
            if (c == null) { shot?.recycle(); status("采样：$err"); return@execute }
            c.snapshot.visionFrame("sample")?.ocr()
            val s = runCatching {
                SceneSamples.save(svc, c.snapshot, SampleNaming.group(c.rule?.takeIf { !it.isWildcard }?.id, c.snapshot.foregroundPackage), limits = c.limits)
            }.getOrElse { shot?.recycle(); status("采样失败：${it.message}"); return@execute }
            val shotOk = shot?.let { SceneSamples.saveShot(s, it).also { _ -> it.recycle() } }
            val extra = when (shotOk) {
                null -> ""
                true -> frame?.ocr()?.let { "，含截图与 ${it.lines.size} 行 OCR" } ?: "，含截图（OCR 不可用：${MlKitOcr.failure}）"
                false -> "，截图保存失败"
            }
            status("已采样：${s.group}/${s.name}$extra（到“采样管理”里改名、导出）")
        }
    }

    /** 藏起工具条后截图（API 30+，后台线程）。 */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private fun takeShotHidingBar(svc: AccessibilityService): Bitmap? {
        main.post { bar?.visibility = View.INVISIBLE }
        Thread.sleep(250)
        try {
            return Screenshots.take(svc).bitmap
        } finally {
            main.post { bar?.visibility = View.VISIBLE }
        }
    }

    // ------------------------------------------------------------------ 检查器

    @SuppressLint("SetTextI18n")
    private fun showInspector(svc: AccessibilityService, model: InspectorModel) {
        removeInspector()
        val ctx: Context = svc
        val root = FrameLayout(ctx)
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10))
            background = GradientDrawable().apply { cornerRadius = dp(ctx, 12).toFloat(); setColor(0xF0212121.toInt()) }
            visibility = View.GONE
        }
        val screenH = svc.resources.displayMetrics.heightPixels
        val scroll = MaxHeightScrollView(ctx, (screenH * 0.45).toInt()).apply { addView(card) }
        val cardLp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM; setMargins(dp(ctx, 8), dp(ctx, 8), dp(ctx, 8), dp(ctx, 24))
        }
        lateinit var view: InspectorView
        view = InspectorView(ctx, model) { e ->
            if (e == null) { card.visibility = View.GONE; return@InspectorView }
            fillCard(ctx, card, model, e)
            card.visibility = View.VISIBLE
            // 卡片放在选中控件的另一半屏，不挡住它
            cardLp.gravity = if (e.centerY > screenH / 2) Gravity.TOP else Gravity.BOTTOM
            cardLp.topMargin = if (cardLp.gravity == Gravity.TOP) dp(ctx, 48) else dp(ctx, 8)
            scroll.layoutParams = cardLp
        }
        root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(scroll, cardLp)
        val tools = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button(ctx, "文字节点") { view.showLabels = !view.showLabels })
            addView(button(ctx, "关闭检查器") { removeInspector() })
        }
        root.addView(tools, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.END; topMargin = dp(ctx, 36); rightMargin = dp(ctx, 8)
        })
        wm?.addView(root, fullScreenLp(touchable = true))
        inspector = root
    }

    @SuppressLint("SetTextI18n")
    private fun fillCard(ctx: Context, card: LinearLayout, model: InspectorModel, e: NodeIndex.Entry) {
        card.removeAllViews()
        card.addView(text(ctx, "控件信息", 14f, bold = true))
        for ((k, v) in model.info(e)) card.addView(text(ctx, "$k：${v.take(120)}", 12f))
        val sugs = model.suggestions(e)
        card.addView(text(ctx, if (sugs.isEmpty()) "没有能唯一命中它的选择器" else "选择器（已回验，最稳定的在前）", 14f, bold = true).apply { setPadding(0, dp(ctx, 8), 0, dp(ctx, 2)) })
        for (s in sugs.take(4)) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val t = text(ctx, "${s.kind.label}\n${s.json}", 11f).apply { typeface = Typeface.MONOSPACE }
            row.addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(button(ctx, "复制") { copy(ctx, s.json); status("已复制选择器（${s.kind.label}）") })
            card.addView(row)
        }
    }

    private fun removeInspector() {
        inspector?.let { v -> runCatching { wm?.removeView(v) } }
        inspector = null
    }

    private fun copy(ctx: Context, text: String) {
        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("selector", text))
    }

    // ------------------------------------------------------------------ 试匹配

    /**
     * "用当前屏幕试匹配"：3 秒后采集前台页面，检查 [rule] 的场景 [sceneId]，结果显示在悬浮卡片上（并高亮命中的控件），
     * 同时写入 [tryMatchResult] 供编辑页显示。@return null = 已开始；否则为原因。
     */
    fun tryMatch(rule: Rule, sceneId: String): String? {
        open()?.let { return it }
        _tryMatch.value = null
        main.post {
            startCountdown("试匹配 $sceneId") {
                val svc = service ?: return@startCountdown
                worker.execute {
                    // 第 12 轮：试匹配也能检查 ocr: 选择器与"×"模板兜底（按需截图，用完释放）
                    val vision = RunVision()
                    val (c, err) = capture(svc, vision.sourceFor(svc))
                    if (c == null) { vision.close(); status("试匹配：$err"); _tryMatch.value = "未完成：$err"; return@execute }
                    val env = SchedulerController.matchEnv(rule).copy(limits = c.limits)
                    val report = try { TryMatch.run(rule, sceneId, c.snapshot, env) } finally { vision.close() }
                    val summary = report?.summary() ?: "规则里没有场景 $sceneId"
                    _tryMatch.value = summary
                    status(if (report?.matched == true) "试匹配：命中" else "试匹配：未命中")
                    main.post { showResult(svc, summary, report?.taps?.mapNotNull { it.bounds }.orEmpty()) }
                }
            }
        }
        return null
    }

    /** 信息卡最多占屏幕高度的一部分，超出部分可滚动。 */
    private class MaxHeightScrollView(ctx: Context, private val maxPx: Int) : ScrollView(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(maxPx, View.MeasureSpec.AT_MOST))
    }

    private class HighlightView(ctx: Context, val boxes: List<IntArray>) : View(ctx) {
        private val p = Paint().apply { color = Color.argb(255, 233, 30, 99); style = Paint.Style.STROKE; strokeWidth = 3f * ctx.resources.displayMetrics.density }
        private val loc = IntArray(2)
        override fun onDraw(c: Canvas) {
            getLocationOnScreen(loc)
            for (b in boxes) c.drawRect(Rect(b[0] - loc[0], b[1] - loc[1], b[2] - loc[0], b[3] - loc[1]), p)
        }
    }

    private fun showResult(svc: AccessibilityService, summary: String, boxes: List<IntArray>) {
        removeResult()
        val ctx: Context = svc
        val hl = HighlightView(ctx, boxes)
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10))
            background = GradientDrawable().apply { cornerRadius = dp(ctx, 12).toFloat(); setColor(0xF0212121.toInt()) }
            addView(text(ctx, "试匹配结果", 14f, bold = true))
            addView(text(ctx, summary, 12f))
            addView(button(ctx, "关闭") { removeResult() })
        }
        val cardLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.BOTTOM; y = dp(ctx, 24) }
        wm?.addView(hl, fullScreenLp(touchable = false))
        wm?.addView(card, cardLp)
        resultViews = listOf(hl, card)
    }

    private fun removeResult() {
        resultViews.forEach { v -> runCatching { wm?.removeView(v) } }
        resultViews = emptyList()
    }

    // ------------------------------------------------------------------ 示教录制

    private class Session(val recorder: TeachRecorder, val startedAt: Long) {
        @Volatile var running = true
        val missed = mutableListOf<Int>()
    }

    @Volatile
    private var recording: Session? = null

    private fun startRecording() {
        val svc = service as? SwipeAccessibilityService ?: return
        val st = RunStateHub.state.value
        if (st != RunState.Idle && st != RunState.Stopped && st !is RunState.Error) {
            status("录制：请先停止运行（运行中的自动点击会被录进去）"); return
        }
        removeInspector()
        val session = Session(TeachRecorder(svc.packageName), SystemClock.elapsedRealtime())
        recording = session
        svc.setClickEventsEnabled(true)
        btnRecord.text = "停止"
        btnUndo.visibility = View.VISIBLE
        btnInspect.isEnabled = false
        btnSample.isEnabled = false
        status("● 录制中：在目标 App 里手动走一遍流程（点按钮、等广告、点关闭）")
        // 每秒采一张页面快照：用来判断换页、给"点击前的页面"兜底、发现没录到的点击
        worker.execute(object : Runnable {
            override fun run() {
                if (!session.running) return
                val snap = runCatching { AccessibilitySnapshotProvider(svc).capture().also { it.windows(CaptureLimits.DEFAULT) } }.getOrNull()
                if (snap != null) {
                    val before = session.recorder.steps.size
                    session.recorder.onPage(SystemClock.elapsedRealtime(), snap)
                    if (session.recorder.steps.size > before) {
                        session.missed += session.recorder.steps.size
                        status("● 第 ${session.recorder.steps.size} 步没录到点击（自绘页面），生成草稿时会标出，请手动补规则")
                    }
                }
                if (session.running) main.postDelayed({ worker.execute(this) }, PAGE_INTERVAL_MS)
            }
        })
    }

    /** 无障碍服务转发：录制中的点击事件（主线程）。点击时立刻采一张快照（页面通常还没切换）。 */
    fun onViewClicked(svc: AccessibilityService, event: AccessibilityEvent) {
        val session = recording ?: return
        val src = event.source
        val info = try {
            val r = Rect()
            src?.getBoundsInScreen(r)
            ClickInfo(
                pkg = event.packageName?.toString(),
                className = src?.className?.toString() ?: event.className?.toString(),
                viewId = src?.viewIdResourceName,
                text = src?.text?.toString() ?: event.text?.joinToString("")?.takeIf { it.isNotBlank() },
                desc = src?.contentDescription?.toString() ?: event.contentDescription?.toString(),
                left = r.left, top = r.top, right = r.right, bottom = r.bottom,
            )
        } finally {
            src?.let(NodeCapture::recycleCompat)
        }
        if (info.pkg == svc.packageName) return // 本应用（工具条、录制按钮）的点击
        val now = SystemClock.elapsedRealtime()
        val snap = runCatching { AccessibilitySnapshotProvider(svc).capture().also { it.windows(CaptureLimits.DEFAULT) } }.getOrNull()
        worker.execute {
            if (!session.running) return@execute
            val step = session.recorder.onClick(now, info, snap)
            if (step == null) { status("● 忽略了一次其他 App / 系统界面的点击"); return@execute }
            val what = step.target?.let { SelectorSuggester.describe(it.node) } ?: "（没找回控件，草稿里会标出）"
            status("● 第 ${session.recorder.steps.size} 步：点击 $what")
        }
    }

    /** 无障碍服务转发：用户开始触摸屏幕（发现没录到的点击用）。 */
    fun onTouchStart() {
        val session = recording ?: return
        val now = SystemClock.elapsedRealtime()
        worker.execute { session.recorder.onTouch(now) }
    }

    private fun undoStep() {
        val session = recording ?: return
        worker.execute {
            val ok = session.recorder.undo()
            status(if (ok) "● 已撤销，剩 ${session.recorder.steps.size} 步" else "● 还没有录到步骤")
        }
    }

    private fun stopRecording(discard: Boolean) {
        val session = recording ?: return
        session.running = false
        recording = null
        (service as? SwipeAccessibilityService)?.setClickEventsEnabled(false)
        if (bar != null) {
            btnRecord.text = "录制"
            btnUndo.visibility = View.GONE
            btnInspect.isEnabled = true
            btnSample.isEnabled = true
        }
        if (discard) return
        val svc = service ?: return
        worker.execute {
            val rec = session.recorder
            val pkg = rec.targetPackage
            if (rec.steps.isEmpty() || pkg == null) { status("录制结束：没有录到目标 App 里的点击"); return@execute }
            val label = runCatching { svc.packageManager.getApplicationLabel(svc.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrNull()
            val version = DateTimeFormatter.ofPattern("yyyy.MM.dd").format(LocalDateTime.now())
            val draft = RuleDraftBuilder.build(rec.steps, pkg, label, version)
                ?: run { status("录制结束：没有可用的步骤"); return@execute }
            val file = RuleDrafts.save(svc, draft)
            status("录制结束：${rec.steps.size} 步，已生成规则草稿")
            main.post {
                svc.startActivity(
                    Intent(svc, RuleEditorActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(RuleEditorActivity.EXTRA_FILE, file.absolutePath)
                        .putExtra(RuleEditorActivity.EXTRA_NOTES, draft.notes.joinToString("\n")),
                )
            }
        }
    }

    /** 采样管理页（工具条外的入口用）。 */
    fun openSamples(ctx: Context) = ctx.startActivity(Intent(ctx, SamplesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private const val PAGE_INTERVAL_MS = 1000L

    // ------------------------------------------------------------------ 小工具

    private fun fullScreenLp(touchable: Boolean) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    private fun text(ctx: Context, s: String, sp: Float, bold: Boolean = false) = TextView(ctx).apply {
        text = s
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun button(ctx: Context, s: String, onClick: () -> Unit) = Button(ctx).apply {
        text = s
        isAllCaps = false
        minWidth = 0; minimumWidth = 0
        minHeight = dp(ctx, 36); minimumHeight = dp(ctx, 36)
        setPadding(dp(ctx, 10), 0, dp(ctx, 10), 0)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setOnClickListener { onClick() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun dragBy(handle: View, win: View, lp: WindowManager.LayoutParams) {
        var dx = 0f; var dy = 0f; var x0 = 0; var y0 = 0
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; x0 = lp.x; y0 = lp.y }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = (x0 + e.rawX - dx).toInt().coerceAtLeast(0)
                    lp.y = (y0 + e.rawY - dy).toInt().coerceAtLeast(0)
                    runCatching { wm?.updateViewLayout(win, lp) }
                }
            }
            true
        }
    }
}
