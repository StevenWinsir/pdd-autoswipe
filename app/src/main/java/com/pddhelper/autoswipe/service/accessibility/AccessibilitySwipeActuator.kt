package com.pddhelper.autoswipe.service.accessibility

import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.scheduler.SwipeActuator
import com.pddhelper.autoswipe.engine.scheduler.SwipeKind
import com.pddhelper.autoswipe.engine.scheduler.SwipePlanner

/**
 * 调度器的真实执行器：取无障碍服务实例 → 取当前窗口可用区域 → 生成方案 → 分发。
 * 任何一环取不到都返回 null（调度器据此暂停，"不确定就不滑"）。
 */
class AccessibilitySwipeActuator(private val planner: SwipePlanner) : SwipeActuator {
    override suspend fun swipe(kind: SwipeKind): GestureResult? {
        val svc = SwipeAccessibilityService.instance ?: return null
        val area = ScreenAreaResolver.resolve(svc) ?: return null
        val plan = planner.plan(kind, area) ?: return null
        return svc.gestureDispatcher.dispatch(plan)
    }
}
