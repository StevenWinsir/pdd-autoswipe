package com.pddhelper.autoswipe.compat

/** 手机品牌（2.6 厂商保活引导表）。 */
enum class Vendor(val displayName: String) {
    XIAOMI("小米 / 红米 / POCO"),
    HUAWEI("华为 / 荣耀"),
    OPPO("OPPO / 一加 / realme"),
    VIVO("vivo / iQOO"),
    SAMSUNG("三星"),
    OTHER("其他品牌"),
}

/** 引导步骤的类别：决定退回到哪个通用设置页。 */
enum class StepKind { AUTOSTART, BATTERY, LOCK_TASK }

/** 某品牌设置页的 Activity 组件；不同系统版本里名字不同，所以每步给出多个候选，按序尝试。 */
data class TargetComponent(val pkg: String, val cls: String)

data class GuideStep(
    val kind: StepKind,
    val title: String,
    /** 手动路径说明：直达失败或无法直达时，用户照此操作。 */
    val path: String,
    /** 直达候选；为空表示该步只能手动（如"在最近任务里锁定"）。 */
    val targets: List<TargetComponent> = emptyList(),
)

data class VendorGuide(val vendor: Vendor, val steps: List<GuideStep>)

/** 纯逻辑：按 Build.MANUFACTURER / Build.BRAND 识别品牌。识别不了一律归为 [Vendor.OTHER]（通用引导）。 */
object VendorDetector {
    fun detect(manufacturer: String?, brand: String?): Vendor {
        val s = listOfNotNull(manufacturer, brand).joinToString(" ").lowercase()
        return when {
            listOf("xiaomi", "redmi", "poco").any { it in s } -> Vendor.XIAOMI
            listOf("huawei", "honor").any { it in s } -> Vendor.HUAWEI
            listOf("oppo", "oneplus", "realme").any { it in s } -> Vendor.OPPO
            listOf("vivo", "iqoo").any { it in s } -> Vendor.VIVO
            "samsung" in s -> Vendor.SAMSUNG
            else -> Vendor.OTHER
        }
    }
}

/**
 * 厂商 → 设置路径引导表。
 * 组件名来自各系统常见的安全中心/手机管家页面，**未在本项目真机上逐一验证**：
 * 系统会拒绝或找不到时，由 [VendorNavigator] 按"候选 → 通用电池优化页 → 应用详情页"逐级退回，
 * 并始终显示文字路径，保证用户总有路可走。
 */
object VendorGuides {
    private const val LOCK_PATH_GENERIC = "打开“最近任务”（多任务）界面，找到本应用的卡片，按系统提示锁定（常见做法：长按卡片或点卡片上的锁形图标 / 下拉卡片）。"

    private fun lock(path: String = LOCK_PATH_GENERIC) =
        GuideStep(StepKind.LOCK_TASK, "在最近任务里锁定本应用", path)

    fun forVendor(v: Vendor): VendorGuide = VendorGuide(
        v,
        when (v) {
            Vendor.XIAOMI -> listOf(
                GuideStep(
                    StepKind.AUTOSTART, "开启自启动",
                    "手机管家/安全中心 → 应用管理 → 权限 → 自启动 → 打开本应用。",
                    listOf(TargetComponent("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
                ),
                GuideStep(
                    StepKind.BATTERY, "电池：无限制",
                    "设置 → 应用设置 → 应用管理 → 拼多多上滑助手 → 省电策略 → 选“无限制”。",
                    listOf(TargetComponent("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")),
                ),
                lock("打开“最近任务”，按住本应用卡片（或下拉卡片），点锁形图标锁定。"),
            )
            Vendor.HUAWEI -> listOf(
                GuideStep(
                    StepKind.AUTOSTART, "允许自启动与后台活动",
                    "手机管家 → 应用启动管理 → 找到本应用 → 关闭“自动管理”，打开“自启动”“关联启动”“后台活动”。",
                    listOf(
                        TargetComponent("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                        TargetComponent("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
                    ),
                ),
                GuideStep(
                    StepKind.BATTERY, "电池：不受限制",
                    "设置 → 电池 → 应用启动管理，或 设置 → 应用和服务 → 应用启动管理（手动管理）。",
                    listOf(TargetComponent("com.huawei.systemmanager", "com.huawei.systemmanager.power.ui.HwPowerManagerActivity")),
                ),
                lock("打开“最近任务”，下拉本应用卡片即可锁定（卡片上会出现锁图标）。"),
            )
            Vendor.OPPO -> listOf(
                GuideStep(
                    StepKind.AUTOSTART, "开启自启动",
                    "设置 → 应用管理 → 自启动管理（或 手机管家 → 权限隐私 → 自启动管理）→ 打开本应用。",
                    listOf(
                        TargetComponent("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                        TargetComponent("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
                        TargetComponent("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
                    ),
                ),
                GuideStep(
                    StepKind.BATTERY, "电池：允许后台运行",
                    "设置 → 电池 → 更多电池设置 → 优化电池使用 → 本应用选“不优化”；并在应用详情里打开“允许后台行为”。",
                    listOf(TargetComponent("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity")),
                ),
                lock("打开“最近任务”，下拉本应用卡片（或点卡片右上角“⋮”）选择锁定。"),
            )
            Vendor.VIVO -> listOf(
                GuideStep(
                    StepKind.AUTOSTART, "开启自启动与后台高耗电",
                    "i管家 → 应用管理 → 权限管理 → 自启动 → 打开本应用；再到 电池 → 后台高耗电 → 允许本应用。",
                    listOf(
                        TargetComponent("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                        TargetComponent("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                    ),
                ),
                GuideStep(
                    StepKind.BATTERY, "电池：允许后台高耗电",
                    "设置 → 电池 → 后台耗电管理 → 本应用选“允许后台高耗电”。",
                    listOf(TargetComponent("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")),
                ),
                lock("打开“最近任务”，下拉本应用卡片（或长按）选择锁定。"),
            )
            Vendor.SAMSUNG -> listOf(
                GuideStep(
                    StepKind.AUTOSTART, "不让系统自动休眠本应用",
                    "设置 → 电池 → 后台使用限制 → 不受监控的应用 → 添加本应用；并关闭“未使用的应用自动休眠”。",
                    listOf(TargetComponent("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")),
                ),
                GuideStep(
                    StepKind.BATTERY, "电池：不优化",
                    "设置 → 应用程序 → 本应用 → 电池 → 选“不受限制”。",
                ),
                lock("打开“最近任务”，点本应用图标 → “保持打开状态”。"),
            )
            Vendor.OTHER -> listOf(
                GuideStep(StepKind.AUTOSTART, "允许自启动 / 后台运行", "在系统设置或手机管家里找到“自启动”“后台运行”“应用启动管理”，允许本应用。"),
                GuideStep(StepKind.BATTERY, "电池：不优化", "设置 → 电池 → 电池优化（或应用启动管理）→ 本应用选“不优化 / 无限制”。"),
                lock(),
            )
        },
    )

    val all: List<VendorGuide> get() = Vendor.entries.map(::forVendor)
}
