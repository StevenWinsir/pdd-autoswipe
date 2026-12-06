package com.pddhelper.autoswipe.tools

import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.NodeIndex
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.rules.RuleParser

/** `TYPE_VIEW_CLICKED` 事件里被点控件的信息（无障碍服务从事件来源节点读取）。 */
data class ClickInfo(
    val pkg: String?,
    val className: String? = null,
    val viewId: String? = null,
    val text: String? = null,
    val desc: String? = null,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
)

/** 示教录到的一步。[target] 为 null = 没能在快照里找回被点的控件（或这一步根本没收到点击事件）。 */
data class TeachStep(
    val atMs: Long,
    val kind: Kind,
    /** 点击**前**的页面（用来写这一步场景的 match）。 */
    val snapshot: ScreenSnapshot?,
    val target: NodeIndex.Entry? = null,
    val click: ClickInfo? = null,
) {
    enum class Kind {
        /** 收到了点击事件。 */
        CLICK,

        /** 用户触摸后页面变了，但没收到点击事件（广告 SDK / WebView 等自绘页面）：需要手动补规则。 */
        MISSED,
    }
}

/**
 * 示教录制（第 10 轮，交接书 2.9）的纯逻辑状态机。无障碍服务在录制期间把三种事件喂进来：
 * - [onPage]：每秒左右的页面快照（同时用来判断"页面变了"）；
 * - [onTouch]：用户开始触摸屏幕；
 * - [onClick]：`TYPE_VIEW_CLICKED`，带被点控件的信息和点击时立刻采的快照。
 *
 * 点击前的页面：点击事件到达时页面通常还没切换，所以优先用"点击时的快照"；在里面找不到被点的控件
 * （页面已经切走）时退回到上一张周期快照。
 * 漏录：触摸后 [MISS_WINDOW_MS] 内页面明显变化、期间却没有点击事件 → 记一步 [TeachStep.Kind.MISSED]。
 * 只录目标 App（第一次有效点击所在的 App）的点击；本应用、系统界面、桌面的点击忽略。
 */
class TeachRecorder(
    private val selfPackage: String,
    private val limits: CaptureLimits = CaptureLimits.DEFAULT,
) {
    private val _steps = mutableListOf<TeachStep>()
    val steps: List<TeachStep> get() = _steps

    /** 录制的目标 App（第一次有效点击所在的包）。 */
    var targetPackage: String? = null
        private set

    private var lastPage: ScreenSnapshot? = null
    private var lastTouchMs: Long? = null
    private var lastClickMs: Long? = null

    /** 被忽略的点击数（其他 App、本应用、系统界面）。 */
    var ignoredClicks = 0
        private set

    fun onTouch(atMs: Long) { lastTouchMs = atMs }

    fun onPage(atMs: Long, page: ScreenSnapshot) {
        val prev = lastPage
        val pkg = page.foregroundPackage
        if (pkg == null || !eligible(pkg)) return
        if (prev != null && prev.foregroundPackage == pkg && (targetPackage == null || pkg == targetPackage) && changed(prev, page)) {
            val touch = lastTouchMs
            val clickedSince = lastClickMs?.let { touch != null && it >= touch } ?: false
            if (touch != null && !clickedSince && atMs - touch <= MISS_WINDOW_MS) {
                targetPackage = targetPackage ?: pkg
                _steps += TeachStep(touch, TeachStep.Kind.MISSED, prev)
                lastTouchMs = null
            }
        }
        lastPage = page
    }

    /** @return 录到的这一步；被忽略时为 null。 */
    fun onClick(atMs: Long, info: ClickInfo, now: ScreenSnapshot?): TeachStep? {
        val pkg = info.pkg ?: now?.foregroundPackage
        if (pkg == null || !eligible(pkg) || (targetPackage != null && pkg != targetPackage)) { ignoredClicks++; return null }
        targetPackage = pkg
        lastClickMs = atMs
        val candidates = listOfNotNull(now, lastPage).filter { it.foregroundPackage == null || it.foregroundPackage == pkg }
        var chosen: ScreenSnapshot? = null
        var target: NodeIndex.Entry? = null
        for (s in candidates) {
            val t = locate(s, info)
            if (t != null) { chosen = s; target = t; break }
        }
        val step = TeachStep(atMs, TeachStep.Kind.CLICK, chosen ?: lastPage ?: now, target, info)
        _steps += step
        return step
    }

    /** 撤销最后一步（录错了）。 */
    fun undo(): Boolean = _steps.removeLastOrNull() != null

    private fun eligible(pkg: String) = pkg != selfPackage && !RuleParser.isSystemPackage(pkg)

    /** 在快照里找回被点的控件：边界相同，且 id/文字/描述/类名有一项对得上（都没有时只看边界）。 */
    private fun locate(s: ScreenSnapshot, c: ClickInfo): NodeIndex.Entry? {
        val idx = s.index(limits)
        val sameBounds = idx.entries.filter {
            it.node.visible && it.node.left == c.left && it.node.top == c.top && it.node.right == c.right && it.node.bottom == c.bottom
        }
        if (sameBounds.isEmpty()) return null
        val keyed = listOfNotNull(c.viewId, c.text, c.desc).isNotEmpty()
        val hit = sameBounds.firstOrNull { e ->
            val n = e.node
            (c.viewId != null && n.viewId == c.viewId) || (c.text != null && n.text == c.text) || (c.desc != null && n.desc == c.desc)
        } ?: if (!keyed) sameBounds.firstOrNull { it.node.className == c.className } ?: sameBounds.first() else null
        return hit?.let { idx.clickTarget(it) ?: it }
    }

    companion object {
        /** 触摸后多久内页面变化算"这次触摸造成的"。 */
        const val MISS_WINDOW_MS = 2500L

        /** 页面变化：Activity 变了，或可见文字集合的重合度 < 0.5（倒计时数字跳动不算）。 */
        fun changed(a: ScreenSnapshot, b: ScreenSnapshot): Boolean {
            if (a.activity != b.activity && a.activity != null && b.activity != null) return true
            val ta = texts(a)
            val tb = texts(b)
            if (ta.isEmpty() && tb.isEmpty()) return false
            val inter = ta.intersect(tb).size.toDouble()
            val union = (ta + tb).size.toDouble()
            return inter / union < 0.5
        }

        private val DIGITS = Regex("\\d+")

        /** 页面的文字特征集合（数字归一，避免倒计时、金币数跳动被当成换页）。 */
        fun texts(s: ScreenSnapshot): Set<String> =
            s.allNodes().filter { it.visible }.mapNotNull { n -> n.text?.trim()?.takeIf { it.isNotEmpty() } }
                .map { DIGITS.replace(it, "#") }.toSet()
    }
}
