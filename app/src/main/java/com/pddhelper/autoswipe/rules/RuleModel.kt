package com.pddhelper.autoswipe.rules

import com.pddhelper.autoswipe.automation.perception.CaptureLimits

/**
 * 规则文件数据模型（Rule Schema v1，交接书 2.4）。一个 App 一份规则；引擎本身不认识任何具体 App。
 *
 * 第 7 轮只实现：动作 `swipeFeed` / `wait` / `back`；条件 `all` / `any` / `not` / `exists` / `activity`
 * （外加内置规则用的 `setting`）；选择器的文字/id/描述/类名/布尔标记与 `preset: learned:<名称>`。
 * 其余字段解析时报"暂不支持（第 N 轮）"，不会被静默忽略。
 */
data class Rule(
    val schema: Int,
    val id: String,
    val name: String,
    val version: String,
    /** 目标包名；`*` 表示"任意视频 App"（本应用、桌面、系统界面除外，由守卫判定）。 */
    val packages: List<String>,
    val appVersionHint: String? = null,
    val defaults: RuleDefaults = RuleDefaults(),
    val tasks: List<RuleTask>,
    val scenes: List<Scene>,
    val recovery: RecoveryConfig = RecoveryConfig(),
) {
    val isWildcard: Boolean get() = WILDCARD in packages

    /** 第 7 轮没有编排：第一个任务即默认任务。 */
    val defaultTask: RuleTask get() = tasks.first()

    fun scene(id: String): Scene? = scenes.firstOrNull { it.id == id }

    /** 任务的场景列表（按任务里的顺序；同优先级时先写的先得）。 */
    fun scenesOf(task: RuleTask): List<Scene> = task.scenes.mapNotNull(::scene)

    companion object {
        const val SCHEMA = 1
        const val WILDCARD = "*"
    }
}

data class RuleDefaults(
    /** 引擎空转（没认出场景、前台不对）时两轮之间的随机间隔（毫秒）。 */
    val tickMs: LongRange = 500L..900L,
    val allowLandscape: Boolean = false,
    /** 节点采集限量；拼多多内置规则用 v1 的 14/600 以保证与页面校准一致。 */
    val capture: CaptureLimits = CaptureLimits.DEFAULT,
)

data class RuleTask(
    val id: String,
    val name: String,
    val scenes: List<String>,
)

data class Scene(
    val id: String,
    val priority: Int = 0,
    /** null = 沿用 `defaults.allowLandscape`（第 9 轮生效；本轮横屏仍由守卫暂停）。 */
    val allowLandscape: Boolean? = null,
    /** null = 无条件命中。 */
    val match: Condition? = null,
    val actions: List<RuleAction>,
)

data class RecoveryConfig(
    val unknownSceneMaxS: Int = 20,
    val sameSceneMaxRepeat: Int = 6,
)

/** 场景条件（match）。 */
sealed interface Condition {
    data class All(val items: List<Condition>) : Condition
    data class AnyOf(val items: List<Condition>) : Condition
    data class Not(val item: Condition) : Condition
    data class Exists(val selector: Selector) : Condition

    /** Activity 类名通配（`*` 匹配任意串），如 `*RewardVideoActivity`。 */
    data class Activity(val pattern: String) : Condition

    /** 本应用的布尔设置（如 `ignorePageType`）；内置规则用来复现 v1 的开关语义。 */
    data class Setting(val name: String) : Condition
}

/** 控件选择器：所有给出的字段同时满足才算命中。 */
data class Selector(
    /** viewId；`*:id/xxx` 表示后缀匹配（不同版本包名前缀可能变）。 */
    val id: String? = null,
    val text: String? = null,
    val textAny: List<String>? = null,
    val textContains: String? = null,
    val textRegex: Regex? = null,
    val desc: String? = null,
    val descRegex: Regex? = null,
    /** 类名后缀匹配，如 `ImageView`。 */
    val cls: String? = null,
    val clickable: Boolean? = null,
    val editable: Boolean? = null,
    val scrollable: Boolean? = null,
    /** 内置复合选择器。本轮支持 `learned:<名称>`（页面级判断，不能与其他字段组合）。 */
    val preset: String? = null,
) {
    val isEmpty: Boolean
        get() = id == null && text == null && textAny == null && textContains == null && textRegex == null &&
            desc == null && descRegex == null && cls == null && clickable == null && editable == null &&
            scrollable == null && preset == null
}

/** 场景动作。 */
sealed interface RuleAction {
    /** v1 的拟人上滑 + 停留节奏；[profile] 为 null = 用户当前选中的方案。 */
    data class SwipeFeed(val profile: String? = null) : RuleAction

    /** 随机等待 [minS]～[maxS] 秒（只在运行中计时）。 */
    data class Wait(val minS: Double, val maxS: Double) : RuleAction

    /** 全局返回键。 */
    data object Back : RuleAction
}
