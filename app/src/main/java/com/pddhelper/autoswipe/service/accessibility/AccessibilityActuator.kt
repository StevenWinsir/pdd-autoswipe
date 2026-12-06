package com.pddhelper.autoswipe.service.accessibility

import android.accessibilityservice.AccessibilityService
import com.pddhelper.autoswipe.automation.action.Actuator
import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.gesture.Pt
import com.pddhelper.autoswipe.overlay.OverlayZones
import com.pddhelper.autoswipe.engine.gesture.ScreenArea
import com.pddhelper.autoswipe.engine.gesture.SwipePlan
import com.pddhelper.autoswipe.engine.scheduler.SwipeKind
import com.pddhelper.autoswipe.engine.scheduler.SwipePlanner

/**
 * 引擎的真实执行器（第 7 轮由 `AccessibilitySwipeActuator` 泛化而来）。
 *
 * 滑动：取无障碍服务实例 → 取当前窗口可用区域 → 生成方案 → 分发（逻辑与 v1 相同）。
 * 任何一环取不到都返回 null（引擎据此暂停，"不确定就不滑"）。
 * 返回：同样先过守卫的发前确认，再发全局返回键。点按/回桌面/拉起 App 在第 8 轮加入（点击必经安全闸门）。
 */
class AccessibilityActuator(
    private val planner: SwipePlanner,
    /** 发前最终确认（第 4 轮守卫）；返回 false 即不滑（守卫已发出自动暂停）。 */
    private val gate: () -> Boolean = { true },
    /** 调试日志：每次滑动的起终点（占可用区域的百分比）与时长（2.8）。 */
    private val planLog: (String) -> Unit = {},
    /** 失败/降级原因（给界面与日志）。每次成功滑动后调用 [onOk]。 */
    private val onIssue: (String) -> Unit = {},
    private val onOk: () -> Unit = {},
) : Actuator {
    override suspend fun swipe(kind: SwipeKind): GestureResult? {
        val svc = SwipeAccessibilityService.instance ?: return fail("无障碍服务实例为空（服务未连接）")
        if (!gate()) return fail("发前确认未通过（守卫判定暂停或处于用户介入暂停期）")
        val area = ScreenAreaResolver.resolve(svc)
            ?: return fail("取不到手势可用区域：${ScreenAreaResolver.describe(svc)}")
        val plan = planner.plan(kind, area)
            ?: return fail("无法生成 $kind 手势路径：区域 ${area.width.toInt()}x${area.height.toInt()} 横屏=${area.isLandscape} 禁区=${OverlayZones.zones().size}个")
        planLog(describe(kind, plan, area))
        val d = svc.gestureDispatcher
        var r = d.dispatch(plan)
        if (r == GestureResult.REJECTED) {
            // 部分系统拒绝"续接描边"：改用单段手势重试一次（变速退化为匀速，但仍是同一条路径与时长）
            onIssue("分段手势被系统拒绝（${d.lastRejectDetail}），改用单段手势重试")
            r = d.dispatch(plan, singleStroke = true)
            if (r == GestureResult.REJECTED) onIssue("单段手势也被系统拒绝（${d.lastRejectDetail}）")
        }
        when (r) {
            GestureResult.COMPLETED -> onOk()
            GestureResult.BUSY -> onIssue("上一个手势还没结束（BUSY）")
            else -> Unit
        }
        return r
    }

    override suspend fun back(): Boolean {
        val svc = SwipeAccessibilityService.instance ?: run { onIssue("无障碍服务实例为空（服务未连接）"); return false }
        if (!gate()) { onIssue("发前确认未通过（守卫判定暂停或处于用户介入暂停期）"); return false }
        val ok = svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        if (!ok) onIssue("返回键被系统拒绝")
        return ok
    }

    private fun fail(msg: String): GestureResult? { onIssue(msg); return null }

    private fun describe(kind: SwipeKind, plan: SwipePlan, area: ScreenArea): String {
        fun px(p: Pt) = "(%.1f%%,%.1f%%)".format(java.util.Locale.ROOT, (p.x - area.left) / area.width * 100, (p.y - area.top) / area.height * 100)
        return "plan $kind start=${px(plan.start)} end=${px(plan.end)} dur=${plan.totalDurationMs}ms segs=${plan.segments.size}"
    }
}
