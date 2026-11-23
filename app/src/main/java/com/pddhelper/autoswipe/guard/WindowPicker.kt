package com.pddhelper.autoswipe.guard

/** 无障碍窗口的精简信息（纯数据）。type 取值同 AccessibilityWindowInfo：1=应用窗口，3=系统窗口，4=无障碍覆盖层…。 */
data class WinLite(val type: Int, val layer: Int, val pkg: String?, val active: Boolean = false)

/**
 * 在窗口列表里找"目标应用"的窗口（页面校准用）。
 * 不依赖"活动窗口"：部分系统（如 MIUI/HyperOS 的全面屏手势层、启动器动画）会让活动窗口停在桌面，
 * 而目标应用其实已在最上层显示。规则：只看应用窗口（type=1），按层级从上到下，第一个包名匹配的即是。
 */
object WindowPicker {
    const val TYPE_APPLICATION = 1

    /** @return 在 [windows] 中的下标；没有则 null。 */
    fun pickTarget(windows: List<WinLite>, targetPkg: String): Int? =
        windows.withIndex()
            .filter { it.value.type == TYPE_APPLICATION }
            .sortedByDescending { it.value.layer }
            .firstOrNull { it.value.pkg == targetPkg }
            ?.index

    /** 失败时给用户/开发者看的一句话：每个窗口的 类型:包名（层级）。包名不是个人数据。 */
    fun summary(windows: List<WinLite>): String =
        if (windows.isEmpty()) "（取不到窗口列表）"
        else windows.sortedByDescending { it.layer }.joinToString("；") {
            val t = when (it.type) { 1 -> "应用"; 2 -> "输入法"; 3 -> "系统"; 4 -> "覆盖层"; else -> "类型${it.type}" }
            "$t:${it.pkg ?: "?"}${if (it.active) "*" else ""}"
        }
}
