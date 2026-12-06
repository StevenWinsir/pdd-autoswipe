package com.pddhelper.autoswipe.automation.safety

import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.NodeIndex
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.UiWindow
import com.pddhelper.autoswipe.automation.popup.Bounds
import com.pddhelper.autoswipe.automation.selector.SelectorEvaluator
import com.pddhelper.autoswipe.automation.selector.TapTarget
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleParser
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.vision.OcrLine

/**
 * 只有 [ClickSafety] 可以签发 [ApprovedTap]。执行器（`Actuator.tap`）只接受 [ApprovedTap]，
 * 因此"不经过安全闸门的点击"在编译期就写不出来；单测还会扫描源码，确认没有别处用到这个标记或 `ACTION_CLICK`。
 */
@RequiresOptIn(level = RequiresOptIn.Level.ERROR, message = "点击许可只能由 ClickSafety 签发（交接书 2.8）")
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CONSTRUCTOR)
annotation class ClickSafetyInternal

/**
 * 一次已通过安全闸门的点击（纯数据）。
 * - [windowId] + [nodePath]：要执行 `ACTION_CLICK` 的节点（自身或最近的可点击祖先）；坐标兜底时为 null。
 * - [nodeClass] + [nodeBounds]：执行前核对，节点已变化（不是同一个控件）就不做节点点击；
 * - [area]：手势点按的取点区域（节点中心区域，或兜底坐标周围的一小块）。
 */
class ApprovedTap @ClickSafetyInternal constructor(
    val windowId: Int,
    val nodePath: String?,
    val nodeClass: String?,
    val nodeBounds: Bounds?,
    val area: Bounds,
    /** 日志用：被点控件的 viewId/类名 + 节点路径（**不含页面文字**，调试日志承诺不记录页面内容）。 */
    val label: String,
)

/**
 * 点击安全闸门（交接书 2.8 / U-06）。**写死在代码里，规则无法关闭**；词表只能加不能被规则删。
 *
 * 检查顺序：前台包名 → 目标所在窗口 → 禁点词 → 频率上限。禁点词检查的范围：
 * - 目标子树、可点击祖先及其子树的全部文字和描述（2.8）；
 * - 另加（比 2.8 更严）：目标是带文字的操作按钮（如“去完成”“领取”）时，它所在那一行的说明文字——
 *   即可点击节点的父节点下、不可点击的兄弟节点里的文字。任务列表里“下载App领金币 [去完成]”的说明文字和按钮是兄弟，
 *   只看按钮会漏掉。关闭类按钮（“以后再说/关闭/取消/跳过/×”及无文字图标）不看这一行：它们的作用与说明无关，
 *   而升级/广告弹窗的说明里常有“下载/安装”字样，看了就永远关不掉弹窗。
 * 第 12 轮：视觉目标（[TapTarget.Visual]，OCR 文字框或"×"模板命中）走 [checkVisual]，检查同样严格，见该函数。
 * 任何一项不通过都返回 [Verdict.Blocked]：调用方不点、记日志、自动暂停（[AutoPauseReason.SAFETY_BLOCKED] /
 * [AutoPauseReason.CLICK_RATE]），并把被拦截的文字显示给用户。
 *
 * @param selfTestPackage 只给本应用内置的"点击测试页"用：允许点本应用自己的页面（其余检查全部照常）。
 *   运行引擎时永远为 null。
 */
class ClickSafety(
    private val clock: MonotonicClock,
    private val selfTestPackage: String? = null,
) {
    sealed interface Verdict {
        data class Approved(val tap: ApprovedTap) : Verdict
        /**
         * @param detail 给用户看的说明（悬浮窗/通知/主界面，只在内存里），如"已拦截：立即支付"；
         * @param log 写调试日志用：只有被拒词与节点路径，不含页面原文。
         */
        data class Blocked(val reason: AutoPauseReason, val detail: String, val log: String = detail) : Verdict
    }

    private val recent = ArrayDeque<Long>()

    /** 检查一次点击。通过时同时计入频率（被系统拒绝的点击也算，宁可少点）。 */
    @Synchronized
    fun check(target: TapTarget, snapshot: ScreenSnapshot, rule: Rule, limits: CaptureLimits = rule.defaults.capture): Verdict {
        packageIssue(snapshot, rule)?.let { return Verdict.Blocked(AutoPauseReason.SAFETY_BLOCKED, it) }
        val index = snapshot.index(limits)
        val entry = when (target) {
            is TapTarget.Node -> target.entry
            is TapTarget.Point -> index.deepestAt(target.x, target.y)
                ?: return Verdict.Blocked(AutoPauseReason.SAFETY_BLOCKED, "已拦截：坐标处没有控件，无法做安全检查", "no node at point")
            is TapTarget.Visual -> return checkVisual(target, snapshot, index, limits)
        }
        val fg = snapshot.foregroundPackage
        val w = entry.window
        if (w.pkg != fg || w.type != UiWindow.TYPE_APPLICATION) {
            return Verdict.Blocked(AutoPauseReason.SAFETY_BLOCKED, "已拦截：目标不在 ${fg} 的应用窗口里（${w.pkg ?: "?"} 类型 ${w.type}）")
        }
        val click = index.clickTarget(entry) ?: entry
        (forbiddenIn(index, entry, click) ?: if (isDismiss(index, entry, click)) null else forbiddenInRow(index, click))?.let { (word, hit) ->
            val text = listOfNotNull(hit.node.text, hit.node.desc).first { findForbidden(it) == word }
            return Verdict.Blocked(
                AutoPauseReason.SAFETY_BLOCKED,
                "已拦截：${clip(text)}",
                "word=$word at=${hit.node.path} target=${describe(entry, target)}",
            )
        }
        rateIssue()?.let { return it }

        val area = when (target) {
            is TapTarget.Point -> {
                val r = POINT_JITTER_PX
                Bounds((target.x - r).toInt(), (target.y - r).toInt(), (target.x + r).toInt() + 1, (target.y + r).toInt() + 1)
            }
            is TapTarget.Node -> centerArea(Bounds.of(entry))
            is TapTarget.Visual -> error("unreachable")
        }
        val nodeClick = target is TapTarget.Node
        return approve(
            windowId = w.id,
            nodePath = if (nodeClick) click.node.path else null,
            nodeClass = click.node.className,
            nodeBounds = if (nodeClick) Bounds.of(click) else null,
            area = area,
            label = describe(entry, target),
        )
    }

    /** 唯一签发点击许可的地方（节点与视觉两条路径都经过这里；单测扫描源码确认只有这一处）。 */
    @OptIn(ClickSafetyInternal::class)
    private fun approve(windowId: Int, nodePath: String?, nodeClass: String?, nodeBounds: Bounds?, area: Bounds, label: String) =
        Verdict.Approved(ApprovedTap(windowId, nodePath, nodeClass, nodeBounds, area, label))

    /** 频率上限：通过时计入。 */
    private fun rateIssue(): Verdict.Blocked? {
        val now = clock.nowMs()
        while (recent.isNotEmpty() && now - recent.first() >= RATE_WINDOW_MS) recent.removeFirst()
        if (recent.size >= RATE_MAX) {
            return Verdict.Blocked(AutoPauseReason.CLICK_RATE, "已拦截：${RATE_WINDOW_MS / 1000} 秒内点击超过 $RATE_MAX 次，规则可能写错", "rate>${RATE_MAX}/${RATE_WINDOW_MS}ms")
        }
        recent.addLast(now)
        return null
    }

    /**
     * 视觉目标（第 12 轮，2.12"OCR 结果同样经过安全闸门"）。截图上没有"控件"，所以检查比节点更保守：
     * 1. 前台包名（同节点）；
     * 2. 目标中心点处**最上层**的窗口必须是前台 App 的应用窗口（不点系统弹窗、输入法、别的 App 的悬浮层；
     *    取不到窗口信息就不点）；
     * 3. 禁点词：OCR 命中的**整行**文字（不只是匹配到的几个字）；与目标框相交的 OCR 行；
     *    与目标框相交的所有节点自身的文字/描述；中心点处最深节点的可点击祖先（有、且不是整页容器时）的整棵子树；
     * 4. 目标不是关闭类（"×"模板、"以后再说/关闭/跳过…"）时更严：目标框四周各放大一半范围内的 OCR 行，
     *    以及与目标同一水平带上的其他 OCR 行——同节点版"任务列表的说明文字与按钮是兄弟"。关闭类按钮不看邻居：
     *    升级弹窗里"以后再说"旁边就是"立即下载"，看了就永远关不掉弹窗（与节点版 [isDismiss] 同理）；
     * 5. 频率上限（同节点）。
     * 安全检查需要的 OCR 若还没做（"×"模板命中时），这里会做一次；OCR 不可用时只做节点部分的检查。
     */
    private fun checkVisual(t: TapTarget.Visual, snapshot: ScreenSnapshot, index: NodeIndex, limits: CaptureLimits): Verdict {
        val fg = snapshot.foregroundPackage
        val cx = t.x
        val cy = t.y
        val top = index.windows
            .filter { !isOwnOverlay(it, fg) && Bounds.of(it).contains(cx, cy) }
            .maxByOrNull { it.layer }
            ?: return Verdict.Blocked(AutoPauseReason.SAFETY_BLOCKED, "已拦截：无法确认截图目标所在的窗口", "visual no window")
        if (top.pkg != fg || top.type != UiWindow.TYPE_APPLICATION) {
            return Verdict.Blocked(AutoPauseReason.SAFETY_BLOCKED, "已拦截：截图目标不在 ${fg} 的应用窗口里（${top.pkg ?: "?"} 类型 ${top.type}）", "visual window=${top.type}")
        }
        val what = "${t.source.name.lowercase()}@${t.box.left},${t.box.top}"
        fun blocked(word: String, text: String, where: String) = Verdict.Blocked(
            AutoPauseReason.SAFETY_BLOCKED, "已拦截：${clip(text)}", "word=$word at=$where target=$what",
        )

        // OCR 文字：命中行 + 与目标框相交的行（关闭类）/ 目标框附近的行（其他）
        val lines: List<OcrLine> = SelectorEvaluator.visibleLines(
            (snapshot.loadedFrame ?: snapshot.visionFrame("safety"))?.ocr()?.lines.orEmpty(), snapshot, limits,
        )
        val dismiss = t.source == TapTarget.Visual.Source.TEMPLATE ||
            (t.line != null && (t.matched?.let { normalize(it) in DISMISS } == true || normalize(t.line.text) in DISMISS))
        val near = if (dismiss) t.box else expand(t.box, 0.5)
        val ocrNear = (listOfNotNull(t.line) + lines.filter { overlaps(it.bounds, near) }).distinct()
        for (l in ocrNear) {
            // 关闭类：同一行里别的词（如"以后再说 立即下载"被 OCR 认成一行）不算，只看命中的那个词
            val text = if (dismiss && l == t.line && t.matched != null && normalize(t.matched) in DISMISS) t.matched else l.text
            findForbidden(text)?.let { return blocked(it, text, "ocr") }
        }

        // 节点：与目标框相交的节点自身文字；中心点处最深节点的可点击祖先子树（不太大时）
        for (e in index.entries) {
            if (e.window !== top || !e.node.visible || !overlaps(Bounds.of(e), t.box)) continue
            for (s in listOfNotNull(e.node.text, e.node.desc)) findForbidden(s)?.let { return blocked(it, s, e.node.path) }
        }
        // 点下去会触发的那个可点击控件（中心点处最深节点的可点击祖先）：不是整页容器时，它整棵子树的文字都要过禁点词。
        // 中心点处没有可点击控件（WebView/自绘区常见）就只看上面的相交节点——不拿不可点击的布局容器的整棵子树来判，
        // 那里面是别的按钮（误拦），真正会被点到的内容已由 OCR 文字检查覆盖
        index.deepestAt(cx, cy)?.takeIf { it.window === top }?.let { leaf ->
            val click = index.clickTarget(leaf) ?: return@let
            val sw = snapshot.screenWidth.toLong()
            val sh = snapshot.screenHeight.toLong()
            val small = sw <= 0 || sh <= 0 || Bounds.of(click).area * 100 <= sw * sh * MAX_VISUAL_CONTAINER_PCT
            if (small) forbiddenIn(index, click, click)?.let { (word, hit) ->
                val text = listOfNotNull(hit.node.text, hit.node.desc).first { findForbidden(it) == word }
                return blocked(word, text, hit.node.path)
            }
        }

        // 行内说明：目标不是关闭类时，同一水平带上的其他 OCR 行
        if (!dismiss) {
            for (l in lines) {
                if (l == t.line || ocrNear.contains(l)) continue
                if (l.bottom <= t.box.top || l.top >= t.box.bottom) continue
                findForbidden(l.text)?.let { return blocked(it, l.text, "ocr-row") }
            }
        }

        rateIssue()?.let { return it }
        return approve(windowId = top.id, nodePath = null, nodeClass = null, nodeBounds = null, area = centerArea(t.box), label = what)
    }

    private fun expand(b: Bounds, f: Double): Bounds {
        val dx = (b.width * f).toInt()
        val dy = (b.height * f).toInt()
        return Bounds(b.left - dx, b.top - dy, b.right + dx, b.bottom + dy)
    }

    private fun overlaps(a: Bounds, b: Bounds) = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    /** 前台必须属于当前规则，且不是系统界面/桌面/本应用；通配规则一律不点。 */
    private fun packageIssue(snapshot: ScreenSnapshot, rule: Rule): String? {
        val fg = snapshot.foregroundPackage ?: return "已拦截：前台应用不确定"
        if (selfTestPackage != null && fg == selfTestPackage && fg in rule.packages) return null
        return when {
            rule.isWildcard -> "已拦截：通配规则（任意 App）不允许点击"
            snapshot.foregroundIsHome -> "已拦截：前台是桌面"
            isForbiddenPackage(fg) -> "已拦截：不点击系统界面（$fg）"
            fg !in rule.packages -> "已拦截：前台 $fg 不属于规则 ${rule.id}"
            else -> null
        }
    }

    /** 目标子树、可点击祖先及其子树里第一个含禁点词的节点：(禁点词, 节点)。 */
    private fun forbiddenIn(index: NodeIndex, target: NodeIndex.Entry, click: NodeIndex.Entry): Pair<String, NodeIndex.Entry>? {
        val nodes = (index.subtree(target) + click + index.subtree(click)).distinct()
        for (e in nodes) {
            for (t in listOfNotNull(e.node.text, e.node.desc)) {
                findForbidden(t)?.let { return it to e }
            }
        }
        return null
    }

    /** 行内说明：可点击节点的父节点下，不可点击的兄弟子树里的文字（跳过其他按钮的子树：它们是别的选项）。 */
    private fun forbiddenInRow(index: NodeIndex, click: NodeIndex.Entry): Pair<String, NodeIndex.Entry>? {
        val parent = index.parentOf(click) ?: return null
        for (sib in index.children(parent)) {
            if (sib === click) continue
            val sub = index.subtree(sib)
            var skipUntil = -1
            for (e in sub) {
                if (e.i < skipUntil) continue
                if (e.node.clickable) { skipUntil = e.end; continue }
                for (t in listOfNotNull(e.node.text, e.node.desc)) findForbidden(t)?.let { return it to e }
            }
        }
        return null
    }

    /** 关闭类按钮：目标与可点击节点子树里没有文字，或只有关闭类文字。 */
    private fun isDismiss(index: NodeIndex, target: NodeIndex.Entry, click: NodeIndex.Entry): Boolean =
        (index.subtree(target) + index.subtree(click)).all { e ->
            listOfNotNull(e.node.text, e.node.desc).all { it.isBlank() || normalize(it) in DISMISS }
        }

    /** 日志用摘要：viewId 或类名 + 路径，不含页面文字。 */
    private fun describe(e: NodeIndex.Entry, t: TapTarget): String {
        val n = e.node
        val what = n.viewId ?: n.className?.substringAfterLast('.') ?: "?"
        return (if (t is TapTarget.Point) "point@" else "") + what + "[${n.path}]"
    }

    companion object {
        /** 任意 10 秒内最多 8 次点击；第 9 次被拦截并暂停（2.8）。 */
        const val RATE_WINDOW_MS = 10_000L
        const val RATE_MAX = 8

        /** 本应用的包名：自己的悬浮窗（悬浮球、检查器）不算"目标处最上层的窗口"（悬浮窗禁区由执行器另行避让）。 */
        const val SELF_PACKAGE = "com.pddhelper.autoswipe"

        /**
         * 本应用的悬浮层（悬浮球、状态条、规则工具条）与无障碍覆盖层：截图会拍到它们，但它们不是目标。
         * 前台就是本应用时（只有内置测试页）本应用的窗口就是目标窗口，不算悬浮层。
         */
        fun isOwnOverlay(w: UiWindow, foreground: String?): Boolean =
            w.type == UiWindow.TYPE_ACCESSIBILITY_OVERLAY || (w.pkg == SELF_PACKAGE && foreground != SELF_PACKAGE)

        /** 视觉目标处可点击祖先超过屏幕面积的这个百分比时，不检查它的整棵子树（那是整页容器，不是按钮）。 */
        const val MAX_VISUAL_CONTAINER_PCT = 30L

        /** 坐标兜底时手势点按的随机范围（像素，半径）。 */
        const val POINT_JITTER_PX = 6.0

        /**
         * 禁点词（2.8 / 0.4）。比较前去掉空白、统一小写。只能加不能删；每个词都有单测。
         * 覆盖：付费与资金、开通订阅、授权绑定与账号、下载安装与跳转其他 App、广告转化按钮、分享与拨号。
         */
        val FORBIDDEN_WORDS: List<String> = listOf(
            // 付费与资金
            "支付", "付款", "购买", "下单", "充值", "提现", "转账", "抢购", "确认订单", "提交订单", "免密",
            // 开通与订阅
            "开通", "续费", "订阅", "签约",
            // 授权、绑定与账号
            "授权", "绑定", "允许", "实名", "登录", "注册",
            // 下载、安装、打开其他 App
            "下载", "安装", "打开app", "打开应用", "立即打开", "去打开", "跳转",
            // 广告转化按钮
            "立即体验", "去看看", "了解详情", "查看详情", "了解更多", "去使用", "立即使用",
            // 分享与通话
            "分享", "拨打",
            // 英文
            "buy", "purchase", "subscribe", "install", "download", "openapp",
        )

        private val NORMALIZED = FORBIDDEN_WORDS.map { normalize(it) to it }

        /**
         * 关闭类按钮文字（精确匹配，去空白、小写）：不做“行内说明”检查。全局弹窗库的按钮文字都应在这里（有单测）。
         */
        val DISMISS_WORDS: List<String> = listOf(
            "×", "x", "✕", "✖", "╳", "⨯", "关闭", "关闭按钮", "关闭广告", "关闭弹窗", "close",
            "以后再说", "下次再说", "稍后再说", "暂不更新", "以后更新", "稍后更新", "下次再说吧", "残忍拒绝", "暂不需要",
            "暂不", "暂不开启", "暂不使用", "暂时不用", "不了", "不用了", "下次吧", "残忍离开", "狠心离开",
            "我知道了", "知道了", "好的", "我已知晓", "朕知道了",
            "不感兴趣", "不再提醒", "今日不再提醒", "不再显示", "不再弹出",
            "跳过", "取消",
        )
        private val DISMISS = DISMISS_WORDS.map { normalize(it) }.toSet()

        fun normalize(s: String): String = s.filterNot { it.isWhitespace() }.lowercase()

        /** 文字里含有的第一个禁点词；没有为 null。 */
        fun findForbidden(text: String): String? {
            val t = normalize(text)
            if (t.isEmpty()) return null
            return NORMALIZED.firstOrNull { (n, _) -> n in t }?.second
        }

        /** 永远不点的包：系统界面、权限控制器、安装器、安全中心、桌面、本应用（与规则校验同一份名单）。 */
        fun isForbiddenPackage(pkg: String): Boolean = RuleParser.isSystemPackage(pkg)

        /** 节点中心区域（宽高各取中间 40%，至少 2 像素）：手势点按在这里随机取点。 */
        fun centerArea(b: Bounds): Bounds {
            val dx = (b.width * 0.3).toInt().coerceAtMost((b.width - 2) / 2).coerceAtLeast(0)
            val dy = (b.height * 0.3).toInt().coerceAtMost((b.height - 2) / 2).coerceAtLeast(0)
            return Bounds(b.left + dx, b.top + dy, b.right - dx, b.bottom - dy)
        }

        private fun clip(s: String) = s.replace('\n', ' ').let { if (it.length > 24) it.take(24) + "…" else it }
    }
}
