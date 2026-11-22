package com.pddhelper.autoswipe.service.accessibility

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.PowerManager
import android.view.accessibility.AccessibilityNodeInfo
import com.pddhelper.autoswipe.guard.GuardConfig
import com.pddhelper.autoswipe.guard.GuardEnvironment
import com.pddhelper.autoswipe.guard.GuardSnapshot
import com.pddhelper.autoswipe.guard.NodeLite
import com.pddhelper.autoswipe.guard.PageClassifier

/**
 * 守卫的真实环境采样（2.3）。取不到的信息一律给"不确定"（null / 未知页），由守卫暂停。
 *
 * 前台包名双重确认：最近一次窗口状态事件的包名 与 活动窗口根节点包名 必须一致才算确认。
 * （注意：包名过滤只订阅拼多多与本 App，切到桌面/微信不会有事件，靠根节点包名发现"离开"。）
 *
 * 节点遍历限深限量，用完即回收；文字只在内存里本地匹配，不记录、不上传。
 */
class AccessibilityGuardEnvironment(
    private val service: AccessibilityService,
    private val config: GuardConfig,
) : GuardEnvironment {

    override fun capture(): GuardSnapshot {
        val power = service.getSystemService(PowerManager::class.java)
        val keyguard = service.getSystemService(KeyguardManager::class.java)
        val screenOn = power?.isInteractive ?: false
        val locked = keyguard?.isKeyguardLocked ?: true
        val landscape = service.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        var pkg: String? = null
        var page: com.pddhelper.autoswipe.guard.PageClassification? = null
        if (screenOn && !locked) {
            val root = try { service.rootInActiveWindow } catch (_: RuntimeException) { null }
            if (root != null) {
                try {
                    val rootPkg = root.packageName?.toString()
                    val eventPkg = SwipeAccessibilityService.lastEventPackage
                    pkg = if (eventPkg == null || eventPkg == rootPkg) rootPkg else null
                    if (pkg == config.targetPackage && !landscape) {
                        page = PageClassifier.classify(toLite(root, 0, IntArray(1)), config.pageRules)
                    }
                } finally {
                    recycleCompat(root)
                }
            }
        }
        return GuardSnapshot(screenOn, locked, landscape, pkg, page)
    }

    /** 只收可见节点；深度与总数设上限，超限的子树直接丢弃（页面会因特征不足而判为"未识别"→暂停）。 */
    private fun toLite(node: AccessibilityNodeInfo, depth: Int, count: IntArray): NodeLite {
        count[0]++
        val r = Rect().also { node.getBoundsInScreen(it) }
        val kids = ArrayList<NodeLite>()
        if (depth < MAX_DEPTH) {
            for (i in 0 until node.childCount) {
                if (count[0] >= MAX_NODES) break
                val c = node.getChild(i) ?: continue
                try {
                    if (c.isVisibleToUser) kids += toLite(c, depth + 1, count)
                } finally {
                    recycleCompat(c)
                }
            }
        }
        return NodeLite(
            className = node.className?.toString(),
            text = node.text?.toString()?.take(MAX_TEXT),
            desc = node.contentDescription?.toString()?.take(MAX_TEXT),
            left = r.left, top = r.top, right = r.right, bottom = r.bottom,
            scrollable = node.isScrollable,
            editable = node.isEditable,
            children = kids,
        )
    }

    @Suppress("DEPRECATION")
    private fun recycleCompat(n: AccessibilityNodeInfo) {
        try { n.recycle() } catch (_: RuntimeException) { }
    }

    private companion object {
        const val MAX_DEPTH = 14
        const val MAX_NODES = 600
        const val MAX_TEXT = 40
    }
}
