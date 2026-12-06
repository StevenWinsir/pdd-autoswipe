package com.pddhelper.autoswipe.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.pddhelper.autoswipe.data.OverlaySide
import com.pddhelper.autoswipe.engine.gesture.PixelRect
import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.displayText

/** 悬浮窗动作回调：只发"意图"，不直接改状态（1.4）。 */
interface OverlayCallbacks {
    fun onStart()
    fun onPause()
    fun onResume()
    fun onStop()
    /** 第 10 轮：打开规则工具条（检查 / 采样 / 录制）。 */
    fun onTools() {}
    /** 拖动松手并吸附后，位置变化，用于记忆。 */
    fun onPlacementChanged(side: OverlaySide, yFraction: Float)
}

/** 面板需要显示的快照。 */
data class OverlayModel(
    val state: RunState = RunState.Idle,
    val stats: SchedulerStats = SchedulerStats(),
    val profileName: String = "",
    val nextSwipeAtMs: Long? = null,
    val runStartedAtMs: Long? = null,
    /** 最近一次手势失败原因 / 被安全闸门拦截的文字（仅“无法执行手势”“安全闸门已拦截”“点击过于频繁”暂停时显示）。 */
    val issue: String? = null,
    /** 第 9 轮：App · 任务 · 场景 · 倒计时。 */
    val context: com.pddhelper.autoswipe.automation.runner.RunContext = com.pddhelper.autoswipe.automation.runner.RunContext(),
)

/**
 * 悬浮球 + 展开面板（2.5），挂在 WindowManager 上的普通 View，运行在主线程。
 * - 不抢焦点（FLAG_NOT_FOCUSABLE | NOT_TOUCH_MODAL）；窗口只有球/面板那么大，其余区域的触摸照常交给拼多多。
 * - 拖动、松手吸附左右边缘；位置以（边, 纵向比例）记忆。
 * - 所占矩形实时写入 [OverlayZones]，手势生成时避开。
 * - 运行期间带 FLAG_KEEP_SCREEN_ON（保持亮屏，无需唤醒锁权限）；"运行时隐藏"只把 View 设为 GONE，窗口保留，亮屏标志仍然有效。
 */
class OverlayController(
    context: Context,
    private val callbacks: OverlayCallbacks,
) {
    private val ctx: Context = android.view.ContextThemeWrapper(context, android.R.style.Theme_Material_Light_NoActionBar)
    private val wm: WindowManager = context.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    private val ballPx = dp(48)
    private val panelWidthPx = dp(224)

    private var root: LinearLayout? = null
    private lateinit var ball: TextView
    private lateinit var panel: LinearLayout
    private lateinit var tvStatus: TextView
    private lateinit var tvCounts: TextView
    private lateinit var tvNext: TextView
    private lateinit var tvProfile: TextView
    private lateinit var btnStart: Button
    private lateinit var btnPause: Button
    private lateinit var btnStop: Button
    private lateinit var btnTools: Button
    private lateinit var lp: WindowManager.LayoutParams

    private var side = OverlaySide.RIGHT
    private var yFraction = 0.3f
    private var expanded = false
    private var hidden = false
    private var keepScreenOn = false
    private var model = OverlayModel()
    private var nowMs: () -> Long = { 0L }

    val isShown get() = root != null
    val isExpanded get() = expanded

    fun show(side: OverlaySide, yFraction: Float, nowMs: () -> Long) {
        if (root != null) return
        this.side = side
        this.yFraction = yFraction
        this.nowMs = nowMs
        buildViews()
        lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            BASE_FLAGS,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        wm.addView(root, lp)
        applyPosition()
        render(model)
    }

    fun destroy() {
        handler.removeCallbacksAndMessages(null)
        root?.let { runCatching { wm.removeView(it) } }
        root = null
        OverlayZones.update(null)
    }

    /** 屏幕旋转/尺寸变化后重新定位。 */
    fun onConfigurationChanged() { if (root != null) applyPosition() }

    fun render(m: OverlayModel) {
        model = m
        val r = root ?: return
        val s = m.state
        (ball.background as GradientDrawable).setColor(OverlayColors.forState(s))
        tvStatus.text = s.displayText()
        tvProfile.text = m.context.describe(nowMs()) ?: "方案：${m.profileName}"
        val active = s == RunState.Running || s is RunState.AutoPaused || s == RunState.ManualPaused || s == RunState.Resting
        btnStart.isEnabled = s == RunState.Idle || s == RunState.Stopped
        btnPause.text = if (s == RunState.ManualPaused) "继续" else "暂停"
        btnPause.isEnabled = active
        btnStop.isEnabled = active
        refreshTimes()
        // 保持亮屏：只在"一次运行进行中"时开启
        if (keepScreenOn != active) {
            keepScreenOn = active
            lp.flags = if (active) BASE_FLAGS or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else BASE_FLAGS
            runCatching { wm.updateViewLayout(r, lp) }
        }
    }

    /** 隐藏/显示悬浮球（"运行时隐藏悬浮球"）。窗口保留，亮屏标志不受影响。 */
    fun setHidden(h: Boolean) {
        if (hidden == h) return
        hidden = h
        val r = root ?: return
        r.visibility = if (h) View.GONE else View.VISIBLE
        if (h) expanded = false
        applyPosition()
    }

    /** 每秒调用：刷新计数、运行时长与倒计时。 */
    fun refreshTimes() {
        if (root == null || !expanded) return
        val m = model
        val started = m.runStartedAtMs
        val active = m.state == RunState.Running || m.state is RunState.AutoPaused ||
            m.state == RunState.ManualPaused || m.state == RunState.Resting
        val elapsed = if (active && started != null) ((nowMs() - started) / 1000).coerceAtLeast(0) else 0
        tvCounts.text = "已上滑 ${m.stats.swipes} 次 · 运行 %02d:%02d:%02d".format(elapsed / 3600, elapsed / 60 % 60, elapsed % 60)
        m.context.describe(nowMs())?.let { tvProfile.text = it }
        val next = m.nextSwipeAtMs
        tvNext.text = if (m.state == RunState.Running && next != null) {
            "下次滑动：${((next - nowMs() + 999) / 1000).coerceAtLeast(0)} 秒后"
        } else if (m.state is RunState.AutoPaused && m.state.reason.showsDetail && m.issue != null) {
            if (m.state.reason == com.pddhelper.autoswipe.state.AutoPauseReason.GESTURE_UNAVAILABLE) "原因：${m.issue}" else m.issue
        } else "下次滑动：—"
    }

    // ---------------------------------------------------------------- views

    private fun buildViews() {
        ball = TextView(ctx).apply {
            text = "滑"
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(16f))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(OverlayColors.IDLE)
                setStroke(dp(2), 0xCCFFFFFF.toInt())
            }
            alpha = 0.92f
            layoutParams = LinearLayout.LayoutParams(ballPx, ballPx)
            setOnTouchListener(::onBallTouch)
        }
        tvStatus = label(bold = true)
        tvCounts = label()
        tvNext = label()
        tvProfile = label()
        btnStart = button("开始") { callbacks.onStart() }
        btnPause = button("暂停") {
            if (model.state == RunState.ManualPaused) callbacks.onResume() else callbacks.onPause()
        }
        btnStop = button("停止") { callbacks.onStop() }
        btnTools = button("工具") { callbacks.onTools() }
        val buttons = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            listOf(btnStart, btnPause, btnStop, btnTools).forEach {
                addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
            }
        }
        panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(0xE6212121.toInt())
            }
            addView(tvStatus); addView(tvCounts); addView(tvNext); addView(tvProfile)
            addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            visibility = View.GONE
        }
        root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(ball)
            addView(panel, LinearLayout.LayoutParams(panelWidthPx, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        }
    }

    /** sp → px，但字体放大系数最多按 1.3 计：悬浮窗尺寸固定且要避开手势区，系统字体特别大时不让它撑满屏幕。 */
    private fun spPx(sp: Float): Float =
        sp * minOf(ctx.resources.configuration.fontScale, 1.3f) * ctx.resources.displayMetrics.density

    private fun label(bold: Boolean = false) = TextView(ctx).apply {
        setTextColor(0xFFFFFFFF.toInt())
        setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(if (bold) 15f else 12f))
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(1), 0, dp(1))
    }

    private fun button(text: String, onClick: () -> Unit) = Button(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(13f))
        minWidth = 0; minHeight = dp(36)
        setPadding(0, 0, 0, 0)
        isAllCaps = false
        setOnClickListener { onClick(); scheduleCollapse() }
    }

    // ---------------------------------------------------------------- 位置与拖动

    private var downRawX = 0f
    private var downRawY = 0f
    private var downLpX = 0
    private var downLpY = 0
    private var dragging = false

    private fun onBallTouch(v: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = e.rawX; downRawY = e.rawY
                downLpX = lp.x; downLpY = lp.y
                dragging = false
                handler.removeCallbacks(collapseRunnable)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downRawX
                val dy = e.rawY - downRawY
                if (!dragging && (dx * dx + dy * dy) > slop * slop) {
                    dragging = true
                    if (expanded) { // 拖动时先收起：球在窗口里的位置不变（球贴窗口 START 或 END）
                        val loc = IntArray(2)
                        ball.getLocationOnScreen(loc)
                        expanded = false
                        panel.visibility = View.GONE
                        lp.x = loc[0]; lp.y = loc[1]
                        downLpX = lp.x; downLpY = lp.y
                    }
                }
                if (dragging) {
                    val (sw, sh) = screenSize()
                    lp.x = (downLpX + dx).toInt().coerceIn(0, (sw - ballPx).toInt().coerceAtLeast(0))
                    lp.y = (downLpY + dy).toInt().coerceIn(0, (sh - ballPx).toInt().coerceAtLeast(0))
                    root?.let { runCatching { wm.updateViewLayout(it, lp) } }
                    publishZone()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    val (sw, sh) = screenSize()
                    val p = OverlayGeometry.snap(lp.x.toFloat(), lp.y.toFloat(), ballPx.toFloat(), sw, sh)
                    side = p.side; yFraction = p.yFraction
                    applyPosition()
                    callbacks.onPlacementChanged(side, yFraction)
                } else {
                    v.performClick()
                    toggleExpanded()
                }
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }

    private fun toggleExpanded() {
        expanded = !expanded
        panel.visibility = if (expanded) View.VISIBLE else View.GONE
        // 球贴边：右侧时球在窗口右端，左侧时在左端
        (ball.layoutParams as LinearLayout.LayoutParams).gravity = if (side == OverlaySide.RIGHT) Gravity.END else Gravity.START
        applyPosition()
        refreshTimes()
        if (expanded) scheduleCollapse() else handler.removeCallbacks(collapseRunnable)
    }

    private val collapseRunnable = Runnable {
        if (expanded) { expanded = false; panel.visibility = View.GONE; applyPosition() }
    }

    private fun scheduleCollapse() {
        handler.removeCallbacks(collapseRunnable)
        handler.postDelayed(collapseRunnable, COLLAPSE_MS)
    }

    private fun applyPosition() {
        val r = root ?: return
        (ball.layoutParams as LinearLayout.LayoutParams).gravity = if (side == OverlaySide.RIGHT) Gravity.END else Gravity.START
        val (sw, sh) = screenSize()
        r.measure(
            View.MeasureSpec.makeMeasureSpec(sw.toInt(), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(sh.toInt(), View.MeasureSpec.AT_MOST),
        )
        val w = r.measuredWidth.toFloat()
        val h = r.measuredHeight.toFloat()
        lp.x = OverlayGeometry.leftOf(side, w, sw).toInt()
        lp.y = OverlayGeometry.topOf(yFraction, ballPx.toFloat(), sh).toInt().coerceAtMost((sh - h).toInt().coerceAtLeast(0))
        runCatching { wm.updateViewLayout(r, lp) }
        publishZone()
    }

    /** 当前占用矩形（LAYOUT_IN_SCREEN | NO_LIMITS 下窗口坐标即屏幕坐标）写入手势禁区。 */
    private fun publishZone() {
        val r = root
        if (r == null || hidden || r.visibility != View.VISIBLE) { OverlayZones.update(null); return }
        val w = if (r.width > 0) r.width else r.measuredWidth
        val h = if (r.height > 0) r.height else r.measuredHeight
        // 展开/收起刚发生时布局还没跑完，按目标尺寸估算，宁大勿小
        val ew = if (expanded) maxOf(w, panelWidthPx) else ballPx
        val eh = if (expanded) maxOf(h, r.measuredHeight) else ballPx
        val left = lp.x.toFloat()
        val top = lp.y.toFloat()
        OverlayZones.update(PixelRect(left, top, left + ew, top + eh))
    }

    private fun screenSize(): Pair<Float, Float> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            b.width().toFloat() to b.height().toFloat()
        } else {
            val m = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(m)
            m.widthPixels.toFloat() to m.heightPixels.toFloat()
        }

    private fun dp(v: Int) = (v * density + 0.5f).toInt()

    private companion object {
        const val COLLAPSE_MS = 8000L
        const val BASE_FLAGS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
    }
}
