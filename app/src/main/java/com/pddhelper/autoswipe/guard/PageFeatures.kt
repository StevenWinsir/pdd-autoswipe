package com.pddhelper.autoswipe.guard

import java.util.Locale

/**
 * 页面的结构特征（纯数据，不含任何文字）：用于"页面校准"——从用户确认的视频页学出本机上视频页的样子。
 * 所有量都是相对屏幕的比例/计数，因此不受分辨率影响。
 */
data class PageFeatures(
    val nodeCount: Int,
    /** 最大的可滚动节点占根节点的宽/高比例；没有可滚动节点为 0。 */
    val feedW: Double,
    val feedH: Double,
    /** 右侧（中心 x ≥ 70%）小尺寸【可点击】节点的竖向不同行数（点赞/评论/分享按钮列）。 */
    val rightClickRows: Int,
    /** 右侧小尺寸节点（不要求可点击；自绘控件常没有点击标记）的竖向不同行数。 */
    val rightSmallRows: Int,
    /** 有铺满 ≥60% 屏幕的 SurfaceView/TextureView/VideoView/Player 类节点（视频画面）。 */
    val surface: Boolean,
    val editable: Boolean,
) {
    fun encode(): String = listOf(
        nodeCount, "%.3f".format(Locale.ROOT, feedW), "%.3f".format(Locale.ROOT, feedH),
        rightClickRows, rightSmallRows, if (surface) 1 else 0, if (editable) 1 else 0,
    ).joinToString(",")

    companion object {
        fun decode(s: String): PageFeatures? {
            val p = s.split(",")
            if (p.size != 7) return null
            return try {
                PageFeatures(p[0].toInt(), p[1].toDouble(), p[2].toDouble(), p[3].toInt(), p[4].toInt(), p[5] == "1", p[6] == "1")
            } catch (_: Exception) {
                null
            }
        }

        fun encodeList(l: List<PageFeatures>) = l.joinToString(";") { it.encode() }
        fun decodeList(s: String?): List<PageFeatures> =
            s.orEmpty().split(";").filter { it.isNotBlank() }.mapNotNull(::decode)

        private val SURFACE_MARKERS = listOf("SurfaceView", "TextureView", "VideoView", "Player")

        fun extract(root: NodeLite): PageFeatures {
            val nodes = flatten(root)
            val w = root.width.toDouble().coerceAtLeast(1.0)
            val h = root.height.toDouble().coerceAtLeast(1.0)

            val feed = nodes.filter { it.scrollable }.maxByOrNull { it.width.toDouble() * it.height }
            val minX = root.left + w * 0.7
            fun rows(sel: List<NodeLite>): Int {
                val step = h * 0.03
                var distinct = 0
                var last = Double.NEGATIVE_INFINITY
                for (y in sel.map { (it.top + it.bottom) / 2.0 }.sorted()) if (y - last >= step) { distinct++; last = y }
                return distinct
            }
            val right = nodes.filter { (it.left + it.right) / 2.0 >= minX && it.width > 0 && it.height > 0 }
            val rc = rows(right.filter { it.clickable && it.width <= w * 0.35 && it.height <= h * 0.2 })
            val rs = rows(right.filter { it.width <= w * 0.3 && it.height <= h * 0.15 })
            val surface = nodes.any { n ->
                n.className != null && SURFACE_MARKERS.any { n.className.contains(it, ignoreCase = true) } &&
                    n.width.toDouble() * n.height >= w * h * 0.6
            }
            return PageFeatures(
                nodeCount = nodes.size,
                feedW = feed?.let { it.width / w } ?: 0.0,
                feedH = feed?.let { it.height / h } ?: 0.0,
                rightClickRows = rc,
                rightSmallRows = rs,
                surface = surface,
                editable = nodes.any { it.editable || it.className?.contains("EditText") == true },
            )
        }

        private fun flatten(root: NodeLite): List<NodeLite> {
            val out = ArrayList<NodeLite>()
            val stack = ArrayDeque<NodeLite>()
            stack.addLast(root)
            while (stack.isNotEmpty() && out.size < 3000) {
                val n = stack.removeLast()
                out += n
                n.children.forEach(stack::addLast)
            }
            return out
        }
    }
}

/**
 * 从校准样本学出的"本机视频页"规则：只由**所有**视频样本都具备的特征组成（AND），
 * 且用"非视频页"样本检验过不会误中。比内置的猜测规则严格——一旦存在，就只信它。
 */
data class LearnedRule(
    val feedMinW: Double?,
    val feedMinH: Double?,
    val surface: Boolean,
    val rightClickRows: Int?,
    val rightSmallRows: Int?,
    /** 所有视频样本都没有输入框时，要求页面也不能有（评论/搜索输入态不算视频页）。 */
    val forbidEditable: Boolean,
) {
    val conditionCount: Int
        get() = (if (feedMinW != null) 1 else 0) + (if (surface) 1 else 0) +
            (if (rightClickRows != null) 1 else 0) + (if (rightSmallRows != null) 1 else 0)

    fun matches(f: PageFeatures): Boolean =
        (feedMinW == null || (f.feedW >= feedMinW && f.feedH >= (feedMinH ?: 0.0))) &&
            (!surface || f.surface) &&
            (rightClickRows == null || f.rightClickRows >= rightClickRows) &&
            (rightSmallRows == null || f.rightSmallRows >= rightSmallRows) &&
            (!forbidEditable || !f.editable)

    fun describe(): String = buildList {
        if (feedMinW != null) add("大尺寸滚动容器")
        if (surface) add("视频画面层")
        if (rightClickRows != null) add("右侧按钮列≥${rightClickRows}行(可点击)")
        if (rightSmallRows != null) add("右侧控件列≥${rightSmallRows}行")
    }.joinToString("、")

    fun encode(): String = listOf(
        feedMinW?.let { "%.3f".format(Locale.ROOT, it) } ?: "-",
        feedMinH?.let { "%.3f".format(Locale.ROOT, it) } ?: "-",
        if (surface) 1 else 0, rightClickRows ?: "-", rightSmallRows ?: "-", if (forbidEditable) 1 else 0,
    ).joinToString(",")

    companion object {
        fun decode(s: String?): LearnedRule? {
            val p = s?.split(",") ?: return null
            if (p.size != 6) return null
            return try {
                LearnedRule(
                    p[0].takeIf { it != "-" }?.toDouble(), p[1].takeIf { it != "-" }?.toDouble(), p[2] == "1",
                    p[3].takeIf { it != "-" }?.toInt(), p[4].takeIf { it != "-" }?.toInt(), p[5] == "1",
                ).takeIf { it.conditionCount > 0 }
            } catch (_: Exception) {
                null
            }
        }
    }
}

sealed interface LearnResult {
    data class Ok(val rule: LearnedRule) : LearnResult
    data class Fail(val reason: String) : LearnResult
}

/** 校准学习（纯逻辑）。宁可学不出来，也不学一条会误中非视频页的宽松规则（不确定就暂停）。 */
object VideoRuleLearner {
    const val MIN_POSITIVES = 2
    const val MAX_SAMPLES = 12

    fun learn(positives: List<PageFeatures>, negatives: List<PageFeatures>): LearnResult {
        if (positives.size < MIN_POSITIVES) return LearnResult.Fail("视频页样本不足（至少 $MIN_POSITIVES 个），请再采集一次。")
        val strict = build(positives, tolerance = 0)
        if (strict.conditionCount == 0) {
            return LearnResult.Fail("没有发现稳定的页面特征（页面可能是自绘的、无障碍里看不到结构）。请导出“页面结构诊断文件”交给开发者。")
        }
        // 优先用"宽容"版：右侧按钮行数的门槛比样本最小值低 2 行（不同视频的按钮数会变：广告、无点赞的视频等），
        // 否则换个视频就认不出；但宽容版若会误中"非视频页"样本，就退回严格版。
        val relaxed = build(positives, tolerance = 2)
        val rule = if (negatives.none { relaxed.matches(it) }) relaxed else strict
        val bad = negatives.count { rule.matches(it) }
        if (bad > 0) return LearnResult.Fail("学到的特征无法区分视频页与你标记的 $bad 个“非视频页”样本。请在更典型的视频页重新采集，或导出诊断文件。")
        if (negatives.isEmpty() && rule.conditionCount < 2) {
            return LearnResult.Fail("只发现 1 个特征，不够可靠。请再到一个“非视频页”（如首页、商品页）采集一次，用来检验。")
        }
        return LearnResult.Ok(rule)
    }

    private fun build(pos: List<PageFeatures>, tolerance: Int): LearnedRule {
        val feed = pos.all { it.feedW >= 0.6 && it.feedH >= 0.5 }
        val minRc = pos.minOf { it.rightClickRows }
        val minRs = pos.minOf { it.rightSmallRows }
        return LearnedRule(
            feedMinW = if (feed) pos.minOf { it.feedW } * 0.9 else null,
            feedMinH = if (feed) pos.minOf { it.feedH } * 0.9 else null,
            surface = pos.all { it.surface },
            rightClickRows = minRc.takeIf { it >= 3 }?.let { maxOf(3, it - tolerance) },
            rightSmallRows = minRs.takeIf { it >= 3 }?.let { maxOf(3, it - tolerance) },
            forbidEditable = pos.none { it.editable },
        )
    }

    fun <T> capped(old: List<T>, add: List<T>): List<T> = (old + add).takeLast(MAX_SAMPLES)
}
