package com.pddhelper.autoswipe.service.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunStateHub

/**
 * 无障碍服务（第 1 轮骨架）：只负责把"连接/断开"上报给全局状态机。
 * 手势分发见 [GestureDispatcher]（第 2 轮）；前台与页面检测（第 4 轮）暂未实现。
 */
class SwipeAccessibilityService : AccessibilityService() {

    /** 手势分发入口（第 2 轮）；单实例保证同一时间只有一个手势。 */
    val gestureDispatcher by lazy { GestureDispatcher(this) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        RunStateHub.dispatch(RunEvent.AccessibilityConnected)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 第 4 轮实现；此处不读取、不记录任何页面内容。
    }

    override fun onInterrupt() {
        // 无需处理
    }

    /** 用户在系统设置里关闭服务时系统会调用 onUnbind，据此立即进入异常状态。 */
    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        RunStateHub.dispatch(RunEvent.AccessibilityDisconnected)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        RunStateHub.dispatch(RunEvent.AccessibilityDisconnected)
        super.onDestroy()
    }

    companion object {
        /** 当前已连接的服务实例；未连接时为 null（调用方必须判空，null 即"不可滑"）。 */
        @Volatile
        var instance: SwipeAccessibilityService? = null
            private set
    }
}
