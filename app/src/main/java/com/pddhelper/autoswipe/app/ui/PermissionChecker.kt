package com.pddhelper.autoswipe.app.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.pddhelper.autoswipe.service.accessibility.SwipeAccessibilityService

/** 四项权限的当前状态快照。 */
data class PermissionSnapshot(
    val accessibilityEnabled: Boolean = false,
    val overlayGranted: Boolean = false,
    val notificationGranted: Boolean = false,
    val batteryIgnored: Boolean = false,
)

/**
 * 权限检测。纯解析逻辑放在 [isServiceListed]，便于单元测试。
 * 电池优化只"引导"，不强制（2.7）。
 */
class PermissionChecker(private val context: Context) {

    fun snapshot(): PermissionSnapshot = PermissionSnapshot(
        accessibilityEnabled = isAccessibilityEnabled(),
        overlayGranted = Settings.canDrawOverlays(context),
        notificationGranted = isNotificationGranted(),
        batteryIgnored = isBatteryOptimizationIgnored(),
    )

    private fun isAccessibilityEnabled(): Boolean {
        val setting = Settings.Secure.getString(
            context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        )
        val component = ComponentName(context, SwipeAccessibilityService::class.java)
        return isServiceListed(setting, component.flattenToString(), component.flattenToShortString())
    }

    private fun isNotificationGranted(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun isBatteryOptimizationIgnored(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    companion object {
        /** 解析 enabled_accessibility_services（冒号分隔），判断本服务是否在列表里。 */
        fun isServiceListed(setting: String?, flattenName: String, shortName: String): Boolean {
            if (setting.isNullOrBlank()) return false
            return setting.split(':').any {
                it.equals(flattenName, ignoreCase = true) || it.equals(shortName, ignoreCase = true)
            }
        }
    }
}
