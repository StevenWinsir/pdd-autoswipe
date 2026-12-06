package com.pddhelper.autoswipe.monitor

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.pddhelper.autoswipe.R
import com.pddhelper.autoswipe.app.ui.MainActivity
import com.pddhelper.autoswipe.app.ui.PermissionChecker
import com.pddhelper.autoswipe.data.DebugLog
import com.pddhelper.autoswipe.service.accessibility.SwipeAccessibilityService
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.RunStateHub

/**
 * 断线守护（2.7 / 第 6 轮 2）。
 *
 * 一次运行开始时 [arm]：写下持久化标记并设一个会"跨进程存活"的闹钟，每 15 秒唤醒 [WatchdogReceiver]。
 * 无障碍被关闭/进程被杀后，进程内的代码都不在了，只有闹钟还会来——所以 30 秒内能发出提醒。
 * 正常停止时 [disarm]。故障后**不会自动恢复运行**：重连只会让状态回到"空闲"并提醒用户手动开始。
 *
 * 不申请精确闹钟权限，用 `setAndAllowWhileIdle`（运行期间屏幕常亮，闹钟基本准点）。
 */
object RunGuardian {
    private const val PREFS = "guardian"
    private const val K_EXPECT = "expect_active"
    private const val K_ALERTED = "alerted"
    private const val K_ARMED_AT = "armed_at"
    private const val CHANNEL_FAULT = "fault_alert"
    private const val NOTIF_ID = 1003
    private const val REQ_ALARM = 77

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun expectActive(c: Context) = prefs(c).getBoolean(K_EXPECT, false)

    fun arm(c: Context) {
        prefs(c).edit().putBoolean(K_EXPECT, true).putLong(K_ARMED_AT, System.currentTimeMillis()).remove(K_ALERTED).apply()
        schedule(c)
    }

    fun disarm(c: Context) {
        prefs(c).edit().putBoolean(K_EXPECT, false).remove(K_ALERTED).apply()
        cancelAlarm(c)
    }

    // ------------------------------------------------------------ 进程内事件

    /** 无障碍服务断开（onUnbind/onDestroy）：运行期间立即提醒，不必等闹钟。 */
    fun onAccessibilityLost(c: Context) {
        if (!expectActive(c)) return
        post(c, FaultAlert.ACCESSIBILITY_OFF)
    }

    /** 无障碍服务（重新）连接：若上一次运行没有正常结束，提醒"不会自动继续"，并结束守护。 */
    fun onAccessibilityConnected(c: Context) {
        if (!expectActive(c)) return
        disarm(c)
        post(c, FaultAlert.RECONNECTED)
    }

    // ------------------------------------------------------------ 闹钟

    internal fun onAlarm(c: Context) {
        val expect = expectActive(c)
        if (!expect) return
        val state = RunStateHub.state.value
        val runActive = state == RunState.Running || state is RunState.AutoPaused ||
            state == RunState.ManualPaused || state == RunState.Resting
        val setting = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        val comp = ComponentName(c, SwipeAccessibilityService::class.java)
        val enabled = PermissionChecker.isServiceListed(setting, comp.flattenToString(), comp.flattenToShortString())
        val alert = WatchdogLogic.evaluate(true, enabled, SwipeAccessibilityService.instance != null, runActive)
        val last = prefs(c).getString(K_ALERTED, null)?.let { runCatching { FaultAlert.valueOf(it) }.getOrNull() }
        if (WatchdogLogic.shouldPost(alert, last)) post(c, alert!!)
        if (expectActive(c)) schedule(c)
    }

    private fun alarmIntent(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c, REQ_ALARM, Intent(c, WatchdogReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun schedule(c: Context) {
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        runCatching {
            am.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + WatchdogLogic.INTERVAL_MS,
                alarmIntent(c),
            )
        }
    }

    private fun cancelAlarm(c: Context) {
        (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(alarmIntent(c))
    }

    // ------------------------------------------------------------ 通知

    /**
     * 第 13 轮：进程被杀/崩溃后的提醒补上原因——系统记录的退出原因（Android 11+）或本应用记录的崩溃。
     * 只看本次运行开始之后的记录。
     */
    private fun detail(c: Context, alert: FaultAlert): String? {
        if (alert == FaultAlert.ACCESSIBILITY_OFF) return null
        val since = prefs(c).getLong(K_ARMED_AT, 0L)
        ExitHistory.check(c) // 本进程启动时已读过；这里再读一次以防提醒先于记录
        ExitHistory.latestAbnormalSince(c, since)?.let { r ->
            return "系统记录的原因：${r.label}" + (ExitReasons.advice(r)?.let { "。建议：$it" } ?: "")
        }
        CrashRecorder.last(c)?.takeIf { it.first >= since }?.let { return "原因：应用崩溃（已记录，可在“统计”页查看）" }
        return null
    }

    private fun post(c: Context, alert: FaultAlert) {
        prefs(c).edit().putString(K_ALERTED, alert.name).apply()
        DebugLog.write("fault alert: $alert")
        val text = alert.text + (detail(c, alert)?.let { "\n$it" } ?: "")
        val nm = c.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_FAULT, "异常提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "无障碍服务断开、运行被系统中断时提醒"
                },
            )
        }
        // 无障碍断开：点通知直接去系统无障碍设置；其他：回到 App
        val target = if (alert == FaultAlert.ACCESSIBILITY_OFF) Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        else Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val content = PendingIntent.getActivity(
            c, alert.ordinal, target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(c, CHANNEL_FAULT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(alert.title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(content)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .build()
        val compat = NotificationManagerCompat.from(c)
        if (compat.areNotificationsEnabled()) {
            @Suppress("MissingPermission")
            runCatching { compat.notify(NOTIF_ID, n) }
        }
    }
}

/** 闹钟接收器：不导出，只接收本应用设的闹钟。 */
class WatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) = RunGuardian.onAlarm(context)
}
