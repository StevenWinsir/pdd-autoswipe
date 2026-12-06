package com.pddhelper.autoswipe.automation.action

import com.pddhelper.autoswipe.automation.safety.ApprovedTap
import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.scheduler.SwipeActuator
import com.pddhelper.autoswipe.engine.scheduler.SwipeKind
import com.pddhelper.autoswipe.rules.SwipeDir

/**
 * 通用执行器（第 7 轮由 `SwipeActuator` 泛化而来）。所有手势仍走 `GestureDispatcher` 这一个互斥出口。
 *
 * 第 8 轮：点按只接受 [ApprovedTap]——它只能由安全闸门 `ClickSafety` 签发，因此不存在绕过闸门的点击路径。
 */
interface Actuator : SwipeActuator {
    /** 全局返回键。@return false = 没能执行（无服务、守卫不允许、系统拒绝）。 */
    suspend fun back(): Boolean

    /** 全局回桌面键。 */
    suspend fun home(): Boolean = false

    /**
     * 点按：先对节点执行 `ACTION_CLICK`（节点仍是同一个控件时），失败或节点已失效时在中心区域发 60～120 ms 的点按手势。
     * @return false = 没能点（无服务、守卫不允许、两种方式都失败）。
     */
    suspend fun tap(t: ApprovedTap): Boolean = false

    /** 以新任务方式拉起 [packages] 里第一个已安装的 App。 */
    suspend fun launch(packages: List<String>): Boolean = false

    /** 单次方向滑动（第 9 轮 `swipe` 动作，翻任务列表等）：沿 [dir] 滑过可用区域 [distancePct]% 的距离。 */
    suspend fun swipeDir(dir: SwipeDir, distancePct: Double): Boolean = false

    companion object {
        /** 只会滑动的执行器（测试与 v1 兼容）：其余一律"没能执行"。 */
        fun swipeOnly(swipe: SwipeActuator): Actuator = object : Actuator {
            override suspend fun swipe(kind: SwipeKind): GestureResult? = swipe.swipe(kind)
            override suspend fun back(): Boolean = false
        }
    }
}
