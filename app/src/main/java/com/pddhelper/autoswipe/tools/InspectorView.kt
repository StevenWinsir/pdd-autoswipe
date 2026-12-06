package com.pddhelper.autoswipe.tools

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import com.pddhelper.autoswipe.automation.perception.NodeIndex

/**
 * 检查器的画框层（第 10 轮）：在目标 App 上方画出控件的半透明框，点哪个框就把它交给 [onPick]。
 * 框的坐标是屏幕坐标（快照里的边界），绘制时减去本视图在屏幕上的偏移。
 */
@SuppressLint("ViewConstructor")
class InspectorView(
    context: Context,
    private val model: InspectorModel,
    private val onPick: (NodeIndex.Entry?) -> Unit,
) : View(context) {

    var showLabels = false
        set(v) { field = v; invalidate() }

    /** 高亮框（选中的控件 / 试匹配命中的控件），屏幕坐标 `[l, t, r, b]`。 */
    var highlights: List<IntArray> = emptyList()
        set(v) { field = v; invalidate() }

    private var selected: NodeIndex.Entry? = null
    private val loc = IntArray(2)
    private val density = resources.displayMetrics.density

    private val clickFill = Paint().apply { color = Color.argb(40, 33, 150, 243); style = Paint.Style.FILL }
    private val clickStroke = Paint().apply { color = Color.argb(200, 33, 150, 243); style = Paint.Style.STROKE; strokeWidth = 1.5f * density }
    private val labelStroke = Paint().apply { color = Color.argb(170, 255, 152, 0); style = Paint.Style.STROKE; strokeWidth = 1f * density }
    private val selStroke = Paint().apply { color = Color.argb(255, 233, 30, 99); style = Paint.Style.STROKE; strokeWidth = 3f * density }
    private val dim = Paint().apply { color = Color.argb(30, 0, 0, 0) }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(loc)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dim)
        if (showLabels) for (e in model.labels) rect(canvas, e.node.left, e.node.top, e.node.right, e.node.bottom, labelStroke)
        for (e in model.clickable) {
            rect(canvas, e.node.left, e.node.top, e.node.right, e.node.bottom, clickFill)
            rect(canvas, e.node.left, e.node.top, e.node.right, e.node.bottom, clickStroke)
        }
        selected?.let { rect(canvas, it.node.left, it.node.top, it.node.right, it.node.bottom, selStroke) }
        for (h in highlights) rect(canvas, h[0], h[1], h[2], h[3], selStroke)
    }

    private fun rect(c: Canvas, l: Int, t: Int, r: Int, b: Int, p: Paint) =
        c.drawRect((l - loc[0]).toFloat(), (t - loc[1]).toFloat(), (r - loc[0]).toFloat(), (b - loc[1]).toFloat(), p)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            getLocationOnScreen(loc)
            selected = model.pick((e.x + loc[0]).toDouble(), (e.y + loc[1]).toDouble(), showLabels)
            invalidate()
            onPick(selected)
        }
        return true
    }
}
