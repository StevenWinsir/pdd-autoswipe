package com.pddhelper.autoswipe.tools

import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.NodeIndex
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.UiNode
import com.pddhelper.autoswipe.automation.selector.SelectorEvaluator
import com.pddhelper.autoswipe.automation.selector.TapTarget
import com.pddhelper.autoswipe.rules.PctPoint
import com.pddhelper.autoswipe.rules.Selector

/**
 * 选择器推荐（第 10 轮，交接书 2.9 节点检查器 / 示教录制共用）：给定快照里的一个控件，生成能**唯一命中它**的选择器，
 * 按稳定性排序：控件 id → 文字 / 描述 → 结构关系（同行参照 `nearest`、父容器 `inside`）→ 序号 `index`（易变）→ 坐标 `point`（最后兜底）。
 *
 * 每个候选都在同一快照上用 [SelectorEvaluator] 回验：第一个命中的控件点下去必须落在同一个可点击控件上
 * （选择器可以命中按钮里的文字节点，点击时由引擎落到最近的可点击祖先）。回验不通过的候选直接丢弃。
 * 纯函数，JVM 可测。
 */
object SelectorSuggester {

    enum class Kind(val label: String, val stable: Boolean) {
        ID("控件 id", true),
        TEXT("文字", true),
        DESC("描述", true),
        ID_TEXT("id + 文字", true),
        NEAREST("文字 + 同行参照", true),
        INSIDE("类名 + 父容器", true),
        INDEX("序号（页面变了容易失效）", false),
        POINT("坐标兜底（最不稳定）", false),
    }

    data class Suggestion(val kind: Kind, val selector: Selector) {
        /** 单行 JSON，可直接粘进规则的 `tap` / `exists`。 */
        val json: String get() = SelectorJson.toText(SelectorJson.encode(selector))
    }

    /** 文字里有数字（金币数、倒计时）时改用正则，数字部分写成 `\d+`。 */
    private val DIGITS = Regex("\\d+")
    private const val MAX_TEXT = 24

    /**
     * @param target 要点的控件（检查器里点中的框 / 示教时被点的控件）。
     * @return 回验通过的候选，最稳定的在前；永远至少有坐标兜底（屏幕尺寸未知时除外）。
     */
    fun suggest(snapshot: ScreenSnapshot, target: NodeIndex.Entry, limits: CaptureLimits = CaptureLimits.DEFAULT): List<Suggestion> {
        val index = snapshot.index(limits)
        val click = index.clickTarget(target) ?: target
        val out = LinkedHashMap<String, Suggestion>()
        fun offer(kind: Kind, s: Selector?) {
            if (s == null || s.isEmpty) return
            val sug = Suggestion(kind, s)
            if (sug.json !in out && verify(s, snapshot, limits, index, click)) out[sug.json] = sug
        }

        // 用来描述它的节点：控件自身，再到按钮内的文字子节点（按钮常是无文字的容器包着一个 TextView）
        val self = (index.subtree(click).filter { it.node.visible }).let { sub -> listOf(target, click) + sub }.distinct()
        val id = self.firstNotNullOfOrNull { it.node.viewId?.takeIf(String::isNotBlank) }
        val text = self.firstNotNullOfOrNull { it.node.text?.trim()?.takeIf { t -> t.isNotEmpty() && t.length <= MAX_TEXT } }
        val desc = self.firstNotNullOfOrNull { it.node.desc?.trim()?.takeIf { t -> t.isNotEmpty() && t.length <= MAX_TEXT } }

        val idSel = id?.let { Selector(id = idPattern(it)) }
        val textSel = text?.let(::textSelector)
        val descSel = desc?.let(::descSelector)

        // 1) 控件 id 2) 文字 3) 描述 4) id + 文字
        offer(Kind.ID, idSel)
        offer(Kind.TEXT, textSel)
        offer(Kind.DESC, descSel)
        if (idSel != null && textSel != null) offer(Kind.ID_TEXT, merge(idSel, textSel))

        // 5) 文字相同的按钮有好几个（任务列表里的"去完成"）：用同一行里独有的说明文字做参照
        val own = textSel ?: descSel
        if (own != null) {
            rowLabel(index, click, snapshot, limits)?.let { label -> offer(Kind.NEAREST, own.copy(nearest = label)) }
        }

        // 6) 类名 + 唯一的祖先容器（id 或文字）
        val cls = click.node.className?.substringAfterLast('.')
        if (cls != null) {
            for (a in index.ancestors(click).take(6)) {
                val ref = a.node.viewId?.let { Selector(id = idPattern(it)) } ?: continue
                if (SelectorEvaluator.resolve(ref, snapshot, limits).size != 1) continue
                offer(Kind.INSIDE, Selector(cls = cls, clickable = true.takeIf { click.node.clickable }, inside = ref))
                break
            }
        }

        // 7) 序号：最后的结构化手段
        listOfNotNull(textSel, descSel, idSel, cls?.let { Selector(cls = it, clickable = true.takeIf { click.node.clickable }) }).forEach { base ->
            if (out.values.any { it.kind.stable }) return@forEach
            val hits = SelectorEvaluator.resolve(base, snapshot, limits)
            val k = hits.indexOfFirst { (index.clickTarget(it) ?: it) === click }
            if (k >= 0 && hits.size > 1) offer(Kind.INDEX, base.copy(index = if (k == hits.lastIndex && k > 0) -1 else k))
        }

        // 8) 坐标兜底：控件中心的屏幕百分比
        if (snapshot.screenWidth > 0 && snapshot.screenHeight > 0) {
            val p = PctPoint(pct(click.centerX, snapshot.screenWidth), pct(click.centerY, snapshot.screenHeight))
            offer(Kind.POINT, Selector(point = p))
        }
        return out.values.toList()
    }

    /** 回验：tap 的目标（第一个命中，或坐标处最深的控件）点下去落在 [click] 上。 */
    fun verify(s: Selector, snapshot: ScreenSnapshot, limits: CaptureLimits, index: NodeIndex, click: NodeIndex.Entry): Boolean {
        val hit = when (val t = SelectorEvaluator.target(s, snapshot, limits)) {
            null -> return false
            is TapTarget.Node -> t.entry
            is TapTarget.Point -> index.deepestAt(t.x, t.y) ?: return false
            is TapTarget.Visual -> index.deepestAt(t.x, t.y) ?: return false
        }
        return (index.clickTarget(hit) ?: hit) === click
    }

    /** `com.example:id/close` → `*:id/close`（不同版本/分身包名前缀可能变）。 */
    fun idPattern(viewId: String): String = viewId.indexOf(":id/").let { i -> if (i > 0) "*" + viewId.substring(i) else viewId }

    fun textSelector(t: String): Selector =
        if (DIGITS.containsMatchIn(t)) Selector(textRegex = Regex(digitsPattern(t))) else Selector(text = t)

    private fun descSelector(t: String): Selector =
        if (DIGITS.containsMatchIn(t)) Selector(descRegex = Regex(digitsPattern(t))) else Selector(desc = t)

    /** 整串匹配、数字可变：`看广告赚300金币` → `^看广告赚\d+金币$`。 */
    fun digitsPattern(t: String): String {
        val sb = StringBuilder("^")
        var last = 0
        for (m in DIGITS.findAll(t)) {
            sb.append(Regex.escape(t.substring(last, m.range.first)).let(::unquote)).append("\\d+")
            last = m.range.last + 1
        }
        sb.append(Regex.escape(t.substring(last)).let(::unquote)).append('$')
        return sb.toString()
    }

    /** Regex.escape 产生 `\Q…\E`，可读性差：纯文字改为逐字符转义元字符。 */
    private fun unquote(q: String): String {
        if (!q.startsWith("\\Q")) return q
        val raw = q.removePrefix("\\Q").removeSuffix("\\E")
        return raw.map { c -> if (c in "\\^$.|?*+()[]{}") "\\$c" else "$c" }.joinToString("")
    }

    private fun merge(a: Selector, b: Selector) = a.copy(text = b.text, textRegex = b.textRegex)

    /**
     * 同一行的说明文字：沿可点击控件向上最多 3 层，在兄弟子树里找一个**全页唯一**、不属于其他按钮的文字。
     */
    private fun rowLabel(index: NodeIndex, click: NodeIndex.Entry, snapshot: ScreenSnapshot, limits: CaptureLimits): Selector? {
        var cur = click
        repeat(3) {
            val parent = index.parentOf(cur) ?: return null
            for (e in index.descendants(parent)) {
                if (e.i in click.i until click.end) continue
                if (e.node.clickable || index.ancestors(e).takeWhile { it.i != parent.i }.any { it.node.clickable }) continue
                val t = e.node.text?.trim()?.takeIf { it.length in 2..MAX_TEXT } ?: continue
                val sel = textSelector(t)
                if (SelectorEvaluator.resolve(sel, snapshot, limits).size == 1) return sel
            }
            cur = parent
        }
        return null
    }

    private fun pct(v: Double, total: Int): Double = Math.round(v / total * 1000) / 10.0

    /** 控件的简短说明（检查器信息卡、示教步骤列表）。 */
    fun describe(n: UiNode): String = listOfNotNull(
        n.text?.takeIf { it.isNotBlank() }?.let { "“${it.take(16)}”" },
        n.desc?.takeIf { it.isNotBlank() }?.let { "描述“${it.take(16)}”" },
        n.viewId?.let { idPattern(it) },
        n.className?.substringAfterLast('.'),
    ).firstOrNull() ?: "控件"
}
