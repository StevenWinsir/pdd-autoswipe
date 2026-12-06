package com.pddhelper.autoswipe.automation

import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.UiNode
import com.pddhelper.autoswipe.automation.perception.UiWindow
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleTask
import com.pddhelper.autoswipe.rules.Scene

/** 第 8 轮测试的小工具：用简短写法搭节点树和快照（屏幕 1080×2400）。 */
object UiKit {
    const val APP = "com.example.video.lite"
    const val W = 1080
    const val H = 2400

    fun node(
        cls: String = "android.view.View",
        text: String? = null,
        desc: String? = null,
        id: String? = null,
        b: IntArray = intArrayOf(0, 0, W, H),
        clickable: Boolean = false,
        editable: Boolean = false,
        scrollable: Boolean = false,
        visible: Boolean = true,
        kids: Array<UiNode> = emptyArray(),
    ): UiNode = UiNode(
        className = cls, viewId = id, text = text, desc = desc,
        left = b[0], top = b[1], right = b[2], bottom = b[3],
        clickable = clickable, editable = editable, scrollable = scrollable, visible = visible,
        children = kids.toList(),
    )

    fun box(l: Int, t: Int, r: Int, bt: Int) = intArrayOf(l, t, r, bt)

    /** 重新计算路径（`0/1/2`），与 NodeCapture/SnapshotJson 一致。 */
    fun withPaths(n: UiNode, path: String = "0"): UiNode =
        n.copy(path = path, children = n.children.mapIndexed { i, c -> withPaths(c, "$path/$i") })

    fun window(root: UiNode, id: Int = 1, layer: Int = 0, pkg: String = APP, type: Int = UiWindow.TYPE_APPLICATION, b: IntArray = intArrayOf(0, 0, W, H)) =
        UiWindow(id, type, layer, pkg, active = layer == 0, left = b[0], top = b[1], right = b[2], bottom = b[3], root = withPaths(root))

    fun snap(vararg windows: UiWindow, fg: String? = APP, home: Boolean = false): ScreenSnapshot =
        ScreenSnapshot.of(fg, windows.toList(), screenWidth = W, screenHeight = H, foregroundIsHome = home)

    fun snap(root: UiNode, fg: String? = APP): ScreenSnapshot = snap(window(root), fg = fg)

    /** 最小规则（只用于点击/弹窗测试）。 */
    fun rule(packages: List<String> = listOf(APP), globalPopups: Boolean = true): Rule = Rule(
        schema = 1, id = "t", name = "t", version = "1", packages = packages,
        defaults = com.pddhelper.autoswipe.rules.RuleDefaults(globalPopups = globalPopups),
        tasks = listOf(RuleTask("t", "t", listOf("s"))), scenes = listOf(Scene("s", actions = emptyList())),
    )
}
