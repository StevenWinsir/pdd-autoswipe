package com.pddhelper.autoswipe.service.foreground

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pddhelper.autoswipe.R
import com.pddhelper.autoswipe.app.ui.MainActivity
import com.pddhelper.autoswipe.data.AppData
import com.pddhelper.autoswipe.data.OverlaySide
import com.pddhelper.autoswipe.overlay.OverlayCallbacks
import com.pddhelper.autoswipe.overlay.OverlayController
import com.pddhelper.autoswipe.overlay.OverlayModel
import com.pddhelper.autoswipe.state.FaultReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.RunStateHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * 前台服务（specialUse）：持有常驻通知与悬浮窗，二者和主界面一样只订阅 [RunStateHub] 并只发"意图"事件，
 * 因此三处状态天然同步（任一处点暂停，另两处在下一次 StateFlow 发射时更新，远小于 1 秒）。
 *
 * 生存期：悬浮球开启，或一次运行进行中；两者都不满足时自行结束。
 */
class RunForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var overlay: OverlayController? = null
    private var lastNotification: NotificationModel? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        val model = currentModel()
        lastNotification = model
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(model), type)
        scope.launch { observe() }
        scope.launch { tick() }
        scope.launch { watchAutoStop() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> SchedulerController.pause()
            ACTION_RESUME -> SchedulerController.resume()
            ACTION_STOP -> SchedulerController.stop()
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.onConfigurationChanged()
    }

    override fun onDestroy() {
        scope.cancel()
        overlay?.destroy()
        overlay = null
        super.onDestroy()
    }

    // ------------------------------------------------------------ 状态订阅

    private suspend fun observe() {
        combine(
            RunStateHub.state, SchedulerController.stats, SchedulerController.profileName,
            AppData.settings, SchedulerController.nextSwipeAtMs, SchedulerController.gestureIssue, SchedulerController.runContext,
        ) { vals ->
            @Suppress("UNCHECKED_CAST")
            Snapshot(
                vals[0] as RunState, vals[1] as com.pddhelper.autoswipe.engine.scheduler.SchedulerStats, vals[2] as String,
                vals[3] as com.pddhelper.autoswipe.data.AppSettings, vals[4] as Long?, vals[5] as String?,
                vals[6] as com.pddhelper.autoswipe.automation.runner.RunContext,
            )
        }.collect { snap -> apply(snap) }
    }

    private data class Snapshot(
        val state: RunState,
        val stats: com.pddhelper.autoswipe.engine.scheduler.SchedulerStats,
        val profile: String,
        val settings: com.pddhelper.autoswipe.data.AppSettings,
        val next: Long?,
        val issue: String?,
        val context: com.pddhelper.autoswipe.automation.runner.RunContext,
    )

    private fun isActive(s: RunState) = s == RunState.Running || s is RunState.AutoPaused || s == RunState.ManualPaused || s == RunState.Resting

    private fun apply(snap: Snapshot) {
        val (state, stats, profile, settings) = snap
        // 1) 生存期
        if (!settings.overlayEnabled && !isActive(state)) { stopSelf(); return }

        // 2) 悬浮球
        if (settings.overlayEnabled && Settings.canDrawOverlays(this)) {
            val o = overlay ?: OverlayController(this, callbacks).also { overlay = it }
            if (!o.isShown) o.show(settings.overlaySide, settings.overlayYFraction) { SchedulerController.nowMs() }
            o.setHidden(settings.hideOverlayWhenRunning && isActive(state))
            o.render(OverlayModel(state, stats, profile, snap.next, SchedulerController.runStartedAtMs, snap.issue, snap.context))
        } else {
            overlay?.destroy()
            overlay = null
        }

        // 3) 通知
        val model = NotificationModel.from(state, stats, profile, overlayEnabled = settings.overlayEnabled, issue = snap.issue, context = snap.context.describe(null))
        if (model != lastNotification) {
            lastNotification = model
            notifySafely(NOTIF_ID, buildNotification(model))
        }
    }

    /** 每秒：刷新悬浮窗倒计时；检查悬浮窗权限是否被收回（→ 异常状态，1.4）。 */
    private suspend fun tick() {
        while (true) {
            delay(1000)
            overlay?.refreshTimes()
            if (AppData.settings.value.overlayEnabled) {
                val ok = Settings.canDrawOverlays(this)
                val s = RunStateHub.state.value
                if (!ok && s !is RunState.Error) RunStateHub.dispatch(RunEvent.OverlayPermissionLost)
                if (ok && s is RunState.Error && s.reason == FaultReason.OVERLAY_PERMISSION_LOST) RunStateHub.dispatch(RunEvent.OverlayPermissionRestored)
            }
        }
    }

    /** 到达定时 / 总运行上限时发一条普通通知（5.7）。 */
    private suspend fun watchAutoStop() {
        var prev: RunState = RunStateHub.state.value
        RunStateHub.state.collect { now ->
            if (prev != RunState.Stopped && now == RunState.Stopped) {
                delay(300) // 停止原因在状态变化之后几毫秒内写入
                val cause = SchedulerController.stopCause.value
                if (cause == SchedulerController.StopCause.TIMER || cause == SchedulerController.StopCause.LIMIT ||
                    cause == SchedulerController.StopCause.TASKS_DONE || cause == SchedulerController.StopCause.PLAN_DONE ||
                    cause == SchedulerController.StopCause.BATTERY
                ) {
                    val why = when (cause) {
                        SchedulerController.StopCause.TIMER -> "已到设定的停止时间"
                        SchedulerController.StopCause.TASKS_DONE -> "任务已全部完成"
                        SchedulerController.StopCause.PLAN_DONE -> "今日计划已全部执行完"
                        SchedulerController.StopCause.BATTERY ->
                            "电量低于 ${AppData.settings.value.deviceGuard.lowBatteryPct}% 且未充电（可在“设备保护”里调整）"
                        else -> "已达到总运行上限"
                    }
                    val detail = if (cause == SchedulerController.StopCause.PLAN_DONE) {
                        com.pddhelper.autoswipe.service.foreground.PlanSummary.text(SchedulerController.planReports.value)
                    } else "本次共上滑 ${SchedulerController.stats.value.swipes} 次"
                    val n = NotificationCompat.Builder(this, CHANNEL_ALERT)
                        .setSmallIcon(R.drawable.ic_notification)
                        .setContentTitle("已自动停止")
                        .setContentText("$why，$detail")
                        .setStyle(NotificationCompat.BigTextStyle().bigText("$why，$detail"))
                        .setContentIntent(openAppIntent())
                        .setAutoCancel(true)
                        .build()
                    notifySafely(NOTIF_ID_STOPPED, n)
                }
            }
            prev = now
        }
    }

    private val callbacks = object : OverlayCallbacks {
        override fun onStart() {
            SchedulerController.startWithActiveProfile()?.let { Toast.makeText(this@RunForegroundService, it, Toast.LENGTH_LONG).show() }
        }
        override fun onPause() = SchedulerController.pause()
        override fun onResume() = SchedulerController.resume()
        override fun onStop() = SchedulerController.stop()
        override fun onTools() {
            com.pddhelper.autoswipe.tools.ToolsOverlay.open()?.let { Toast.makeText(this@RunForegroundService, it, Toast.LENGTH_LONG).show() }
        }
        override fun onPlacementChanged(side: OverlaySide, yFraction: Float) {
            AppData.updateSettings { it.copy(overlaySide = side, overlayYFraction = yFraction) }
        }
    }

    // ------------------------------------------------------------ 通知

    private fun currentModel() = NotificationModel.from(
        RunStateHub.state.value, SchedulerController.stats.value,
        SchedulerController.profileName.value, AppData.settings.value.overlayEnabled,
    )

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_RUN, "运行状态", NotificationManager.IMPORTANCE_LOW).apply {
            description = "运行期间的常驻通知，可在此暂停/继续/停止"
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ALERT, "自动停止提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "到达定时或总运行上限而自动停止时提醒"
        })
    }

    private fun buildNotification(m: NotificationModel): Notification {
        val b = NotificationCompat.Builder(this, CHANNEL_RUN)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(m.title)
            .setContentText(m.text.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(m.text))
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        m.action?.let { a ->
            b.addAction(0, a.label, actionIntent(if (a == NotificationModel.Action.PAUSE) ACTION_PAUSE else ACTION_RESUME))
        }
        if (m.showStop) b.addAction(0, "停止", actionIntent(ACTION_STOP))
        return b.build()
    }

    private fun actionIntent(action: String): PendingIntent = PendingIntent.getService(
        this, action.hashCode(), Intent(this, RunForegroundService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    @SuppressLint("MissingPermission")
    private fun notifySafely(id: Int, n: Notification) {
        val nm = NotificationManagerCompat.from(this)
        if (nm.areNotificationsEnabled()) runCatching { nm.notify(id, n) }
    }

    companion object {
        private const val CHANNEL_RUN = "run_status"
        private const val CHANNEL_ALERT = "auto_stop"
        private const val NOTIF_ID = 1001
        private const val NOTIF_ID_STOPPED = 1002
        const val ACTION_PAUSE = "com.pddhelper.autoswipe.action.PAUSE"
        const val ACTION_RESUME = "com.pddhelper.autoswipe.action.RESUME"
        const val ACTION_STOP = "com.pddhelper.autoswipe.action.STOP"

        /** 确保服务在运行（需在前台调用：界面、或已在运行的服务）。失败返回原因，不抛异常。 */
        fun ensureRunning(context: Context): String? = try {
            ContextCompat.startForegroundService(context, Intent(context, RunForegroundService::class.java))
            null
        } catch (e: RuntimeException) {
            "无法启动前台服务：${e.message}"
        }
    }
}
