package com.pddhelper.autoswipe.automation.recovery

import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.rules.Rule

/**
 * 进度看门狗 + 恢复阶梯（交接书 2.5 / 2.7）。
 *
 * 第 7 轮是空实现（[NONE]）：前台不对、认不出场景时引擎只空转等待下一轮，暂停仍完全由全局守卫负责
 * （离开视频 App、页面类型、灭屏、用户触摸），与 v1 行为一致。第 9 轮实现 L0～L4 与无效循环检测。
 */
interface Recovery {
    /** 前台不是任何规则的目标 App（2.2 第 3 步）。 */
    suspend fun onForeignForeground(snapshot: ScreenSnapshot) {}

    /** 认不出场景（2.2 第 5 步）。 */
    suspend fun onUnknownScene(snapshot: ScreenSnapshot, rule: Rule) {}

    /** 场景动作执行完毕：喂看门狗（场景 id + 快照指纹，2.2 第 7 步）。 */
    fun onProgress(snapshot: ScreenSnapshot, rule: Rule, sceneId: String) {}

    companion object {
        val NONE: Recovery = object : Recovery {}
    }
}
