package com.pddhelper.autoswipe.service.accessibility

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.pddhelper.autoswipe.guard.GuardAlert
import com.pddhelper.autoswipe.state.AutoPauseReason

/** 页面类自动暂停时震动提醒（只震动；悬浮窗变色属第 5 轮）。 */
class VibrateAlert(private val context: Context) : GuardAlert {
    override fun alert(reason: AutoPauseReason) {
        val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 120, 80, 120), -1))
    }
}
