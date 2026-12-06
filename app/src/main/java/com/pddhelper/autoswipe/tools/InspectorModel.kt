package com.pddhelper.autoswipe.tools

import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.NodeIndex
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.UiWindow
import java.util.Locale

/**
 * 节点检查器的纯逻辑（第 10 轮，交接书 2.9）：从一次快照里挑出要画框的控件、根据触摸点选中控件、生成信息卡内容。
 * 悬浮层（Android 视图）只负责画框和响应触摸。只读：检查器不点击任何东西。
 */
class InspectorModel(val snapshot: ScreenSnapshot, val limits: CaptureLimits = CaptureLimits.DEFAULT) {

    private val index: NodeIndex = snapshot.index(limits)

    /** 前台 App 自己的应用窗口里的节点（系统窗口、输入法、其他 App 不画）。 */
    private val appEntries: List<NodeIndex.Entry> = index.entries.filter {
        it.window.type == UiWindow.TYPE_APPLICATION && (snapshot.foregroundPackage == null || it.window.pkg == snapshot.foregroundPackage) &&
            it.node.visible && it.node.width > 0 && it.node.height > 0
    }

    /** 可点击控件（默认画框的对象）。 */
    val clickable: List<NodeIndex.Entry> = appEntries.filter { it.node.clickable }

    /** 带文字/描述的不可点击节点（"显示文字节点"开关打开时也画出来，便于写场景的 match）。 */
    val labels: List<NodeIndex.Entry> = appEntries.filter {
        !it.node.clickable && (!it.node.text.isNullOrBlank() || !it.node.desc.isNullOrBlank())
    }

    /** 触摸点 (x, y) 处面积最小的框（嵌套的按钮优先选里层）。 */
    fun pick(x: Double, y: Double, includeLabels: Boolean): NodeIndex.Entry? =
        (if (includeLabels) clickable + labels else clickable)
            .filter { x >= it.node.left && x < it.node.right && y >= it.node.top && y < it.node.bottom }
            .minByOrNull { it.node.width.toLong() * it.node.height }

    /** 信息卡：类名、viewId、文字、描述、边界（屏幕百分比）、标记与树路径。 */
    fun info(e: NodeIndex.Entry): List<Pair<String, String>> {
        val n = e.node
        val w = snapshot.screenWidth.coerceAtLeast(1).toDouble()
        val h = snapshot.screenHeight.coerceAtLeast(1).toDouble()
        val flags = buildList {
            if (n.clickable) add("可点击"); if (n.scrollable) add("可滚动"); if (n.editable) add("可编辑")
        }.joinToString(" ").ifEmpty { "—" }
        return listOf(
            "类名" to (n.className ?: "—"),
            "viewId" to (n.viewId ?: "—"),
            "文字" to (n.text ?: "—"),
            "描述" to (n.desc ?: "—"),
            "边界%" to String.format(Locale.ROOT, "[%.1f, %.1f, %.1f, %.1f]", n.left / w * 100, n.top / h * 100, n.right / w * 100, n.bottom / h * 100),
            "标记" to flags,
            "路径" to "${e.window.id}:${n.path}",
        )
    }

    fun suggestions(e: NodeIndex.Entry): List<SelectorSuggester.Suggestion> = SelectorSuggester.suggest(snapshot, e, limits)
}
