package com.pddhelper.autoswipe.automation.perception

import com.pddhelper.autoswipe.guard.NodeLite
import com.pddhelper.autoswipe.vision.OcrLine
import com.pddhelper.autoswipe.vision.VisionFrame
import com.pddhelper.autoswipe.vision.VisionSource

/**
 * 节点模型（2.3，第 7 轮）：在 v1 [NodeLite] 的基础上增加 viewId、可见标记、在树中的路径，文字上限放宽到 120。
 * 纯数据，只在内存里用于本地匹配；只有用户主动"采样导出"时才会写入文件。
 */
data class UiNode(
    val className: String? = null,
    /** 控件资源名（如 `com.example:id/close`）；需要无障碍配置 `flagReportViewIds`。 */
    val viewId: String? = null,
    val text: String? = null,
    val desc: String? = null,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
    val clickable: Boolean = false,
    val scrollable: Boolean = false,
    val editable: Boolean = false,
    val visible: Boolean = true,
    /** 在树中的下标路径，如 `0/3/1`（调试定位用）。 */
    val path: String = "0",
    val children: List<UiNode> = emptyList(),
) {
    val width get() = right - left
    val height get() = bottom - top

    /** 先序遍历整棵子树（含自身）。 */
    fun walk(): Sequence<UiNode> = sequence {
        val stack = ArrayDeque<UiNode>()
        stack.addLast(this@UiNode)
        while (stack.isNotEmpty()) {
            val n = stack.removeLast()
            yield(n)
            for (i in n.children.indices.reversed()) stack.addLast(n.children[i])
        }
    }

    /**
     * 兼容 v1：转成 [NodeLite]（`PageFeatures` / `PageClassifier` / 页面校准用）。
     * 文字按 v1 的 40 字截断，保证"学到的"与"运行时看到的"一致。
     */
    fun toLite(textLimit: Int = LEGACY_TEXT): NodeLite = NodeLite(
        className = className,
        text = text?.take(textLimit),
        desc = desc?.take(textLimit),
        left = left, top = top, right = right, bottom = bottom,
        scrollable = scrollable,
        editable = editable,
        clickable = clickable,
        children = children.map { it.toLite(textLimit) },
    )

    companion object {
        const val LEGACY_TEXT = 40
    }
}

/** 一个无障碍窗口。type 同 AccessibilityWindowInfo：1=应用，2=输入法，3=系统，4=无障碍覆盖层，5=分屏分隔条。 */
data class UiWindow(
    val id: Int = 0,
    val type: Int = TYPE_APPLICATION,
    val layer: Int = 0,
    val pkg: String? = null,
    val active: Boolean = false,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
    val root: UiNode? = null,
) {
    companion object {
        const val TYPE_APPLICATION = 1
        const val TYPE_SYSTEM = 3
        const val TYPE_ACCESSIBILITY_OVERLAY = 4
    }
}

/** 采集限量（2.3）：默认深度 ≤ 30、节点 ≤ 1500、文字 ≤ 120；可在规则 `defaults.capture` 里按 App 调整。 */
data class CaptureLimits(val maxDepth: Int = 30, val maxNodes: Int = 1500, val maxText: Int = 120) {
    companion object {
        val DEFAULT = CaptureLimits()

        /** v1（第 4～6 轮）守卫与页面校准使用的限量；拼多多内置规则沿用它，保证校准学到的特征与运行时一致。 */
        val LEGACY = CaptureLimits(maxDepth = 14, maxNodes = 600, maxText = UiNode.LEGACY_TEXT)
    }
}

/** 一次节点采集的结果。 */
data class CapturedWindows(
    val windows: List<UiWindow>,
    val nodeCount: Int,
    val truncated: Boolean,
    val captureMs: Long,
) {
    companion object {
        val EMPTY = CapturedWindows(emptyList(), 0, false, 0)
    }
}

/**
 * 屏幕快照（2.3）。便宜的部分（前台包名、Activity 类名、屏幕尺寸）在创建时就有；
 * 节点树是**按需**采集的：只有规则真的需要看节点时（如 `exists`）才遍历，并在本快照内缓存。
 * 这样"任意视频 App""忽略页面类型"这类不看页面的规则，与 v1 一样完全不遍历节点树。
 */
class ScreenSnapshot(
    /** 已确认的前台包名；取不到为 null（不确定）。 */
    val foregroundPackage: String?,
    /** 最近一次窗口状态事件的类名（常是 Activity 名）；取不到为 null。 */
    val activity: String? = null,
    val screenWidth: Int = 0,
    val screenHeight: Int = 0,
    val capturedAtMs: Long = 0,
    /** 前台是设备默认桌面。 */
    val foregroundIsHome: Boolean = false,
    /** 第 12 轮：截图来源（Android 11+）；同一快照内至多截一次图，且只在真正需要时（`ocr:` 选择器、"×"模板兜底）。 */
    private val vision: VisionSource = VisionSource.NONE,
    private val loader: (CaptureLimits) -> CapturedWindows = { CapturedWindows.EMPTY },
) {
    @Volatile
    private var loaded: CapturedWindows? = null

    /** 横屏（宽 > 高）；尺寸未知时为 false。 */
    val landscape: Boolean get() = screenWidth > 0 && screenHeight > 0 && screenWidth > screenHeight

    /** 节点树是否已经采集过（调试日志区分"未采集"与"采到 0 个"）。 */
    val nodesLoaded: Boolean get() = loaded != null

    /** 已采集的结果；未采集时为 null。 */
    val captured: CapturedWindows? get() = loaded

    /** 取节点树：首次调用时按 [limits] 采集，之后返回缓存（同一快照内限量以第一次为准）。 */
    @Synchronized
    fun windows(limits: CaptureLimits = CaptureLimits.DEFAULT): CapturedWindows =
        loaded ?: loader(limits).also { loaded = it }

    /**
     * 主窗口根节点：前台包名的活动窗口优先（与 v1 守卫看到的一致），否则取该包层级最高的应用窗口。
     */
    fun primaryRoot(limits: CaptureLimits = CaptureLimits.DEFAULT): UiNode? {
        val ws = windows(limits).windows.filter { it.root != null }
        val pkg = foregroundPackage
        return (ws.firstOrNull { it.active && (pkg == null || it.pkg == pkg) }
            ?: ws.filter { it.type == UiWindow.TYPE_APPLICATION && it.pkg == pkg }.maxByOrNull { it.layer })
            ?.root
    }

    @Volatile
    private var indexed: NodeIndex? = null

    /** 节点扁平索引（父子关系、子树范围）；首次调用时建立并缓存（第 8 轮）。 */
    @Synchronized
    fun index(limits: CaptureLimits = CaptureLimits.DEFAULT): NodeIndex =
        indexed ?: NodeIndex(windows(limits).windows).also { indexed = it }

    @Volatile
    private var frameTried = false

    @Volatile
    private var frame: VisionFrame? = null

    /** 本快照的截图：首次调用时截取，之后返回缓存（取不到也只试一次）。[reason] 只用于调试日志。 */
    @Synchronized
    fun visionFrame(reason: String): VisionFrame? {
        if (!frameTried) {
            frameTried = true
            frame = vision.capture(reason)
        }
        return frame
    }

    /** 已截取的帧（不触发截图）；没截过或没截到为 null。 */
    val loadedFrame: VisionFrame? get() = frame

    /** 本快照的 OCR 结果（需要时截图并识别）；视觉不可用为 null。 */
    fun ocrLines(reason: String = "ocr"): List<OcrLine>? = visionFrame(reason)?.ocr()?.lines

    /**
     * 节点树"几乎没有文字"（第 12 轮 `ocrFallback` 的触发条件）：前台 App 窗口里可见的带文字/描述的节点少于 [SPARSE_TEXT_NODES] 个。
     * WebView 活动页、自绘广告常常整页只有一个空节点。
     */
    fun textSparse(limits: CaptureLimits = CaptureLimits.DEFAULT): Boolean =
        allNodes(limits).filter { it.visible && (!it.text.isNullOrBlank() || !it.desc.isNullOrBlank()) }.take(SPARSE_TEXT_NODES).count() < SPARSE_TEXT_NODES

    /** 所有已采集窗口的全部节点。 */
    fun allNodes(limits: CaptureLimits = CaptureLimits.DEFAULT): Sequence<UiNode> =
        windows(limits).windows.asSequence().mapNotNull { it.root }.flatMap { it.walk() }

    companion object {
        /** 少于这么多个带文字的节点 = 节点树"几乎没有文字"。 */
        const val SPARSE_TEXT_NODES = 3

        /** 测试/夹具用：节点树已知的快照；[frame] 非空 = 截图（与 OCR 结果）也已知。 */
        fun of(
            foregroundPackage: String?,
            windows: List<UiWindow>,
            activity: String? = null,
            screenWidth: Int = 0,
            screenHeight: Int = 0,
            foregroundIsHome: Boolean = false,
            frame: VisionFrame? = null,
        ): ScreenSnapshot {
            val count = windows.sumOf { w -> w.root?.walk()?.count() ?: 0 }
            val cap = CapturedWindows(windows, count, truncated = false, captureMs = 0)
            val source = frame?.let { f -> VisionSource { f } } ?: VisionSource.NONE
            return ScreenSnapshot(foregroundPackage, activity, screenWidth, screenHeight, 0, foregroundIsHome, source) { cap }
        }
    }
}

/** 感知层入口（Android 实现：`service/accessibility/AccessibilitySnapshotProvider`；测试用脚本化假实现）。 */
fun interface SnapshotProvider {
    fun capture(): ScreenSnapshot
}

/**
 * 快照指纹（2.3）：对"可见文字集合 + 可点击控件边界"做哈希，看门狗据此判断画面是否在变化。
 * 与节点顺序无关；稳定的 64 位 FNV-1a，跨进程/版本一致。
 */
object SnapshotFingerprint {
    /**
     * 第 12 轮：快照已经做过 OCR 时，把识别到的文字也算进指纹（WebView/自绘页面节点树不变，只有画面在变），
     * 不会为了算指纹去截图。
     */
    fun of(snapshot: ScreenSnapshot, limits: CaptureLimits): Long {
        val base = of(snapshot.windows(limits).windows)
        val f = snapshot.loadedFrame?.takeIf { it.ocrLoaded } ?: return base
        val lines = f.ocr()?.lines?.map { it.text }?.sorted() ?: return base
        if (lines.isEmpty()) return base
        return base xor fnv1a("ocr\u0003" + lines.joinToString("\u0001"))
    }

    fun of(windows: List<UiWindow>): Long {
        val texts = sortedSetOf<String>()
        val clicks = sortedSetOf<String>()
        for (w in windows) {
            val root = w.root ?: continue
            for (n in root.walk()) {
                if (!n.visible) continue
                n.text?.takeIf { it.isNotBlank() }?.let { texts += it }
                n.desc?.takeIf { it.isNotBlank() }?.let { texts += "#$it" }
                if (n.clickable) clicks += "${n.left},${n.top},${n.right},${n.bottom}"
            }
        }
        return fnv1a(texts.joinToString("\u0001") + "\u0002" + clicks.joinToString("\u0001"))
    }

    private fun fnv1a(s: String): Long {
        var h = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
        for (c in s) {
            h = h xor c.code.toLong()
            h *= 0x100000001b3L
        }
        return h
    }
}
