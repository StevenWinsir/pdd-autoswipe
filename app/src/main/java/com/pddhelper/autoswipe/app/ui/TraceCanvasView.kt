package com.pddhelper.autoswipe.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import com.pddhelper.autoswipe.engine.gesture.Pt
import com.pddhelper.autoswipe.engine.gesture.ScatterStats
import com.pddhelper.autoswipe.engine.gesture.ScatterSummary
import com.pddhelper.autoswipe.engine.gesture.ScreenArea

/**
 * 手势测试页的全屏画布（2.9）：记录并绘制"真正收到的"触摸轨迹——
 * 无障碍手势注入后，轨迹由系统当作触摸事件送到这里，所以看到的就是实际落点。
 * 同时累计每次的起点，画成散点。
 */
class TraceCanvasView(context: Context) : View(context) {

    private class Trace(val points: MutableList<Pt>, var cancelled: Boolean = false, var finished: Boolean = false)

    private val traces = ArrayList<Trace>()
    private val starts = ArrayList<Pt>()
    var onSummaryChanged: ((ScatterSummary?) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val gridPaint = Paint().apply { color = 0x14000000; strokeWidth = 1f }
    private val centerPaint = Paint().apply { color = 0x22E02E24; style = Paint.Style.STROKE; strokeWidth = 2f }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x88000000.toInt(); textSize = 11f * density }
    private val path = Path()
    private val loc = IntArray(2)

    /** 画布在显示器坐标系中的矩形（手势分发用的坐标系）；尚未布局时为 null。 */
    fun areaOnScreen(): ScreenArea? {
        if (width <= 0 || height <= 0) return null
        getLocationOnScreen(loc)
        return ScreenArea(loc[0].toFloat(), loc[1].toFloat(), width.toFloat(), height.toFloat())
    }

    fun clear() {
        traces.clear()
        starts.clear()
        invalidate()
        onSummaryChanged?.invoke(null)
    }

    private fun toLocal(e: MotionEvent, hist: Int = -1): Pt =
        if (hist >= 0) Pt(e.getHistoricalX(0, hist), e.getHistoricalY(0, hist)) else Pt(e.getX(0), e.getY(0))

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val p = toLocal(e)
                traces += Trace(mutableListOf(p))
                starts += p
                if (traces.size > MAX_TRACES) traces.removeAt(0)
                notifySummary()
            }
            MotionEvent.ACTION_MOVE -> traces.lastOrNull()?.let { t ->
                for (h in 0 until e.historySize) t.points += toLocal(e, h)
                t.points += toLocal(e)
            }
            MotionEvent.ACTION_UP -> traces.lastOrNull()?.finished = true
            MotionEvent.ACTION_CANCEL -> traces.lastOrNull()?.apply { cancelled = true; finished = true }
        }
        invalidate()
        return true
    }

    private fun notifySummary() {
        // 散点统计以"相对画布"的百分比计
        val area = ScreenArea(0f, 0f, width.coerceAtLeast(1).toFloat(), height.coerceAtLeast(1).toFloat())
        onSummaryChanged?.invoke(ScatterStats.summarize(starts, area))
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.WHITE)
        for (i in 1..9) {
            c.drawLine(width * i / 10f, 0f, width * i / 10f, height.toFloat(), gridPaint)
            c.drawLine(0f, height * i / 10f, width.toFloat(), height * i / 10f, gridPaint)
        }
        // 5% 边缘安全线
        c.drawRect(width * 0.05f, height * 0.05f, width * 0.95f, height * 0.95f, centerPaint)

        // 起点散点
        dotPaint.color = 0x55E02E24
        for (s in starts) c.drawCircle(s.x, s.y, 3f * density, dotPaint)

        // 轨迹：越新越实，最近一条加粗
        val n = traces.size
        traces.forEachIndexed { idx, t ->
            if (t.points.size < 2) return@forEachIndexed
            val latest = idx == n - 1
            val alpha = if (latest) 255 else (60 + 120 * idx / n.coerceAtLeast(1))
            linePaint.color = (if (t.cancelled) Color.rgb(211, 47, 47) else Color.rgb(25, 118, 210))
                .let { Color.argb(alpha, Color.red(it), Color.green(it), Color.blue(it)) }
            linePaint.strokeWidth = (if (latest) 4f else 2f) * density
            path.rewind()
            path.moveTo(t.points[0].x, t.points[0].y)
            for (k in 1 until t.points.size) path.lineTo(t.points[k].x, t.points[k].y)
            c.drawPath(path, linePaint)
            // 起点实心、终点空心圆环 → 看得出方向
            val a = t.points.first()
            val b = t.points.last()
            dotPaint.color = Color.argb(alpha, 46, 158, 79)
            c.drawCircle(a.x, a.y, 5f * density, dotPaint)
            ringPaint.color = Color.argb(alpha, 224, 46, 36)
            c.drawCircle(b.x, b.y, 6f * density, ringPaint)
        }
        c.drawText("绿点=起点  红圈=终点  蓝=完成  红线=被取消", 8f * density, 16f * density, textPaint)
    }

    companion object {
        private const val MAX_TRACES = 60
    }
}
