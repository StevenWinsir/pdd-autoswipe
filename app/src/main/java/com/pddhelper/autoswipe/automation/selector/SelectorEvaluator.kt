package com.pddhelper.autoswipe.automation.selector

import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.NodeIndex
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.UiNode
import com.pddhelper.autoswipe.automation.perception.UiWindow
import com.pddhelper.autoswipe.automation.safety.ClickSafety
import com.pddhelper.autoswipe.automation.popup.Bounds
import com.pddhelper.autoswipe.automation.popup.PopupDetector
import com.pddhelper.autoswipe.automation.popup.PopupForm
import com.pddhelper.autoswipe.guard.PageClassifier
import com.pddhelper.autoswipe.guard.PageKind
import com.pddhelper.autoswipe.guard.PageRules
import com.pddhelper.autoswipe.rules.RuleContext
import com.pddhelper.autoswipe.rules.Selector
import com.pddhelper.autoswipe.vision.CloseIconTemplate
import com.pddhelper.autoswipe.vision.OcrLine
import com.pddhelper.autoswipe.vision.OcrSelector
import kotlin.math.hypot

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

/** 点击目标：一个节点，或（坐标兜底时）一个屏幕点（像素），或（第 12 轮）截图里认出的一块区域。 */
sealed interface TapTarget {
    data class Node(val entry: NodeIndex.Entry) : TapTarget
    data class Point(val x: Double, val y: Double) : TapTarget

    /**
     * 视觉目标（第 12 轮）：截图上的一块区域（屏幕像素）。[line] 非空 = OCR 命中的那一行（安全闸门要核对整行文字）；
     * 为空 = "×"图标模板比对命中。点击时在 [box] 的中心区域取点，走手势点按（没有节点可点）。
     */
    data class Visual(val box: Bounds, val source: Source, val line: OcrLine? = null, val matched: String? = null) : TapTarget {
        enum class Source { OCR, TEMPLATE }

        val x: Double get() = box.centerX
        val y: Double get() = box.centerY
    }
}

/**
 * 选择器求值（纯函数，交接书 2.4）。只匹配可见节点。
 *
 * 求值顺序：`any`（依次尝试备选）→ 候选集（`preset: closeIcon` 时为"×"候选，否则全部节点）→
 * 节点自身字段（id/文字/描述/类名/标记）→ 几何（`region` 中心点、`sizeMaxPct`）→ 结构（`inside` 祖先、`hasChild` 后代）→
 * 排序（`nearest`：离参照控件由近到远）→ `index` 取第几个。`point` 不看控件，只在 [target] 里用作坐标兜底。
 *
 * 第 12 轮（视觉兜底，Android 11+）：
 * - `preset: "ocr:…"` / `"ocr"` 在截图 OCR 结果上求值（[OcrSelector]），不看节点；视觉不可用 = 不命中；
 * - [ocrFallback]（规则 `defaults.ocrFallback`）打开且节点树几乎没有文字时，只含文字字段的选择器改用 OCR 求值；
 * - [target] 里的 `preset: closeIcon`：节点里没有候选时，在截图上做"×"模板比对（只在要点击时，不在条件判断里，免得每轮截图）。
 */
object SelectorEvaluator {

    /** 页面上是否存在命中 [s] 的节点（或 OCR 文字）。 */
    fun exists(
        s: Selector,
        snapshot: ScreenSnapshot,
        limits: CaptureLimits,
        presets: PresetResolver,
        ocrFallback: Boolean = false,
    ): Boolean {
        s.preset?.let { if (it.startsWith("learned:")) return presets.matches(it, snapshot, limits) }
        if (s.any != null) return s.any.any { exists(it, snapshot, limits, presets, ocrFallback) }
        if (useOcr(s, snapshot, limits, ocrFallback)) return ocrHits(s, snapshot, limits).isNotEmpty()
        return resolve(s, snapshot, limits).isNotEmpty()
    }

    /** 这个选择器要不要在 OCR 结果上求值。 */
    private fun useOcr(s: Selector, snapshot: ScreenSnapshot, limits: CaptureLimits, ocrFallback: Boolean): Boolean =
        OcrSelector.isOcr(s) || (ocrFallback && OcrSelector.textOnly(s) && snapshot.textSparse(limits))

    /** OCR 命中（需要时截图并识别）；视觉不可用为空。 */
    fun ocrHits(s: Selector, snapshot: ScreenSnapshot, limits: CaptureLimits): List<OcrSelector.Hit> {
        val lines = snapshot.ocrLines() ?: return emptyList()
        return OcrSelector.resolve(s, visibleLines(lines, snapshot, limits), snapshot.screenWidth, snapshot.screenHeight)
    }

    /**
     * 去掉落在本应用自己的窗口（悬浮球、运行状态条、规则工具条）和无障碍覆盖层里的 OCR 行：
     * 截图会拍到它们，而悬浮窗上显示的"看广告 · 广告播放中"之类文字不能被 `ocr:看广告` 当成目标。
     */
    fun visibleLines(lines: List<OcrLine>, snapshot: ScreenSnapshot, limits: CaptureLimits): List<OcrLine> {
        val own = snapshot.windows(limits).windows
            .filter { ClickSafety.isOwnOverlay(it, snapshot.foregroundPackage) }
            .map { Bounds.of(it) }
        return if (own.isEmpty()) lines else lines.filter { l -> own.none { it.contains(l.centerX, l.centerY) } }
    }

    /** 所有命中 [s] 的节点（按 2.4 的顺序排好，`index` 已生效）。 */
    fun find(s: Selector, snapshot: ScreenSnapshot, limits: CaptureLimits): List<UiNode> =
        resolve(s, snapshot, limits).map { it.node }

    /**
     * 命中的节点条目（排序后；给了 `index` 时至多一个）。[scope] 非空时只在其中找（全局弹窗库只在弹窗范围内找按钮）。
     */
    fun resolve(
        s: Selector,
        snapshot: ScreenSnapshot,
        limits: CaptureLimits,
        scope: ((NodeIndex.Entry) -> Boolean)? = null,
    ): List<NodeIndex.Entry> {
        if (s.any != null) {
            for (alt in s.any) {
                val r = resolve(alt, snapshot, limits, scope)
                if (r.isNotEmpty()) return r
            }
            return emptyList()
        }
        if (s.point != null || s.preset?.startsWith("learned:") == true || OcrSelector.isOcr(s)) return emptyList()
        val index = snapshot.index(limits)
        val ctx = Ctx(index, snapshot.screenWidth, snapshot.screenHeight)
        val base = if (s.preset == Selector.PRESET_CLOSE_ICON) {
            CloseIcon.candidates(index, ctx.w, ctx.h, PopupDetector.detect(snapshot, index))
        } else {
            index.entries
        }
        var hits = base.filter { (scope == null || scope(it)) && test(s, it, ctx) }
        s.nearest?.let { ref ->
            val refs = index.entries.filter { test(ref, it, ctx) }
            if (refs.isEmpty()) return emptyList()
            hits = hits.filter { h -> refs.none { it === h } }
                .sortedBy { h -> refs.minOf { r -> hypot(h.centerX - r.centerX, h.centerY - r.centerY) } }
        }
        s.index?.let { i ->
            val k = if (i < 0) hits.size + i else i
            return if (k in hits.indices) listOf(hits[k]) else emptyList()
        }
        return hits
    }

    /**
     * tap 的目标：先找控件；`any` 的备选依次尝试；`point` 换算成屏幕像素；`ocr:` 取 OCR 命中的文字框；
     * `closeIcon` 在节点里找不到时用截图模板比对兜底。找不到为 null。
     */
    fun target(s: Selector, snapshot: ScreenSnapshot, limits: CaptureLimits, ocrFallback: Boolean = false): TapTarget? {
        if (s.any != null) return s.any.firstNotNullOfOrNull { target(it, snapshot, limits, ocrFallback) }
        s.point?.let { p ->
            if (snapshot.screenWidth <= 0 || snapshot.screenHeight <= 0) return null
            return TapTarget.Point(p.x / 100.0 * snapshot.screenWidth, p.y / 100.0 * snapshot.screenHeight)
        }
        if (useOcr(s, snapshot, limits, ocrFallback)) {
            return ocrHits(s, snapshot, limits).firstOrNull()?.let { TapTarget.Visual(it.box, TapTarget.Visual.Source.OCR, it.line, it.matched) }
        }
        resolve(s, snapshot, limits).firstOrNull()?.let { return TapTarget.Node(it) }
        if (s.preset == Selector.PRESET_CLOSE_ICON) {
            val index = snapshot.index(limits)
            return visualCloseIcon(s, snapshot, PopupDetector.detect(snapshot, index))
        }
        return null
    }

    /**
     * "×"截图模板兜底（第 12 轮）：在候选区域（有弹窗时卡片右上角/正下方，否则屏幕右上角）里比对；
     * 选择器另带的 `region` 再筛一次。视觉不可用或没有可信命中为 null。
     */
    fun visualCloseIcon(s: Selector, snapshot: ScreenSnapshot, form: PopupForm?): TapTarget.Visual? {
        val w = snapshot.screenWidth
        val h = snapshot.screenHeight
        val regions = CloseIconTemplate.regions(form?.bounds, w, h)
        if (regions.isEmpty()) return null
        val frame = snapshot.visionFrame("closeIcon") ?: return null
        val gray = frame.gray ?: return null
        val hit = CloseIconTemplate.find(gray, regions, w)
        frame.reportTemplate(hit != null)
        hit ?: return null
        s.region?.let { r ->
            val x = hit.x / w * 100
            val y = hit.y / h * 100
            if (x < r.left || x > r.right || y < r.top || y > r.bottom) return null
        }
        return TapTarget.Visual(hit.box, TapTarget.Visual.Source.TEMPLATE)
    }

    private class Ctx(val index: NodeIndex, val w: Int, val h: Int)

    /** 单个节点是否满足选择器的全部字段（不含排序类的 nearest/index、备选 any）。 */
    private fun test(s: Selector, e: NodeIndex.Entry, c: Ctx): Boolean {
        if (!matches(s, e.node)) return false
        s.region?.let { r ->
            if (c.w <= 0 || c.h <= 0) return false
            val x = e.centerX / c.w * 100
            val y = e.centerY / c.h * 100
            if (x < r.left || x > r.right || y < r.top || y > r.bottom) return false
        }
        s.sizeMaxPct?.let { p ->
            if (c.w <= 0) return false
            val max = c.w * p / 100.0
            if (e.node.width > max || e.node.height > max) return false
        }
        s.inside?.let { ref -> if (c.index.ancestors(e).none { test(ref, it, c) }) return false }
        s.hasChild?.let { ref -> if (c.index.descendants(e).none { test(ref, it, c) }) return false }
        return true
    }

    /** 节点自身字段（id/文字/描述/类名/布尔标记）。只匹配可见节点。 */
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
