package com.pddhelper.autoswipe.service.accessibility

import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.gesture.Pt
import com.pddhelper.autoswipe.engine.gesture.ScreenArea
import com.pddhelper.autoswipe.engine.gesture.SwipePlan
import com.pddhelper.autoswipe.engine.scheduler.SwipeActuator
import com.pddhelper.autoswipe.engine.scheduler.SwipeKind
import com.pddhelper.autoswipe.engine.scheduler.SwipePlanner

/**
 * 调度器的真实执行器：取无障碍服务实例 → 取当前窗口可用区域 → 生成方案 → 分发。
 * 任何一环取不到都返回 null（调度器据此暂停，"不确定就不滑"）。
 */
class AccessibilitySwipeActuator(
    private val planner: SwipePlanner,
    /** 发前最终确认（第 4 轮守卫）；返回 false 即不滑（守卫已发出自动暂停）。 */
    private val gate: () -> Boolean = { true },
    /** 调试日志：每次滑动的起终点（占可用区域的百分比）与时长（2.8）。 */
    private val planLog: (String) -> Unit = {},
) : SwipeActuator {
    override suspend fun swipe(kind: SwipeKind): GestureResult? {
        val svc = SwipeAccessibilityService.instance ?: return null
        if (!gate()) return null
        val area = ScreenAreaResolver.resolve(svc) ?: return null
        val plan = planner.plan(kind, area) ?: return null
        planLog(describe(kind, plan, area))
        return svc.gestureDispatcher.dispatch(plan)
    }

    private fun describe(kind: SwipeKind, plan: SwipePlan, area: ScreenArea): String {
        fun px(p: Pt) = "(%.1f%%,%.1f%%)".format(java.util.Locale.ROOT, (p.x - area.left) / area.width * 100, (p.y - area.top) / area.height * 100)
        return "plan $kind start=${px(plan.start)} end=${px(plan.end)} dur=${plan.totalDurationMs}ms segs=${plan.segments.size}"
    }
}
