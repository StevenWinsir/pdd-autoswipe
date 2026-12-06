package com.pddhelper.autoswipe.automation.popup

import com.pddhelper.autoswipe.automation.perception.NodeIndex
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.UiWindow
import kotlin.math.abs

/** 整数像素矩形（屏幕坐标，右/下不含）。 */
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val area get() = width.toLong().coerceAtLeast(0) * height.toLong().coerceAtLeast(0)
    val centerX get() = (left + right) / 2.0
    val centerY get() = (top + bottom) / 2.0

    fun contains(x: Double, y: Double) = x >= left && x < right && y >= top && y < bottom

    companion object {
        fun of(e: NodeIndex.Entry) = Bounds(e.node.left, e.node.top, e.node.right, e.node.bottom)
        fun of(w: UiWindow) = Bounds(w.left, w.top, w.right, w.bottom)
    }
}

/**
 * 检测到的弹窗形态（2.6）。[scope] = 弹窗卡片的节点子树根（在它里面找按钮）；[bounds] = 弹窗卡片的屏幕矩形；
 * [overlay] = 盖在页面上的整层（卡片 + 遮罩、卡片下方的关闭圆钮等），它之外的节点被弹窗挡住，不能当关闭按钮。
 * [strong] = 独立窗口或 Dialog/Popup/BottomSheet 类名，足够确定"这是弹窗"，才会对未知弹窗按返回键；
 * "居中卡片"只是几何推测，只用来在卡片范围内找关闭按钮，不会按返回键。
 */
data class PopupForm(val kind: Kind, val bounds: Bounds, val scope: NodeIndex.Entry?, val overlay: NodeIndex.Entry? = scope) {
    enum class Kind { WINDOW, CLASS, CARD }

    val strong: Boolean get() = kind != Kind.CARD

    /** 节点是否属于这个弹窗：在弹窗子树里（有子树时），或中心点落在弹窗矩形里。 */
    fun covers(index: NodeIndex, e: NodeIndex.Entry): Boolean {
        val s = scope
        return if (s != null) e.i >= s.i && e.i < s.end else bounds.contains(e.centerX, e.centerY)
    }

    /** 节点是否在弹窗这一层之上（没被弹窗挡住）：在 [overlay] 子树里，或在更高层的窗口里。 */
    fun onTop(e: NodeIndex.Entry): Boolean {
        val o = overlay ?: return true
        return (e.i >= o.i && e.i < o.end) || e.window.layer > o.window.layer
    }
}

/**
 * 弹窗形态判断（纯函数，2.6）。优先级：独立的对话框类窗口 → 类名含 Dialog/Popup/BottomSheet 的节点 →
 * 覆盖在全屏内容之上、水平居中、面积占屏幕 20%～80% 的卡片。
 */
object PopupDetector {
    val CLASS_MARKERS = listOf("Dialog", "PopupWindow", "BottomSheet")

    fun detect(snapshot: ScreenSnapshot, index: NodeIndex): PopupForm? {
        val w = snapshot.screenWidth
        val h = snapshot.screenHeight
        if (w <= 0 || h <= 0) return null
        val screen = w.toLong() * h
        return window(snapshot, index, screen) ?: byClass(index, screen) ?: card(index, w, screen)
    }

    /** 前台 App 的一个应用窗口比它下面的同包窗口小（5%～90% 屏幕）：对话框/弹出窗口。 */
    private fun window(snapshot: ScreenSnapshot, index: NodeIndex, screen: Long): PopupForm? {
        val fg = snapshot.foregroundPackage ?: return null
        val app = index.windows.filter { it.root != null && it.pkg == fg && it.type == UiWindow.TYPE_APPLICATION }
        if (app.size < 2) return null
        val base = app.maxByOrNull { Bounds.of(it).area } ?: return null
        val top = app.filter { it !== base && it.layer > base.layer }.maxByOrNull { it.layer } ?: return null
        val b = Bounds.of(top)
        if (b.area < screen * 0.05 || b.area > screen * 0.90) return null
        val root = index.entries.firstOrNull { it.window === top && it.parent < 0 }
        return PopupForm(PopupForm.Kind.WINDOW, b, root)
    }

    private fun byClass(index: NodeIndex, screen: Long): PopupForm? {
        val hit = index.entries.lastOrNull { e ->
            val c = e.node.className ?: return@lastOrNull false
            CLASS_MARKERS.any { it in c } && Bounds.of(e).area >= screen * 0.03
        } ?: return null
        return PopupForm(PopupForm.Kind.CLASS, Bounds.of(hit), hit)
    }

    /**
     * 居中卡片：面积 20%～80%、水平居中，且它或某个祖先前面有一个全屏的兄弟节点（= 盖在全屏内容之上）。
     * 取最外层、最上面的一个；那个"前面有全屏兄弟"的祖先就是弹窗层（遮罩）。
     */
    private fun card(index: NodeIndex, w: Int, screen: Long): PopupForm? {
        fun overlayOf(e: NodeIndex.Entry): NodeIndex.Entry? {
            if (e.parent < 0) return null
            val b = Bounds.of(e)
            if (b.area < screen * 0.20 || b.area > screen * 0.80) return null
            if (abs(b.centerX - w / 2.0) > w * 0.08) return null
            return (sequenceOf(e) + index.ancestors(e)).firstOrNull { a ->
                index.earlierSiblings(a).any { s -> s.node.visible && Bounds.of(s).area >= screen * 0.90 }
            }
        }
        val cards = index.entries.mapNotNull { e -> overlayOf(e)?.let { e to it } }
        val ids = cards.map { it.first.i }.toSet()
        val (hit, overlay) = cards.lastOrNull { (c, _) -> index.ancestors(c).none { it.i in ids } } ?: return null
        return PopupForm(PopupForm.Kind.CARD, Bounds.of(hit), hit, overlay)
    }
}
