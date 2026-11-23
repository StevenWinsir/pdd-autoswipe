package com.pddhelper.autoswipe.guard

import com.pddhelper.autoswipe.state.AutoPauseReason

/** 页面类别。只有 [VIDEO] 允许滑动；其余（含 [UNKNOWN]）一律暂停——识别失败默认暂停。 */
enum class PageKind(val pauseReason: AutoPauseReason?) {
    VIDEO(null),
    LIVE(AutoPauseReason.LIVE_ROOM),
    PRODUCT(AutoPauseReason.PRODUCT_PAGE),
    SEARCH(AutoPauseReason.SEARCH_PAGE),
    PAYMENT(AutoPauseReason.PAYMENT_PAGE),
    DIALOG(AutoPauseReason.DIALOG),
    UNKNOWN(AutoPauseReason.NOT_VIDEO_PAGE),
}

/**
 * 节点的精简快照（纯数据，便于单元测试）。只在内存里用于本地打分，不记录、不上传。
 * 坐标为屏幕坐标。
 */
data class NodeLite(
    val className: String? = null,
    val text: String? = null,
    val desc: String? = null,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
    val scrollable: Boolean = false,
    val editable: Boolean = false,
    val clickable: Boolean = false,
    val children: List<NodeLite> = emptyList(),
) {
    val width get() = right - left
    val height get() = bottom - top
}

/**
 * 非视频页的一条规则（按列表顺序匹配，先中先得）。
 * 命中条件：节点类名含 [classMarkers] 任一，或 文字/描述命中 [keywords] 的节点数 ≥ [minHits]
 * （且若 [requireEditable] 则页面里必须有输入框）。
 */
data class CategoryRule(
    val kind: PageKind,
    val keywords: List<String> = emptyList(),
    val minHits: Int = 1,
    val classMarkers: List<String> = emptyList(),
    val requireEditable: Boolean = false,
)

/**
 * 页面特征规则表（2.3）：不依赖任何控件 ID，全部是可调整的数据。
 * 默认值只是起点，必须用真机导出的节点特征标定（见 PROGRESS.md）；改版后改这里即可。
 * 持久化/设置页留给第 5 轮，目前为内存默认值。
 */
data class PageRules(
    /** 否决规则：命中任一则判为对应的非视频页。 */
    val categories: List<CategoryRule> = listOf(
        CategoryRule(PageKind.PAYMENT, keywords = listOf("确认支付", "立即支付", "支付方式", "收银台", "确认订单", "提交订单")),
        CategoryRule(
            PageKind.DIALOG,
            keywords = listOf("我知道了", "以后再说", "暂不使用", "残忍离开", "立即领取", "去领取"),
            classMarkers = listOf("Dialog", "PopupWindow", "BottomSheet"),
        ),
        CategoryRule(PageKind.SEARCH, keywords = listOf("搜索"), requireEditable = true),
        CategoryRule(PageKind.PRODUCT, keywords = listOf("加入购物车", "立即购买", "商品详情", "发起拼单", "去拼单", "参与拼单"), minHits = 2),
        CategoryRule(PageKind.LIVE, keywords = listOf("直播间", "进入直播", "直播中", "观看人数", "关注主播")),
    ),
    /** 竖排按钮组（点赞/评论/分享…）。 */
    val actionKeywords: List<String> = listOf("点赞", "评论", "分享", "收藏", "关注"),
    val actionColumnMinCount: Int = 3,
    /** 按钮组节点中心须位于屏幕右侧此比例之后。 */
    val actionColumnMinCenterX: Double = 0.6,
    /** 按钮组至少要有这么多个不同的纵向位置（竖排而非一行）。 */
    val actionColumnMinDistinctRows: Int = 3,
    /** 全屏竖向可滚动容器的最小宽/高占比。 */
    val feedMinWidthRatio: Double = 0.8,
    val feedMinHeightRatio: Double = 0.6,
    val feedScore: Int = 2,
    val actionColumnScore: Int = 3,
    /** 出现输入框：评论/搜索/留言，不像纯视频流，扣分。 */
    val editablePenalty: Int = 3,
    val videoThreshold: Int = 3,
    /** 页面校准学出的本机规则；存在时视频页只认它（内置打分是未标定的猜测值）。 */
    val learned: LearnedRule? = null,
)

data class PageClassification(val kind: PageKind, val score: Int, val hits: List<String>)

/**
 * 视频流页面识别（2.3）："特征打分" + 非视频页否决。纯函数，不持有节点。
 * 顺序：先否决类别（支付、弹窗、搜索、商品、直播），再看打分是否达到阈值，否则 UNKNOWN（暂停）。
 */
object PageClassifier {
    private const val MAX_VISIT = 2000 // 兜底，防止异常大的树

    fun classify(root: NodeLite?, rules: PageRules = PageRules()): PageClassification {
        if (root == null || root.width <= 0 || root.height <= 0) {
            return PageClassification(PageKind.UNKNOWN, 0, listOf("no-root"))
        }
        val nodes = flatten(root)
        val hasEditable = nodes.any { it.editable || it.className?.contains("EditText") == true }

        for (rule in rules.categories) {
            if (rule.requireEditable && !hasEditable) continue
            val marker = rule.classMarkers.isNotEmpty() &&
                nodes.any { n -> n.className != null && rule.classMarkers.any { n.className.contains(it) } }
            val hits = if (rule.keywords.isEmpty()) 0 else nodes.count { n -> matches(n, rule.keywords) }
            if (marker || (rule.keywords.isNotEmpty() && hits >= rule.minHits)) {
                return PageClassification(rule.kind, 0, listOf(if (marker) "class-marker" else "keywords=$hits"))
            }
        }

        rules.learned?.let { learned ->
            val f = PageFeatures.extract(root)
            return if (learned.matches(f)) PageClassification(PageKind.VIDEO, 0, listOf("learned"))
            else PageClassification(PageKind.UNKNOWN, 0, listOf("learned-mismatch"))
        }

        var score = 0
        val hits = mutableListOf<String>()
        if (hasFeedContainer(nodes, root, rules)) { score += rules.feedScore; hits += "feed" }
        if (hasActionColumn(nodes, root, rules)) { score += rules.actionColumnScore; hits += "actions" }
        if (hasEditable) { score -= rules.editablePenalty; hits += "editable" }
        val kind = if (score >= rules.videoThreshold) PageKind.VIDEO else PageKind.UNKNOWN
        return PageClassification(kind, score, hits)
    }

    private fun matches(n: NodeLite, words: List<String>): Boolean =
        words.any { w -> n.text?.contains(w) == true || n.desc?.contains(w) == true }

    private fun hasFeedContainer(nodes: List<NodeLite>, root: NodeLite, r: PageRules): Boolean =
        nodes.any { n ->
            n.scrollable && n.width >= root.width * r.feedMinWidthRatio && n.height >= root.height * r.feedMinHeightRatio
        }

    private fun hasActionColumn(nodes: List<NodeLite>, root: NodeLite, r: PageRules): Boolean {
        val minX = root.left + root.width * r.actionColumnMinCenterX
        val matched = nodes.filter { n ->
            (n.left + n.right) / 2.0 >= minX && matches(n, r.actionKeywords)
        }
        if (matched.size < r.actionColumnMinCount) return false
        // 竖排：中心 Y 互不相近（相差 ≥ 屏高 3%）的位置数
        val step = root.height * 0.03
        val rows = matched.map { (it.top + it.bottom) / 2.0 }.sorted()
        var distinct = 0
        var last = Double.NEGATIVE_INFINITY
        for (y in rows) if (y - last >= step) { distinct++; last = y }
        return distinct >= r.actionColumnMinDistinctRows
    }

    private fun flatten(root: NodeLite): List<NodeLite> {
        val out = ArrayList<NodeLite>()
        val stack = ArrayDeque<NodeLite>()
        stack.addLast(root)
        while (stack.isNotEmpty() && out.size < MAX_VISIT) {
            val n = stack.removeLast()
            out += n
            n.children.forEach(stack::addLast)
        }
        return out
    }
}
