package com.pddhelper.autoswipe.data

/**
 * 首次启动的使用说明与风险提示（交接书 0.3）。文案改动实质内容时递增 [VERSION]，用户需重新确认。
 * 未确认时不能开始运行：界面显示确认页，并且 [StartGate] 在所有"开始"入口（主界面、悬浮窗、通知）统一拦截。
 */
object Disclaimer {
    const val VERSION = 2

    const val RISK_TITLE = "风险提示"
    const val RISK_TEXT =
        "随机化只让动作看起来更自然，并不能保证平台识别不出自动化。" +
            "如果用于刷“看视频得奖励”一类活动，可能出现奖励作废、提现被拒、账号受限等后果，并且违反平台用户协议。" +
            "本应用定位为“解放双手的辅助浏览工具”，使用后果由使用者自行承担。"

    val USAGE_STEPS = listOf(
        "开启三项权限：无障碍服务（执行滑动、判断前台页面）、悬浮窗（控制面板）、通知（常驻通知）。侧载安装的应用在 Android 13+ 需先“允许受限设置”，主界面有图文引导。",
        "按“后台保活引导”设置自启动、电池不优化、最近任务锁定，降低被系统清理的概率。",
        "回到本应用点“开始”，再切换到任意视频 App（拼多多、抖音、快手、B 站、小红书、视频号等）的视频页即可。回到桌面或本应用、灭屏、横屏，或你自己用手触摸屏幕时，都会自动暂停，条件恢复后自动继续。拼多多另有页面识别（直播/商品/搜索等），其他 App 不做页面识别。",
        "随时可在悬浮球、通知栏或主界面暂停/停止。手动暂停只能由你恢复。",
    )

    val PRIVACY_POINTS = listOf(
        "本应用没有联网权限，所有数据只保存在本机。",
        "无障碍服务会收到各 App 的窗口/滚动/触摸事件通知，但只用来判断当前前台是哪个 App，不读取、不记录、不上传任何 App 页面里的文字或个人数据；只有拼多多会用本地规则判断页面类型。",
        "不会点击任何按钮（包括领奖、提现、签到等），只执行上滑/下滑手势。",
    )
}

/** 开始运行前的统一拦截（纯逻辑）。不确定（没确认或版本过旧）就不让开始。 */
object StartGate {
    fun isAccepted(acceptedVersion: Int): Boolean = acceptedVersion >= Disclaimer.VERSION

    /** @return null = 放行；否则为不能开始的原因（直接展示给用户）。 */
    fun blockReason(settings: AppSettings): String? =
        if (isAccepted(settings.acceptedDisclaimerVersion)) null else "请先阅读并确认“使用说明与风险提示”（在主界面首页）。"
}
