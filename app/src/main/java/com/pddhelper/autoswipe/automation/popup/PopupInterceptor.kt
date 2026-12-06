package com.pddhelper.autoswipe.automation.popup

import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.rules.Rule

/**
 * 弹窗拦截（交接书 2.6）：每一轮在场景识别**之前**检查弹窗，命中即处理并结束本轮。
 * 第 7 轮是空实现（[NONE]）；第 8 轮实现三层：App 专属弹窗 → 全局弹窗库 → "×"启发式。
 */
fun interface PopupInterceptor {
    /** @return true = 处理了一个弹窗，本轮结束。 */
    suspend fun intercept(snapshot: ScreenSnapshot, rule: Rule): Boolean

    companion object {
        val NONE = PopupInterceptor { _, _ -> false }
    }
}
