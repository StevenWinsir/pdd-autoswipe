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
 * （v1.1：不再限定包名，支持任意视频 App；桌面/本应用/系统界面在前台算“已离开”。）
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
        var isHome = false
        var page: com.pddhelper.autoswipe.guard.PageClassification? = null
        if (screenOn && !locked) {
            val root = try { service.rootInActiveWindow } catch (_: RuntimeException) { null }
            if (root != null) {
                try {
                    val rootPkg = root.packageName?.toString()
                    val eventPkg = SwipeAccessibilityService.lastEventPackage
                    pkg = if (eventPkg == null || eventPkg == rootPkg) rootPkg else null
                    isHome = pkg != null && pkg in HomePackages.get(service)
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
        return GuardSnapshot(screenOn, locked, landscape, pkg, page, ignorePageType, isHome)
    }
}

/** 设备上所有桌面（启动器）的包名；进程内只解析一次（守卫与快照共用）。 */
object HomePackages {
    @Volatile
    private var cache: Set<String>? = null

    fun get(service: AccessibilityService): Set<String> = cache ?: try {
        val i = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
        service.packageManager.queryIntentActivities(i, 0).map { it.activityInfo.packageName }.toSet()
    } catch (_: RuntimeException) { emptySet() }.also { if (it.isNotEmpty()) cache = it } // 解析失败不缓存，下次重试
}
