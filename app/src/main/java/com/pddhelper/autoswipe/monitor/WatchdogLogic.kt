package com.pddhelper.autoswipe.monitor

/** 要提醒用户的故障类型。 */
enum class FaultAlert(val title: String, val text: String) {
    ACCESSIBILITY_OFF(
        "无障碍服务已断开",
        "自动上滑已中断（可能被系统清理或被关闭）。点此打开无障碍设置重新开启；开启后不会自动继续，请回到 App 手动点“开始”。",
    ),
    RUN_INTERRUPTED(
        "上次运行被系统中断",
        "应用进程被系统终止，自动上滑已停止，不会自动恢复。请回到 App 确认后手动点“开始”，并按“后台保活引导”调整设置。",
    ),
    RECONNECTED(
        "无障碍服务已重新连接",
        "之前的运行已中断，并且不会自动继续。请回到 App 确认后手动点“开始”。",
    ),
}

/**
 * 看门狗判定（纯逻辑）。闹钟每隔十几秒唤醒一次，哪怕进程被杀过也能判断"该不该提醒"。
 *
 * @param expectActive 持久化标记：用户开始运行后、正常停止前为 true（进程被杀也还在）。
 * @param accessibilityEnabledInSettings 系统设置里本服务是否仍在已开启列表中。
 * @param serviceConnected 本进程里无障碍服务实例是否已连接。
 * @param runActive 本进程里是否正有一次运行在进行（运行中/暂停/休息）。
 */
object WatchdogLogic {
    fun evaluate(
        expectActive: Boolean,
        accessibilityEnabledInSettings: Boolean,
        serviceConnected: Boolean,
        runActive: Boolean,
    ): FaultAlert? {
        if (!expectActive) return null
        if (runActive && serviceConnected) return null // 健康
        if (!accessibilityEnabledInSettings) return FaultAlert.ACCESSIBILITY_OFF
        // 服务在设置里是开启的：已连接却没有任何运行 = 运行已丢失（进程被杀后重启）
        if (serviceConnected && !runActive) return FaultAlert.RUN_INTERRUPTED
        return null // 开启但尚未连接：系统正在重新绑定，等待 onServiceConnected
    }

    /** 同一种提醒在一个故障周期内只发一次，避免每个闹钟周期都弹。 */
    fun shouldPost(alert: FaultAlert?, lastPosted: FaultAlert?): Boolean = alert != null && alert != lastPosted

    const val INTERVAL_MS = 15_000L
}
