package com.pddhelper.autoswipe.automation.selector

import com.pddhelper.autoswipe.automation.perception.NodeIndex
import com.pddhelper.autoswipe.automation.popup.Bounds
import com.pddhelper.autoswipe.automation.popup.PopupForm
import kotlin.math.abs
import kotlin.math.hypot

/**
 * "×"启发式（`preset: closeIcon`，2.6 第 3 层）。候选条件：
 * - 可点击，或最近的可点击祖先也是小控件（否则点到的会是整张卡片）；
 * - 自身及子树没有文字，或文字/描述只是"×/X/关闭/close"之类；
 * - 宽、高都不超过屏宽的 12%；
 * - 位于弹窗卡片的右上角、卡片正下方，或屏幕右上 30% 区域；
 * - 检测到弹窗时，只看弹窗这一层上面的节点（被弹窗遮住的页面图标不算）。
 * 排序：卡片里的优先，其次弹窗层里的（如卡片下方的关闭圆钮），同级按离卡片右上角（没有卡片时为屏幕右上角）由近到远。
 */
object CloseIcon {
    const val MAX_SIZE_PCT = 12.0

    /** 可点击祖先的尺寸上限（屏宽 %）：超过说明点的是整块区域，不是一个图标。 */
    private const val MAX_CLICK_TARGET_PCT = 15.0

    val CLOSE_WORDS = setOf("×", "x", "✕", "✖", "╳", "⨯", "关闭", "关闭按钮", "关闭广告", "关闭弹窗", "close")

    fun isCloseWord(s: String?): Boolean = s == null || s.isBlank() || s.trim().lowercase() in CLOSE_WORDS

    fun candidates(index: NodeIndex, screenW: Int, screenH: Int, form: PopupForm?): List<NodeIndex.Entry> {
        if (screenW <= 0 || screenH <= 0) return emptyList()
        val maxPx = screenW * MAX_SIZE_PCT / 100.0
        val maxClickPx = screenW * MAX_CLICK_TARGET_PCT / 100.0
        val card = form?.bounds
        val anchorX = card?.right?.toDouble() ?: screenW.toDouble()
        val anchorY = card?.top?.toDouble() ?: 0.0
        return index.entries.filter { e ->
            if (form != null && !form.onTop(e)) return@filter false
            val n = e.node
            if (!n.visible || n.width <= 0 || n.height <= 0) return@filter false
            if (n.width > maxPx || n.height > maxPx) return@filter false
            val click = index.clickTarget(e) ?: return@filter false
            if (click.node.width > maxClickPx || click.node.height > maxClickPx) return@filter false
            if (!index.subtree(e).all { isCloseWord(it.node.text) && isCloseWord(it.node.desc) }) return@filter false
            inPosition(e, card, screenW, screenH)
        }.sortedWith(
            compareBy<NodeIndex.Entry> { if (form != null && form.covers(index, it)) 0 else 1 }
                .thenBy { hypot(it.centerX - anchorX, it.centerY - anchorY) },
        )
    }

    private fun inPosition(e: NodeIndex.Entry, card: Bounds?, w: Int, h: Int): Boolean {
        val x = e.centerX
        val y = e.centerY
        if (x >= w * 0.70 && y <= h * 0.30) return true
        card ?: return false
        val topRight = x >= card.right - card.width * 0.30 && x <= card.right + w * 0.12 &&
            y >= card.top - w * 0.12 && y <= card.top + card.height * 0.30
        val below = y >= card.bottom && y <= card.bottom + h * 0.15 && abs(x - card.centerX) <= w * 0.12
        return topRight || below
    }
}
