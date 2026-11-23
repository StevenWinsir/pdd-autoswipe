package com.pddhelper.autoswipe.service.accessibility

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.pddhelper.autoswipe.guard.NodeLite

/** 把无障碍节点树转成纯数据。守卫（运行时）与页面校准共用同一套限深限量，保证"学到的"与"运行时看到的"一致。 */
object NodeCapture {
    const val MAX_DEPTH = 14
    const val MAX_NODES = 600
    private const val MAX_TEXT = 40

    /** 只收可见节点；深度与总数设上限，超限的子树丢弃。 */
    fun toLite(node: AccessibilityNodeInfo, depth: Int = 0, count: IntArray = IntArray(1)): NodeLite {
        count[0]++
        val r = Rect().also { node.getBoundsInScreen(it) }
        val kids = ArrayList<NodeLite>()
        if (depth < MAX_DEPTH) {
            for (i in 0 until node.childCount) {
                if (count[0] >= MAX_NODES) break
                val c = node.getChild(i) ?: continue
                try {
                    if (c.isVisibleToUser) kids += toLite(c, depth + 1, count)
                } finally {
                    recycleCompat(c)
                }
            }
        }
        return NodeLite(
            className = node.className?.toString(),
            text = node.text?.toString()?.take(MAX_TEXT),
            desc = node.contentDescription?.toString()?.take(MAX_TEXT),
            left = r.left, top = r.top, right = r.right, bottom = r.bottom,
            scrollable = node.isScrollable,
            editable = node.isEditable,
            clickable = node.isClickable,
            children = kids,
        )
    }

    /**
     * 结构诊断：**不含任何文字内容**——只有 类名、控件资源名（App 自己的布局标识）、位置（占屏幕百分比）、
     * 是否可滚动/可点击/可编辑，以及文字/描述的“长度”。用更大的深度和节点上限，并报告是否被截断。
     */
    fun dump(root: AccessibilityNodeInfo): String {
        val rr = Rect().also { root.getBoundsInScreen(it) }
        val w = rr.width().coerceAtLeast(1).toDouble()
        val h = rr.height().coerceAtLeast(1).toDouble()
        val sb = StringBuilder()
        val count = IntArray(1)
        var truncated = false
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (count[0] >= DUMP_NODES) { truncated = true; return }
            count[0]++
            val b = Rect().also { n.getBoundsInScreen(it) }
            val flags = buildString {
                if (n.isScrollable) append('S'); if (n.isClickable) append('C'); if (n.isEditable) append('E')
                if (n.isLongClickable) append('L'); if (!n.isVisibleToUser) append('H')
            }
            sb.append("  ".repeat(depth.coerceAtMost(40)))
                .append("d=").append(depth).append(' ').append(n.className ?: "?")
                .append(" [%.1f,%.1f,%.1f,%.1f]%%".format(
                    java.util.Locale.ROOT, (b.left - rr.left) / w * 100, (b.top - rr.top) / h * 100,
                    (b.right - rr.left) / w * 100, (b.bottom - rr.top) / h * 100))
                .append(" id=").append(n.viewIdResourceName ?: "-")
                .append(" flags=").append(flags.ifEmpty { "-" })
                .append(" text=").append(n.text?.length ?: 0)
                .append(" desc=").append(n.contentDescription?.length ?: 0)
                .append(" kids=").append(n.childCount).append('\n')
            if (depth >= DUMP_DEPTH) { if (n.childCount > 0) truncated = true; return }
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                try { walk(c, depth + 1) } finally { recycleCompat(c) }
            }
        }
        walk(root, 0)
        return "nodes=${count[0]} truncated=$truncated screen=${rr.width()}x${rr.height()} runtimeLimits=depth$MAX_DEPTH/nodes$MAX_NODES\n$sb"
    }

    @Suppress("DEPRECATION")
    fun recycleCompat(n: AccessibilityNodeInfo) {
        try { n.recycle() } catch (_: RuntimeException) { }
    }

    private const val DUMP_DEPTH = 40
    private const val DUMP_NODES = 2500
}
