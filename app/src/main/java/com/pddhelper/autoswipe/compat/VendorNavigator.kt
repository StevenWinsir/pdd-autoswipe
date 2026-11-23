package com.pddhelper.autoswipe.compat

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import com.pddhelper.autoswipe.app.ui.SettingsNavigator

/** 打开厂商设置页。 */
object VendorNavigator {
    fun detect(): Vendor = VendorDetector.detect(Build.MANUFACTURER, Build.BRAND)

    enum class Result { DIRECT, GENERIC }

    /**
     * 依次尝试该步的直达候选；全部失败（组件不存在 / 不允许外部启动）则退回通用页：
     * 电池类 → 系统电池优化列表；其他 → 本应用的应用详情页。绝不抛异常。
     */
    fun open(context: Context, step: GuideStep): Result {
        for (t in step.targets) {
            val intent = Intent().setComponent(ComponentName(t.pkg, t.cls)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return Result.DIRECT
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            } catch (_: RuntimeException) {
            }
        }
        when (step.kind) {
            StepKind.BATTERY -> SettingsNavigator.openBattery(context)
            StepKind.AUTOSTART -> SettingsNavigator.openAppDetails(context)
            StepKind.LOCK_TASK -> Unit // 只能手动，不跳转
        }
        return Result.GENERIC
    }
}
