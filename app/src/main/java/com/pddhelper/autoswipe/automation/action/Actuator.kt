package com.pddhelper.autoswipe.automation.action

import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.scheduler.SwipeActuator
import com.pddhelper.autoswipe.engine.scheduler.SwipeKind

/**
 * 通用执行器（第 7 轮由 `SwipeActuator` 泛化而来）。所有手势仍走 `GestureDispatcher` 这一个互斥出口。
 *
 * 本轮只实现滑动与返回；点按（节点/坐标）、回桌面、拉起 App 在第 8 轮加入，且所有点击必经安全闸门。
 */
interface Actuator : SwipeActuator {
    /** 全局返回键。@return false = 没能执行（无服务、守卫不允许、系统拒绝）。 */
    suspend fun back(): Boolean

    companion object {
        /** 只会滑动的执行器（测试与 v1 兼容）：返回键一律"没能执行"。 */
        fun swipeOnly(swipe: SwipeActuator): Actuator = object : Actuator {
            override suspend fun swipe(kind: SwipeKind): GestureResult? = swipe.swipe(kind)
            override suspend fun back(): Boolean = false
        }
    }
}
