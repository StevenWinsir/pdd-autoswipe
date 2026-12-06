package com.pddhelper.autoswipe.automation.perception

/**
 * 快照节点的扁平索引（第 8 轮）：先序排列所有窗口的节点，记下父节点与子树范围，
 * 供选择器的 `inside` / `hasChild` / `nearest`、"最近的可点击祖先"与安全闸门的"子树文字"检查使用。
 * 纯数据、JVM 可测；由 [ScreenSnapshot.index] 按需建立并缓存。
 */
class NodeIndex(val windows: List<UiWindow>) {

    /** 一个节点及其在索引中的位置。[end] = 子树末尾（不含），即 `(i, end)` 是全部后代。 */
    class Entry internal constructor(
        val i: Int,
        val node: UiNode,
        val window: UiWindow,
        val parent: Int,
        val depth: Int,
    ) {
        var end: Int = i + 1
            internal set

        val centerX: Double get() = (node.left + node.right) / 2.0
        val centerY: Double get() = (node.top + node.bottom) / 2.0

        override fun toString(): String = "#$i ${node.className?.substringAfterLast('.')}[${node.path}]"
    }

    val entries: List<Entry>

    init {
        val out = ArrayList<Entry>()
        for (w in windows) {
            val root = w.root ?: continue
            add(out, root, w, -1, 0)
        }
        entries = out
    }

    private fun add(out: MutableList<Entry>, n: UiNode, w: UiWindow, parent: Int, depth: Int): Entry {
        val e = Entry(out.size, n, w, parent, depth)
        out += e
        for (c in n.children) add(out, c, w, e.i, depth + 1)
        e.end = out.size
        return e
    }

    fun parentOf(e: Entry): Entry? = if (e.parent < 0) null else entries[e.parent]

    /** 祖先，由近到远。 */
    fun ancestors(e: Entry): Sequence<Entry> = generateSequence(parentOf(e)) { parentOf(it) }

    /** 全部后代（不含自身），先序。 */
    fun descendants(e: Entry): List<Entry> = entries.subList(e.i + 1, e.end)

    /** 子树（含自身），先序。 */
    fun subtree(e: Entry): List<Entry> = entries.subList(e.i, e.end)

    /** 直接子节点。 */
    fun children(e: Entry): List<Entry> = descendants(e).filter { it.parent == e.i }

    /** 前面的兄弟节点（同一父节点下排在它之前的）。 */
    fun earlierSiblings(e: Entry): List<Entry> {
        val p = parentOf(e) ?: return emptyList()
        return children(p).filter { it.i < e.i }
    }

    /** 自身可点击则是自身，否则最近的可点击祖先；都不可点击为 null。 */
    fun clickTarget(e: Entry): Entry? = if (e.node.clickable) e else ancestors(e).firstOrNull { it.node.clickable }

    /** 包含屏幕点 (x, y) 的最深的可见节点（层级高的窗口优先）；没有为 null。 */
    fun deepestAt(x: Double, y: Double): Entry? {
        val order = windows.withIndex().sortedByDescending { it.value.layer }.map { it.value }
        for (w in order) {
            val hit = entries.filter { it.window === w && it.node.visible && it.contains(x, y) }.maxByOrNull { it.depth }
            if (hit != null) return hit
        }
        return null
    }

    private fun Entry.contains(x: Double, y: Double) =
        node.width > 0 && node.height > 0 && x >= node.left && x < node.right && y >= node.top && y < node.bottom
}
