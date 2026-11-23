package com.pddhelper.autoswipe.guard

import com.pddhelper.autoswipe.state.AutoPauseReason

/** 守卫配置。拼多多包名做成可配置项（2.3）；无障碍 XML 里的包名过滤仍是静态的，改包名要同步改 XML。 */
data class GuardConfig(
    val targetPackage: String = "com.xunmeng.pinduoduo",
    /** 用户介入后的自动暂停时长（秒，2.4：8～15 s，可配置）。 */
    val interventionHoldS: com.pddhelper.autoswipe.engine.gesture.DoubleRange =
        com.pddhelper.autoswipe.engine.gesture.DoubleRange(8.0, 15.0),
    val tickMs: Long = 800,
    /** 条件须连续满足这么多次检查才自动恢复（防抖；2 次 ≈ 1.6 s，满足"3 秒内恢复"）。 */
    val resumeStableTicks: Int = 2,
    /** 自己的手势结束后这段时间内的触摸事件视为自己造成的。 */
    val selfTouchGraceMs: Long = 600,
    /** 自己的手势结束后这段时间内的滚动事件视为自己造成的（翻页动画与内容刷新）。 */
    val selfScrollGraceMs: Long = 2000,
    val pageRules: PageRules = PageRules(),
)

/** 一次环境采样。字段为 null 表示"取不到"，一律按不确定处理（暂停）。 */
data class GuardSnapshot(
    val screenOn: Boolean,
    val locked: Boolean,
    val landscape: Boolean,
    /** 已双重确认的前台包名（事件包名与活动窗口根节点一致才给出）；不一致或取不到为 null。 */
    val foregroundPackage: String?,
    /** 仅在前台是目标 App 且竖屏时才会采样页面。 */
    val page: PageClassification?,
    /** 宽松模式（用户设置）：页面类型“未识别”时不暂停。 */
    val lenientUnknown: Boolean = false,
)

sealed interface GuardVerdict {
    data object Ok : GuardVerdict
    data class Pause(val reason: AutoPauseReason) : GuardVerdict
}

/** 纯函数：快照 → 裁决。优先级：灭屏锁屏 > 离开 App > 横屏 > 页面类型。 */
object GuardEvaluator {
    fun evaluate(s: GuardSnapshot, config: GuardConfig): GuardVerdict = when {
        !s.screenOn || s.locked -> GuardVerdict.Pause(AutoPauseReason.SCREEN_OFF)
        s.foregroundPackage != config.targetPackage -> GuardVerdict.Pause(AutoPauseReason.LEFT_APP)
        s.landscape -> GuardVerdict.Pause(AutoPauseReason.LANDSCAPE)
        else -> {
            val kind = s.page?.kind ?: PageKind.UNKNOWN
            // 宽松模式只放过“认不出来”（UNKNOWN）；明确识别为支付/弹窗/搜索/商品/直播的仍然暂停
            if (kind == PageKind.UNKNOWN && s.lenientUnknown) GuardVerdict.Ok
            else kind.pauseReason?.let { GuardVerdict.Pause(it) } ?: GuardVerdict.Ok
        }
    }

    /** 需要"提醒"（震动）的原因：页面类，而非离开/灭屏这类用户自己造成的。 */
    fun needsAlert(reason: AutoPauseReason): Boolean = when (reason) {
        AutoPauseReason.NOT_VIDEO_PAGE, AutoPauseReason.LIVE_ROOM, AutoPauseReason.PRODUCT_PAGE,
        AutoPauseReason.SEARCH_PAGE, AutoPauseReason.PAYMENT_PAGE, AutoPauseReason.DIALOG -> true
        else -> false
    }
}

/** 用户介入事件的过滤：自己发手势期间及刚结束后产生的触摸/滚动事件不算用户操作。 */
object InterventionFilter {
    enum class EventKind { TOUCH_START, SCROLL }

    /** @param sinceSelfGestureMs 距自己上一个手势结束的毫秒数；从未发过手势为 null。 */
    fun isUserEvent(kind: EventKind, selfGestureBusy: Boolean, sinceSelfGestureMs: Long?, config: GuardConfig): Boolean {
        if (selfGestureBusy) return false
        val grace = when (kind) {
            EventKind.TOUCH_START -> config.selfTouchGraceMs
            EventKind.SCROLL -> config.selfScrollGraceMs
        }
        return sinceSelfGestureMs == null || sinceSelfGestureMs > grace
    }
}
