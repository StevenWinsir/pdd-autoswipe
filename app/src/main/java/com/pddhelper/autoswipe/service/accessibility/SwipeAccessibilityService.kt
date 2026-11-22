package com.pddhelper.autoswipe.service.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunStateHub

/**
 * 无障碍服务（第 1 轮骨架）：只负责把"连接/断开"上报给全局状态机。
 * 手势分发（第 2 轮）、前台与页面检测（第 4 轮）暂未实现。
 */
class SwipeAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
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
        RunStateHub.dispatch(RunEvent.AccessibilityDisconnected)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        RunStateHub.dispatch(RunEvent.AccessibilityDisconnected)
        super.onDestroy()
    }
}
