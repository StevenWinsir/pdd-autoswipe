package com.pddhelper.autoswipe.service.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.CapturedWindows
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotProvider
import com.pddhelper.autoswipe.automation.perception.UiWindow
import com.pddhelper.autoswipe.vision.VisionSource

/**
 * 感知层的无障碍实现（交接书 2.3）。
 *
 * - 前台包名：与守卫相同的双重确认（最近窗口状态事件的包名 与 活动窗口根节点包名 一致才算）；
 * - Activity：最近一次窗口状态事件的类名；
 * - 节点树**按需**采集：只遍历前台 App 自己的窗口（活动窗口优先，再按层级从上到下），不遍历其他 App；
 *   深度/节点数按规则的限量，超限截断并标记；取不到窗口列表时退回活动窗口。
 *
 * 文字只在内存中用于匹配，不落盘、不上传。节点用完即回收。
 * 第 12 轮：[vision] = 截图来源（Android 11+），快照需要时才截图（见 `ScreenSnapshot.visionFrame`）。
 */
class AccessibilitySnapshotProvider(
    private val service: AccessibilityService,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val vision: VisionSource = VisionSource.NONE,
) : SnapshotProvider {

    override fun capture(): ScreenSnapshot {
        val metrics = service.resources.displayMetrics
        var pkg: String? = null
        val root = try { service.rootInActiveWindow } catch (_: RuntimeException) { null }
        if (root != null) {
            try {
                val rootPkg = root.packageName?.toString()
                val eventPkg = SwipeAccessibilityService.lastEventPackage
                pkg = if (eventPkg == null || eventPkg == rootPkg) rootPkg else null
            } finally {
                NodeCapture.recycleCompat(root)
            }
        }
        val activity = SwipeAccessibilityService.lastEventClass
            ?.takeIf { pkg != null && SwipeAccessibilityService.lastEventPackage == pkg }
        val fg = pkg
        return ScreenSnapshot(
            foregroundPackage = fg,
            activity = activity,
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels,
            capturedAtMs = clock(),
            foregroundIsHome = fg != null && fg in HomePackages.get(service),
            loader = { limits -> loadWindows(fg, limits) },
            vision = vision,
        )
    }

    private fun loadWindows(fg: String?, limits: CaptureLimits): CapturedWindows {
        val t0 = clock()
        if (fg == null) return CapturedWindows(emptyList(), 0, false, clock() - t0)
        val counter = NodeCapture.Counter()
        val out = ArrayList<UiWindow>()
        val wins = try { service.windows.orEmpty() } catch (_: RuntimeException) { emptyList() }
        // 活动窗口优先，其次层级从上到下：节点上限先用在最重要的窗口上（活动窗口与 v1 守卫看到的是同一棵树）
        for (w in wins.sortedWith(compareByDescending<AccessibilityWindowInfo> { it.isActive }.thenByDescending { it.layer })) {
            val r = try { w.root } catch (_: RuntimeException) { null }
            try {
                val wp = r?.packageName?.toString()
                val b = Rect().also { w.getBoundsInScreen(it) }
                val node = if (r != null && wp == fg && counter.count < limits.maxNodes) NodeCapture.toUiNode(r, limits, counter) else null
                out += UiWindow(w.id, w.type, w.layer, wp, w.isActive, b.left, b.top, b.right, b.bottom, node)
            } finally {
                r?.let(NodeCapture::recycleCompat)
            }
        }
        wins.forEach { recycleWindow(it) }
        if (out.none { it.root != null }) {
            val active: AccessibilityNodeInfo? = try { service.rootInActiveWindow } catch (_: RuntimeException) { null }
            if (active != null) {
                try {
                    if (active.packageName?.toString() == fg) {
                        val b = Rect().also { active.getBoundsInScreen(it) }
                        out += UiWindow(-1, UiWindow.TYPE_APPLICATION, Int.MAX_VALUE, fg, true, b.left, b.top, b.right, b.bottom,
                            NodeCapture.toUiNode(active, limits, counter))
                    }
                } finally {
                    NodeCapture.recycleCompat(active)
                }
            }
        }
        return CapturedWindows(out, counter.count, counter.truncated, clock() - t0)
    }

    @Suppress("DEPRECATION")
    private fun recycleWindow(w: AccessibilityWindowInfo) {
        try { w.recycle() } catch (_: RuntimeException) { }
    }
}
