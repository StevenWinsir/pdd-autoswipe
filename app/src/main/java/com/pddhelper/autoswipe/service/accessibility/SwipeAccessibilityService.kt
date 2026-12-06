package com.pddhelper.autoswipe.service.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.os.SystemClock
import com.pddhelper.autoswipe.data.AppData
import com.pddhelper.autoswipe.guard.GuardConfig
import com.pddhelper.autoswipe.guard.InterventionFilter
import com.pddhelper.autoswipe.monitor.RunGuardian
import com.pddhelper.autoswipe.service.foreground.SchedulerController
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunStateHub

/**
 * 无障碍服务（第 1 轮骨架）：只负责把"连接/断开"上报给全局状态机。
 * 手势分发见 [GestureDispatcher]（第 2 轮）；前台/页面检测与用户介入见 guard 模块（第 4 轮）。
 */
class SwipeAccessibilityService : AccessibilityService() {

    /** 手势分发入口（第 2 轮）；单实例保证同一时间只有一个手势。 */
    val gestureDispatcher by lazy { GestureDispatcher(this) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        lastEventPackage = null
        lastEventClass = null
        RunStateHub.dispatch(RunEvent.AccessibilityConnected)
        // 第 6 轮：若上一次运行没有正常结束（断开/进程被杀），提醒"已重连但不会自动继续"；状态已回到空闲
        RunGuardian.onAccessibilityConnected(this)
    }

    /**
     * 第 4 轮：只做两件事，都不读取、不记录页面内容：
     * 1) 记下最近一次窗口状态事件的包名（前台双重确认的一半）与类名（第 7 轮：常是 Activity 名，规则的 `activity` 条件用）；
     * 2) 判断是否为"用户自己的操作"（触摸开始 / 拼多多内的滚动，且不是自己手势造成的）并通知守卫。
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val config = SchedulerController.guardConfig
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString()
                if (pkg != null) {
                    lastEventPackage = pkg
                    lastEventClass = event.className?.toString()
                }
            }
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> {
                com.pddhelper.autoswipe.tools.ToolsOverlay.onTouchStart()
                if (isUserEvent(InterventionFilter.EventKind.TOUCH_START, config)) SchedulerController.onUserIntervention()
            }
            // 第 10 轮：只在示教录制期间订阅（见 setClickEventsEnabled），交给录制器
            AccessibilityEvent.TYPE_VIEW_CLICKED -> com.pddhelper.autoswipe.tools.ToolsOverlay.onViewClicked(this, event)
            // “忽略页面类型”时不再用拼多多内的滚动事件推断用户操作（其他 App 一律不用滚动推断，只认真实触摸）：直播间弹幕、轮播、自动播放等
            // 页面自身的滚动会被误当成“用户在滑”而反复暂停；真实触摸（触摸交互开始）和手势被取消仍然会让位。
            AccessibilityEvent.TYPE_VIEW_SCROLLED ->
                if (!AppData.settings.value.ignorePageType &&
                    event.packageName?.toString() == config.targetPackage &&
                    isUserEvent(InterventionFilter.EventKind.SCROLL, config)
                ) SchedulerController.onUserIntervention()
        }
    }

    private fun isUserEvent(kind: InterventionFilter.EventKind, config: GuardConfig): Boolean {
        val d = gestureDispatcher
        val since = d.lastFinishedAtMs?.let { SystemClock.elapsedRealtime() - it }
        return InterventionFilter.isUserEvent(kind, d.isBusy, since, config)
    }

    /**
     * 示教录制（第 10 轮，交接书 1.2 / 2.9）：录制期间临时订阅 `TYPE_VIEW_CLICKED`，录完立即取消。
     * 平时不订阅：运行时不需要知道用户点了什么，也少一类事件。
     */
    fun setClickEventsEnabled(on: Boolean) {
        val info = serviceInfo ?: return
        val type = AccessibilityEvent.TYPE_VIEW_CLICKED
        val next = if (on) info.eventTypes or type else info.eventTypes and type.inv()
        if (next != info.eventTypes) {
            info.eventTypes = next
            serviceInfo = info
        }
    }

    override fun onInterrupt() {
        // 无需处理
    }

    /** 用户在系统设置里关闭服务时系统会调用 onUnbind，据此立即进入异常状态。 */
    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        com.pddhelper.autoswipe.tools.ToolsOverlay.onServiceGone()
        RunStateHub.dispatch(RunEvent.AccessibilityDisconnected)
        RunGuardian.onAccessibilityLost(this) // 运行期间立即提醒，不等闹钟
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        com.pddhelper.autoswipe.tools.ToolsOverlay.onServiceGone()
        RunStateHub.dispatch(RunEvent.AccessibilityDisconnected)
        RunGuardian.onAccessibilityLost(this)
        super.onDestroy()
    }

    companion object {
        /** 当前已连接的服务实例；未连接时为 null（调用方必须判空，null 即"不可滑"）。 */
        @Volatile
        var instance: SwipeAccessibilityService? = null
            private set

        /** 最近一次窗口状态事件的包名；服务重连后清空。 */
        @Volatile
        var lastEventPackage: String? = null
            internal set

        /**
         * 与 [lastEventPackage] 同一事件的类名（第 7 轮）：Activity 切换时就是 Activity 类名（如激励广告 SDK 的播放页），
         * 弹出对话框时可能是 Dialog/View 类名。服务重连后清空。
         */
        @Volatile
        var lastEventClass: String? = null
            internal set
    }
}
