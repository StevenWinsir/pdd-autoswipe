package com.pddhelper.autoswipe.state

/** 异常原因（1.4：无障碍被断开、悬浮窗权限丢失等）。 */
enum class FaultReason(val label: String) {
    ACCESSIBILITY_DISCONNECTED("无障碍已断开"),
    OVERLAY_PERMISSION_LOST("悬浮窗权限已丢失"),
}

/** 自动暂停原因（由第 4 轮的守卫模块触发）。 */
enum class AutoPauseReason(val label: String) {
    LEFT_APP("已离开视频应用"),
    NOT_VIDEO_PAGE("当前不是视频页"),
    LIVE_ROOM("直播间"),
    PRODUCT_PAGE("商品页"),
    SEARCH_PAGE("搜索页"),
    PAYMENT_PAGE("支付页"),
    DIALOG("出现弹窗"),
    USER_TOUCH("用户手动操作"),
    SCREEN_OFF("屏幕已熄灭"),
    GESTURE_CANCELLED("手势被取消"),
    LANDSCAPE("横屏"),
    /** 调度器无法执行手势（无服务实例/取不到可用区域/生成失败/系统拒绝）：不确定就暂停。 */
    GESTURE_UNAVAILABLE("无法执行手势"),

    /** 第 8 轮：安全闸门拦截了一次点击（禁点词/系统界面/非目标 App）。不自动恢复，交给用户判断。 */
    SAFETY_BLOCKED("安全闸门已拦截点击"),

    /** 第 8 轮：10 秒内点击超过 8 次（规则可能写错导致连点）。不自动恢复。 */
    CLICK_RATE("点击过于频繁"),

    /** 第 9 轮：恢复阶梯 L4（同一任务 10 分钟内 3 次重启仍不行）且没有下一个任务可跑。不自动恢复。 */
    RULE_STALE("规则可能失效"),

    /** 第 13 轮：电池温度过高。守卫不恢复、不覆盖；只由设备保护在降温后自动恢复（或用户手动继续）。 */
    OVERHEAT("手机温度过高"),
    ;

    /** 只能由用户处理的暂停：守卫不会自动恢复，也不会用别的原因覆盖它。 */
    val sticky: Boolean get() = this == GESTURE_UNAVAILABLE || this == SAFETY_BLOCKED || this == CLICK_RATE || this == RULE_STALE || this == OVERHEAT

    /** 暂停时要把具体原因（失败原因/被拦截的文字）一起显示给用户。 */
    val showsDetail: Boolean get() = sticky
}

/**
 * 全局运行状态（1.4）：空闲 → 运行中 ⇄ 暂停（自动/手动） → 休息中 → 已停止，另加异常。
 * 自动暂停与手动暂停是两个不同的状态，不可混用。
 */
sealed interface RunState {
    /** 用于文案和单元测试按"种类"枚举。 */
    val kind: Kind

    enum class Kind { IDLE, RUNNING, AUTO_PAUSED, MANUAL_PAUSED, RESTING, STOPPED, ERROR }

    /** 服务就绪，未开始。 */
    data object Idle : RunState { override val kind = Kind.IDLE }

    /** 调度器正常循环。 */
    data object Running : RunState { override val kind = Kind.RUNNING }

    /** 守卫触发的暂停，条件恢复后可自动回到运行中。 */
    data class AutoPaused(val reason: AutoPauseReason) : RunState {
        override val kind = Kind.AUTO_PAUSED
    }

    /** 用户点了暂停，只能由用户恢复。 */
    data object ManualPaused : RunState { override val kind = Kind.MANUAL_PAUSED }

    /** 会话节奏触发的休息，倒计时结束后回到运行中。 */
    data object Resting : RunState { override val kind = Kind.RESTING }

    /** 用户停止或到达定时/总上限。 */
    data object Stopped : RunState { override val kind = Kind.STOPPED }

    /** 无障碍断开、悬浮窗权限丢失等，需要用户修复。 */
    data class Error(val reason: FaultReason) : RunState { override val kind = Kind.ERROR }
}

/** 界面展示用的状态文案。 */
fun RunState.displayText(): String = when (this) {
    RunState.Idle -> "空闲：服务就绪"
    RunState.Running -> "运行中"
    is RunState.AutoPaused -> "自动暂停：${reason.label}"
    RunState.ManualPaused -> "手动暂停"
    RunState.Resting -> "休息中"
    RunState.Stopped -> "已停止"
    is RunState.Error -> "异常：${reason.label}"
}
