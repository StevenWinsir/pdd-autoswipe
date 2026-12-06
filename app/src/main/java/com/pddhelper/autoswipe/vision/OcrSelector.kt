package com.pddhelper.autoswipe.vision

import com.pddhelper.autoswipe.automation.popup.Bounds
import com.pddhelper.autoswipe.rules.Selector

/**
 * `ocr:` 选择器（第 12 轮，交接书 2.12）在 OCR 结果上的求值（纯函数）。
 *
 * 写法：
 * - `{ "preset": "ocr:领取" }`：OCR 文字**包含**"领取"（= `{ "preset": "ocr", "textContains": "领取" }`）；
 * - `{ "preset": "ocr", "textRegex": "^领取\\d+金币$" }`：`textRegex` 等文字字段的 OCR 版本，
 *   可用字段：`text`（整行或某个词块全等）/ `textAny` / `textContains` / `textRegex`，外加 `region`、`index`。
 *
 * 比较前去掉空白（OCR 常在汉字之间插空格）；`textRegex` 先在原文上找、找不到再在去空白的文字上找。
 * 命中位置：整行/整块全等 → 该行/块的框；包含/正则 → 只取命中的那几个字（有词块时取覆盖的词块，否则按字宽比例估算），
 * 避免"看视频领金币　去领取"这种一行里有说明和按钮时点到说明文字上。命中按阅读顺序（上→下、左→右）排序。
 */
object OcrSelector {

    /** 一个命中：所在行、要点击的框（屏幕像素）、命中的文字。 */
    data class Hit(val line: OcrLine, val box: Bounds, val matched: String)

    /** `preset` 是否是 OCR 选择器。 */
    fun isOcr(s: Selector): Boolean = s.preset == Selector.PRESET_OCR || s.preset?.startsWith(Selector.PRESET_OCR_PREFIX) == true

    /** `ocr:<文字>` 里的文字；`ocr`（不带文字）为 null。 */
    fun shorthand(s: Selector): String? = s.preset?.takeIf { it.startsWith(Selector.PRESET_OCR_PREFIX) }?.removePrefix(Selector.PRESET_OCR_PREFIX)

    /** 选择器是否只用了 OCR 能回答的字段（文字类 + region + index）——`ocrFallback` 只对这种选择器生效。 */
    fun textOnly(s: Selector): Boolean {
        val textual = s.text != null || s.textAny != null || s.textContains != null || s.textRegex != null
        val rest = s.copy(text = null, textAny = null, textContains = null, textRegex = null, region = null, index = null)
        return textual && rest == Selector.EMPTY
    }

    fun resolve(s: Selector, lines: List<OcrLine>, screenW: Int, screenH: Int): List<Hit> {
        val contains = shorthand(s)
        val hits = ArrayList<Hit>()
        for (line in lines.sortedWith(compareBy<OcrLine> { it.top / LINE_BAND }.thenBy { it.left })) {
            val hit = matchLine(s, contains, line) ?: continue
            if (s.region != null) {
                if (screenW <= 0 || screenH <= 0) continue
                val x = hit.box.centerX / screenW * 100
                val y = hit.box.centerY / screenH * 100
                val r = s.region
                if (x < r.left || x > r.right || y < r.top || y > r.bottom) continue
            }
            hits += hit
        }
        s.index?.let { i ->
            val k = if (i < 0) hits.size + i else i
            return if (k in hits.indices) listOf(hits[k]) else emptyList()
        }
        return hits
    }

    /** 同一"行带"（纵向 [LINE_BAND] 像素内）的行按从左到右排；跨带按从上到下。 */
    private const val LINE_BAND = 24

    private fun matchLine(s: Selector, contains: String?, line: OcrLine): Hit? {
        val raw = line.text
        val flat = strip(raw)
        if (flat.isEmpty()) return null
        var range: IntRange? = null // 在 flat 上的命中范围；null = 整行
        var whole = true

        // 全等：整行，或某个词块（ML Kit 按空白切词："跳过 关闭"里的"关闭"）。返回 null = 不等；WHOLE = 整行；否则为词块
        fun exact(want: String): OcrLine? {
            val w = strip(want)
            if (flat == w) return WHOLE
            return line.elements.firstOrNull { strip(it.text) == w }
        }

        var el: OcrLine? = null
        if (s.text != null) { el = exact(s.text) ?: return null }
        if (s.textAny != null) { el = s.textAny.firstNotNullOfOrNull { exact(it) } ?: return null }
        if (el != null && el !== WHOLE) return Hit(line, el.bounds, strip(el.text))

        for (want in listOfNotNull(contains, s.textContains)) {
            val w = strip(want)
            if (w.isEmpty()) continue
            val i = flat.indexOf(w)
            if (i < 0) return null
            range = narrow(range, i until i + w.length)
            whole = false
        }
        s.textRegex?.let { re ->
            val r = re.find(raw)?.let { m -> flatRange(raw, m.range) } ?: re.find(flat)?.range ?: return null
            if (r.isEmpty()) return null
            if (!(r.first == 0 && r.last == flat.length - 1)) { range = narrow(range, r); whole = false }
        }
        if (whole || range == null) return Hit(line, line.bounds, flat)
        val rr = range ?: return Hit(line, line.bounds, flat)
        return Hit(line, subBox(line, flat, rr), flat.substring(rr.first, rr.last + 1))
    }

    /** "整行全等"的标记。 */
    private val WHOLE = OcrLine("", 0, 0, 0, 0)

    private fun narrow(a: IntRange?, b: IntRange): IntRange = if (a == null) b else minOf(a.first, b.first)..maxOf(a.last, b.last)

    /** 原文上的范围 → 去空白文字上的范围。 */
    private fun flatRange(raw: String, r: IntRange): IntRange? {
        var k = 0
        var first = -1
        var last = -1
        for (i in raw.indices) {
            if (raw[i].isWhitespace()) continue
            if (i in r) { if (first < 0) first = k; last = k }
            k++
        }
        return if (first < 0) null else first..last
    }

    /** 命中字符范围对应的框：有词块且拼起来等于整行时取覆盖的词块，否则按字宽比例估算。 */
    internal fun subBox(line: OcrLine, flat: String, r: IntRange): Bounds {
        val els = line.elements
        if (els.isNotEmpty() && els.joinToString("") { strip(it.text) } == flat) {
            var pos = 0
            var box: Bounds? = null
            for (e in els) {
                val t = strip(e.text)
                val span = pos until pos + t.length
                pos += t.length
                if (t.isEmpty() || span.last < r.first || span.first > r.last) continue
                // 词块里只命中了一部分（中文常整句一个块）：在块内按比例再收窄
                val inner = maxOf(r.first, span.first) - span.first..minOf(r.last, span.last) - span.first
                val b = if (inner.first == 0 && inner.last == t.length - 1) e.bounds else proportional(e.bounds, t, inner)
                box = box?.let { Bounds(minOf(it.left, b.left), minOf(it.top, b.top), maxOf(it.right, b.right), maxOf(it.bottom, b.bottom)) } ?: b
            }
            if (box != null) return box
        }
        return proportional(line.bounds, flat, r)
    }

    /** 横排文字：按字宽权重（汉字/全角 1，其他 0.55）在框内估算第 r 个字的水平范围。 */
    private fun proportional(b: Bounds, text: String, r: IntRange): Bounds {
        if (text.isEmpty() || b.width <= 0) return b
        val w = DoubleArray(text.length) { if (wide(text[it])) 1.0 else 0.55 }
        val total = w.sum()
        val before = (0 until r.first).sumOf { w[it] }
        val upto = (0..r.last.coerceAtMost(text.length - 1)).sumOf { w[it] }
        val l = b.left + (b.width * before / total).toInt()
        val rt = b.left + Math.ceil(b.width * upto / total).toInt()
        return Bounds(l, b.top, rt.coerceAtLeast(l + 1).coerceAtMost(b.right), b.bottom)
    }

    private fun wide(c: Char): Boolean = c.code >= 0x2E80

    fun strip(s: String): String = s.filterNot { it.isWhitespace() }
}
