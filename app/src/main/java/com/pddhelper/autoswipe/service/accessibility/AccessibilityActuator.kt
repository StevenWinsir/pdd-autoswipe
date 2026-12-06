package com.pddhelper.autoswipe.service.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.pddhelper.autoswipe.automation.action.Actuator
import com.pddhelper.autoswipe.automation.safety.ApprovedTap
import com.pddhelper.autoswipe.engine.gesture.TapPlanner
import com.pddhelper.autoswipe.engine.gesture.DirectionalSwipe
import com.pddhelper.autoswipe.rules.SwipeDir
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
 * 返回/回桌面：同样先过守卫的发前确认，再发全局键。
 *
 * 点按（第 8 轮，只接受安全闸门签发的 [ApprovedTap]）：
 * 1. 按 窗口 id + 节点路径 找回实时节点，核对类名与边界仍是同一个控件，执行 `ACTION_CLICK`；
 * 2. 返回 false、节点已失效或已变化时，在控件中心区域随机取点（避开悬浮窗禁区），
 *    经 `GestureDispatcher` 发 60～120 ms 的点按手势（与上滑共用同一个互斥出口）。
 * 拉起 App：从无障碍服务上下文以新任务方式启动规则里的包（`<queries>` 已声明启动器意图）。
 */
class AccessibilityActuator(
    private val planner: SwipePlanner,
    /** 点按手势的取点与时长（第 8 轮）。 */
    private val tapPlanner: TapPlanner,
    /** 发前最终确认（第 4 轮守卫）；返回 false 即不滑（守卫已发出自动暂停）。 */
    private val gate: () -> Boolean = { true },
    /** 调试日志：每次滑动的起终点（占可用区域的百分比）与时长（2.8）。 */
    private val planLog: (String) -> Unit = {},
    /** 失败/降级原因（给界面与日志）。每次成功滑动后调用 [onOk]。 */
    private val onIssue: (String) -> Unit = {},
    private val onOk: () -> Unit = {},
    /** false = 跳过节点点击，直接用手势点按（点击测试页验证兜底路径用）。 */
    private val nodeClick: Boolean = true,
    /** 单次方向滑动（第 9 轮 `swipe` 动作）；null = 不支持。 */
    private val directional: DirectionalSwipe? = null,
) : Actuator {
    override suspend fun swipeDir(dir: SwipeDir, distancePct: Double): Boolean {
        val gen = directional ?: run { onIssue("本执行器不支持方向滑动"); return false }
        val svc = SwipeAccessibilityService.instance ?: run { onIssue("无障碍服务实例为空（服务未连接）"); return false }
        if (!gate()) { onIssue("发前确认未通过（守卫判定暂停或处于用户介入暂停期）"); return false }
        val area = ScreenAreaResolver.resolve(svc) ?: run { onIssue("取不到手势可用区域：${ScreenAreaResolver.describe(svc)}"); return false }
        val plan = gen.plan(dir, distancePct, area, OverlayZones.zones()) ?: run { onIssue("无法生成 $dir 滑动路径"); return false }
        planLog(describe(SwipeKind.NEXT, plan, area).replaceFirst("NEXT", "DIR_$dir"))
        val r = svc.gestureDispatcher.dispatch(plan, singleStroke = true)
        if (r == GestureResult.COMPLETED) { onOk(); return true }
        onIssue("方向滑动未完成（$r）")
        return false
    }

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

    override suspend fun home(): Boolean {
        val svc = SwipeAccessibilityService.instance ?: run { onIssue("无障碍服务实例为空（服务未连接）"); return false }
        if (!gate()) { onIssue("发前确认未通过（守卫判定暂停或处于用户介入暂停期）"); return false }
        val ok = svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        if (!ok) onIssue("回桌面键被系统拒绝")
        return ok
    }

    override suspend fun launch(packages: List<String>): Boolean {
        val svc = SwipeAccessibilityService.instance ?: run { onIssue("无障碍服务实例为空（服务未连接）"); return false }
        for (pkg in packages) {
            val intent = svc.packageManager.getLaunchIntentForPackage(pkg) ?: continue
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            return try {
                svc.startActivity(intent)
                true
            } catch (e: RuntimeException) {
                onIssue("拉起 $pkg 失败：${e.javaClass.simpleName}（可能被系统的后台启动限制拦截）")
                false
            }
        }
        onIssue("找不到可拉起的应用：$packages（未安装？）")
        return false
    }

    override suspend fun tap(t: ApprovedTap): Boolean {
        val svc = SwipeAccessibilityService.instance ?: run { onIssue("无障碍服务实例为空（服务未连接）"); return false }
        if (!gate()) { onIssue("发前确认未通过（守卫判定暂停或处于用户介入暂停期）"); return false }
        if (nodeClick && t.nodePath != null && clickNode(svc, t)) { onOk(); return true }
        val a = t.area
        val plan = tapPlanner.plan(a.left.toFloat(), a.top.toFloat(), a.right.toFloat(), a.bottom.toFloat(), OverlayZones.zones())
            ?: run { onIssue("点按位置被悬浮窗挡住：${t.label}"); return false }
        planLog("tap gesture at=(${plan.at.x.toInt()},${plan.at.y.toInt()}) dur=${plan.durationMs}ms ${t.label}")
        val r = svc.gestureDispatcher.dispatch(plan.toSwipePlan(), singleStroke = true)
        when (r) {
            GestureResult.COMPLETED -> { onOk(); return true }
            GestureResult.BUSY -> onIssue("上一个手势还没结束（BUSY）")
            GestureResult.REJECTED -> onIssue("点按手势被系统拒绝（${svc.gestureDispatcher.lastRejectDetail}）")
            GestureResult.CANCELLED -> onIssue("点按手势被取消")
        }
        return false
    }

    /** 找回实时节点并点击；节点不在了、不是同一个控件、或系统返回 false 都算失败（交给手势兜底）。 */
    private fun clickNode(svc: AccessibilityService, t: ApprovedTap): Boolean {
        val node = findLive(svc, t.windowId, t.nodePath ?: return false) ?: return false
        try {
            val b = Rect().also { node.getBoundsInScreen(it) }
            val nb = t.nodeBounds
            val same = node.className?.toString() == t.nodeClass && nb != null &&
                b.left == nb.left && b.top == nb.top && b.right == nb.right && b.bottom == nb.bottom
            if (!same) { planLog("tap node changed, fallback to gesture: ${t.label}"); return false }
            // 唯一一处 ACTION_CLICK：只对安全闸门签发的 ApprovedTap 执行（单测会扫描源码确认）
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            planLog("tap node ${t.label} -> $ok")
            return ok
        } catch (e: RuntimeException) {
            return false
        } finally {
            NodeCapture.recycleCompat(node)
        }
    }

    /** 按窗口 id 与下标路径（如 `0/3/1`，根为 `0`）找回节点；窗口 id 为 -1 = 活动窗口。 */
    private fun findLive(svc: AccessibilityService, windowId: Int, path: String): AccessibilityNodeInfo? {
        val root: AccessibilityNodeInfo = try {
            if (windowId == -1) svc.rootInActiveWindow
            else svc.windows.orEmpty().firstOrNull { it.id == windowId }?.root
        } catch (_: RuntimeException) { null } ?: return null
        var cur: AccessibilityNodeInfo = root
        for (seg in path.split('/').drop(1)) {
            val i = seg.toIntOrNull()
            val next = try { if (i != null && i < cur.childCount) cur.getChild(i) else null } catch (_: RuntimeException) { null }
            NodeCapture.recycleCompat(cur)
            cur = next ?: return null
        }
        return cur
    }

    private fun fail(msg: String): GestureResult? { onIssue(msg); return null }

    private fun describe(kind: SwipeKind, plan: SwipePlan, area: ScreenArea): String {
        fun px(p: Pt) = "(%.1f%%,%.1f%%)".format(java.util.Locale.ROOT, (p.x - area.left) / area.width * 100, (p.y - area.top) / area.height * 100)
        return "plan $kind start=${px(plan.start)} end=${px(plan.end)} dur=${plan.totalDurationMs}ms segs=${plan.segments.size}"
    }
}
