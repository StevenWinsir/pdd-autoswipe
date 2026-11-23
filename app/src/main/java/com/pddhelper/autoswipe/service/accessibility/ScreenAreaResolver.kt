package com.pddhelper.autoswipe.service.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import com.pddhelper.autoswipe.engine.gesture.AreaChooser
import com.pddhelper.autoswipe.engine.gesture.IntBox
import com.pddhelper.autoswipe.engine.gesture.ScreenArea

/**
 * 计算"当前窗口可用区域"（2.1）：活动应用窗口的边界，扣除状态栏、导航栏、挖孔区，
 * 用显示器坐标系表示，因此横屏、分屏下 left/top 不一定为 0。
 * 取不到信息时返回 null，调用方应当"暂停"而不是猜一个尺寸硬滑。
 */
object ScreenAreaResolver {

    fun resolve(service: AccessibilityService): ScreenArea? {
        val u = usableDisplayRect(service) ?: return null
        val a = activeAppWindowBounds(service)
        val r = AreaChooser.choose(
            IntBox(u.left, u.top, u.right, u.bottom),
            a?.let { IntBox(it.left, it.top, it.right, it.bottom) },
        ) ?: return null
        return ScreenArea(r.left.toFloat(), r.top.toFloat(), r.width.toFloat(), r.height.toFloat())
    }

    private fun activeAppWindowBounds(service: AccessibilityService): Rect? = try {
        service.windows
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }
            .firstNotNullOfOrNull { w -> Rect().also { w.getBoundsInScreen(it) }.takeIf { !it.isEmpty } }
    } catch (_: RuntimeException) {
        null
    }

    private fun usableDisplayRect(service: AccessibilityService): Rect? {
        val wm = service.getSystemService(WindowManager::class.java) ?: return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = wm.maximumWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            Rect(metrics.bounds).apply {
                left += insets.left; top += insets.top; right -= insets.right; bottom -= insets.bottom
            }
        } else {
            @Suppress("DEPRECATION")
            val d = wm.defaultDisplay
            val size = android.graphics.Point()
            @Suppress("DEPRECATION")
            d.getRealSize(size)
            // API 26–29：没有可靠的 insets 接口，靠 5% 边缘留白兜底
            Rect(0, 0, size.x, size.y)
        }
    }

    /** 失败诊断：可用区域与活动应用窗口边界（只有数字，不含内容）。 */
    fun describe(service: AccessibilityService): String =
        "usable=${usableDisplayRect(service)?.toShortString() ?: "null"} activeApp=${activeAppWindowBounds(service)?.toShortString() ?: "null"}"
}
