package com.pddhelper.autoswipe.service.accessibility

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.res.Configuration
import android.os.PowerManager
import android.view.accessibility.AccessibilityNodeInfo
import com.pddhelper.autoswipe.guard.GuardConfig
import com.pddhelper.autoswipe.guard.GuardEnvironment
import com.pddhelper.autoswipe.guard.GuardSnapshot
import com.pddhelper.autoswipe.data.AppData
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

        val ignorePageType = AppData.settings.value.ignorePageType
        var pkg: String? = null
        var page: com.pddhelper.autoswipe.guard.PageClassification? = null
        if (screenOn && !locked) {
            val root = try { service.rootInActiveWindow } catch (_: RuntimeException) { null }
            if (root != null) {
                try {
                    val rootPkg = root.packageName?.toString()
                    val eventPkg = SwipeAccessibilityService.lastEventPackage
                    pkg = if (eventPkg == null || eventPkg == rootPkg) rootPkg else null
                    // 忽略页面类型时连节点树都不遍历：省电，也彻底避开页面识别的误判
                    if (pkg == config.targetPackage && !landscape && !ignorePageType) {
                        val rules = config.pageRules.copy(learned = AppData.settings.value.learnedRule)
                        page = PageClassifier.classify(NodeCapture.toLite(root), rules)
                    }
                } finally {
                    NodeCapture.recycleCompat(root)
                }
            }
        }
        return GuardSnapshot(screenOn, locked, landscape, pkg, page, ignorePageType)
    }
}
