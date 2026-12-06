package com.pddhelper.autoswipe.guard

import com.pddhelper.autoswipe.state.AutoPauseReason

/**
 * 守卫配置。v1.1：支持任意视频 App——前台只要不是“非视频界面”（本应用、桌面/启动器、系统界面）就视为可上滑；
 * 页面类型识别（视频页/直播间等）只对拼多多（[targetPackage]）有意义，其他 App 一律不做页面识别。
 */
data class GuardConfig(
    /** 页面识别、校准、滚动介入推断所针对的 App（拼多多）。 */
    val targetPackage: String = "com.xunmeng.pinduoduo",
    /** 这些包在前台时不算“视频 App”：本应用、系统界面、常见桌面。设备上的默认桌面由环境另行解析（见 GuardSnapshot.foregroundIsHome）。 */
    val excludedPackages: Set<String> = DEFAULT_EXCLUDED,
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
) {
    companion object {
        val DEFAULT_EXCLUDED: Set<String> = setOf(
            "com.pddhelper.autoswipe", "com.android.systemui", "android",
            "com.miui.home", "com.mi.android.globallauncher", "com.android.launcher", "com.android.launcher3",
            "com.google.android.apps.nexuslauncher", "com.huawei.android.launcher", "com.hihonor.android.launcher",
            "com.oppo.launcher", "com.android.launcher2", "com.vivo.launcher", "com.bbk.launcher2",
            "com.sec.android.app.launcher", "com.realme.launcher", "net.oneplus.launcher", "com.oneplus.launcher",
        )
    }
}

/** 一次环境采样。字段为 null 表示"取不到"，一律按不确定处理（暂停）。 */
data class GuardSnapshot(
    val screenOn: Boolean,
    val locked: Boolean,
    val landscape: Boolean,
    /** 已双重确认的前台包名（事件包名与活动窗口根节点一致才给出）；不一致或取不到为 null。 */
    val foregroundPackage: String?,
    /** 仅在前台是目标 App 且竖屏时才会采样页面。 */
    val page: PageClassification?,
    /** “忽略页面类型”（用户设置）：不论视频页/直播间/商品/搜索/支付/弹窗/未识别，一律不因页面类型暂停。 */
    val ignorePageType: Boolean = false,
    /** 前台是设备默认桌面（由环境通过 PackageManager 解析）。 */
    val foregroundIsHome: Boolean = false,
    /** 第 9 轮：前台 App 的规则声明了允许横屏的场景（激励广告常横屏播放）；横屏不暂停，交给场景识别。 */
    val landscapeAllowed: Boolean = false,
)

sealed interface GuardVerdict {
    data object Ok : GuardVerdict
    data class Pause(val reason: AutoPauseReason) : GuardVerdict
}

/**
 * 纯函数：快照 → 裁决。优先级：灭屏锁屏 > 离开 App > 横屏 > 页面类型。
 * "离开 App"只指回到桌面/本应用/系统界面（用户主动离开）；跳到别的 App（广告跳转、应用商店）不在这里暂停，
 * 由规则引擎的恢复阶梯处理（第 9 轮）。横屏在前台规则声明了 allowLandscape 时不暂停。
 */
object GuardEvaluator {
    fun evaluate(s: GuardSnapshot, config: GuardConfig): GuardVerdict = when {
        !s.screenOn || s.locked -> GuardVerdict.Pause(AutoPauseReason.SCREEN_OFF)
        !isVideoApp(s, config) -> GuardVerdict.Pause(AutoPauseReason.LEFT_APP)
        s.landscape && !s.landscapeAllowed -> GuardVerdict.Pause(AutoPauseReason.LANDSCAPE)
        else -> {
            // 用户选择“忽略页面类型”：页面类型完全不参与判断（前台是视频 App、竖屏、亮屏仍然是前提）
            // 非拼多多的 App 没有页面识别规则，同样不做页面判断。
            if (s.ignorePageType || s.foregroundPackage != config.targetPackage) GuardVerdict.Ok
            else {
                val kind = s.page?.kind ?: PageKind.UNKNOWN
                kind.pauseReason?.let { GuardVerdict.Pause(it) } ?: GuardVerdict.Ok
            }
        }
    }

    /** 前台是否算“视频 App”：取不到包名、本应用、系统界面、桌面都不算（不确定即暂停）。 */
    fun isVideoApp(s: GuardSnapshot, config: GuardConfig): Boolean = isVideoApp(s.foregroundPackage, s.foregroundIsHome, config)

    /** 同上，供规则引擎判断通配规则（`*`）是否适用。 */
    fun isVideoApp(pkg: String?, isHome: Boolean, config: GuardConfig): Boolean =
        pkg != null && !isHome && pkg !in config.excludedPackages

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
