package com.pddhelper.autoswipe.automation.selector

import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.UiNode
import com.pddhelper.autoswipe.guard.PageClassifier
import com.pddhelper.autoswipe.guard.PageKind
import com.pddhelper.autoswipe.guard.PageRules
import com.pddhelper.autoswipe.rules.RuleContext
import com.pddhelper.autoswipe.rules.Selector

/**
 * 页面级预设（`preset: learned:<名称>`）的求值：给出快照，回答"是不是这种页面"。
 * Android 侧由控制器注入（拼多多视频页 = v1 的 PageClassifier + 页面校准学到的规则）。
 */
fun interface PresetResolver {
    fun matches(preset: String, snapshot: ScreenSnapshot, limits: CaptureLimits): Boolean

    companion object {
        val NONE = PresetResolver { _, _, _ -> false }
    }
}

/**
 * 选择器求值（纯函数，交接书 2.4）。第 7 轮支持 id / 文字 / 描述 / 类名 / 布尔标记与 learned 预设；
 * 位置关系（nearest/inside/region…）在第 8 轮加入。只匹配可见节点。
 */
object SelectorEvaluator {

    /** 页面上是否存在命中 [s] 的节点。 */
    fun exists(s: Selector, snapshot: ScreenSnapshot, limits: CaptureLimits, presets: PresetResolver): Boolean {
        s.preset?.let { if (it.startsWith("learned:")) return presets.matches(it, snapshot, limits) }
        return snapshot.allNodes(limits).any { matches(s, it) }
    }

    /** 所有命中 [s] 的节点（先序）。第 8 轮的 tap 用它定位控件。 */
    fun find(s: Selector, snapshot: ScreenSnapshot, limits: CaptureLimits): List<UiNode> =
        snapshot.allNodes(limits).filter { matches(s, it) }.toList()

    fun matches(s: Selector, n: UiNode): Boolean {
        if (!n.visible) return false
        if (s.id != null && !idMatches(s.id, n.viewId)) return false
        if (s.text != null && n.text != s.text) return false
        if (s.textAny != null && n.text !in s.textAny) return false
        if (s.textContains != null && n.text?.contains(s.textContains) != true) return false
        if (s.textRegex != null && (n.text == null || !s.textRegex.containsMatchIn(n.text))) return false
        if (s.desc != null && n.desc != s.desc) return false
        if (s.descRegex != null && (n.desc == null || !s.descRegex.containsMatchIn(n.desc))) return false
        if (s.cls != null && n.className?.endsWith(s.cls) != true) return false
        if (s.clickable != null && n.clickable != s.clickable) return false
        if (s.editable != null && n.editable != s.editable) return false
        if (s.scrollable != null && n.scrollable != s.scrollable) return false
        return true
    }

    /** `*:id/xxx` = 只比较 `:id/xxx` 后缀（不同版本包名前缀可能变）；否则全等。 */
    fun idMatches(pattern: String, viewId: String?): Boolean {
        viewId ?: return false
        return if (pattern.startsWith("*")) viewId.endsWith(pattern.substring(1)) else viewId == pattern
    }
}

/** 内置的页面级预设。 */
object BuiltinPresets {
    /**
     * `learned:pdd_video`：拼多多视频页 = v1 的 [PageClassifier]（页面校准学到的规则优先，没有时用内置打分）
     * 作用在主窗口根节点上，与 v1 守卫的页面识别是同一个判断。
     */
    fun pddVideo(rules: () -> PageRules): PresetResolver = PresetResolver { preset, snapshot, limits ->
        preset == RuleContext.PRESET_PDD_VIDEO &&
            PageClassifier.classify(snapshot.primaryRoot(limits)?.toLite(), rules()).kind == PageKind.VIDEO
    }
}
