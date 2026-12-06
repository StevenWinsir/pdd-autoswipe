package com.pddhelper.autoswipe.rules

import com.pddhelper.autoswipe.automation.perception.CaptureLimits

/**
 * 规则文件数据模型（Rule Schema v1，交接书 2.4）。一个 App 一份规则；引擎本身不认识任何具体 App。
 *
 * 第 7 轮：动作 `swipeFeed` / `wait` / `back`；条件 `all` / `any` / `not` / `exists` / `activity`
 * （外加内置规则用的 `setting`）；选择器的文字/id/描述/类名/布尔标记与 `preset: learned:<名称>`。
 * 第 8 轮：动作 `tap` / `home` / `launch` 与 `optional`；选择器全部字段（`region` / `sizeMaxPct` / `inside` /
 * `hasChild` / `nearest` / `index` / `point` / `any` / `preset: closeIcon`）；App 专属弹窗 `popups`。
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
    /** App 专属弹窗（2.6 第 1 层）：每轮最先检查，命中即处理。 */
    val popups: List<PopupRule> = emptyList(),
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
    /**
     * 是否启用全局弹窗库与"×"启发式（2.6 第 2、3 层）及未知弹窗处理。默认开启；
     * 内置的上滑规则关闭它以保持 v1 行为（不遍历节点树、不点击）。通配规则（`*`）不允许点击，一律视为关闭。
     */
    val globalPopups: Boolean = true,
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

/**
 * App 专属弹窗（2.6 第 1 层）：[match] 成立时执行 [tap]（点击）或 [back]（按返回键）二者之一。
 * 全局弹窗库（`_global_popups.json`）的条目用同一模型，只是 [match] 可省略（= 检测到弹窗形态且按钮存在）。
 */
data class PopupRule(
    val id: String,
    val match: Condition? = null,
    val tap: Selector? = null,
    val back: Boolean = false,
)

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
    /**
     * 内置复合选择器：`learned:<名称>`（页面级判断，不能与其他字段组合）、`closeIcon`（"×"启发式，2.6），
     * 第 12 轮的 `ocr:<文字>`。
     */
    val preset: String? = null,
    /** 占屏幕百分比的区域 `[左, 上, 右, 下]`：控件**中心点**落在区域内才算命中。 */
    val region: PctRect? = null,
    /** 控件宽、高都不超过屏宽的这个百分比（找小图标用）。 */
    val sizeMaxPct: Double? = null,
    /** 控件的某个祖先命中此选择器。 */
    val inside: Selector? = null,
    /** 控件的某个后代（任意层级）命中此选择器。 */
    val hasChild: Selector? = null,
    /** 多个命中时按离参照控件（中心点距离）由近到远排序（处理"同一行的‘去完成’按钮"）。参照控件不存在 = 不命中。 */
    val nearest: Selector? = null,
    /** 多个命中时取第几个（默认 0；负数从末尾数，-1 = 最后一个）。 */
    val index: Int? = null,
    /** 百分比坐标 `[x, y]`：**最后兜底**，只能用于 tap，不能与其他字段组合；校验器会给出警告。 */
    val point: PctPoint? = null,
    /** 依次尝试的备选选择器：第一个有命中的为准（只能单独使用）。 */
    val any: List<Selector>? = null,
) {
    val isEmpty: Boolean
        get() = this == EMPTY

    companion object {
        val EMPTY = Selector()
        const val PRESET_CLOSE_ICON = "closeIcon"
    }
}

/** 屏幕百分比矩形（0～100）。 */
data class PctRect(val left: Double, val top: Double, val right: Double, val bottom: Double)

/** 屏幕百分比坐标（0～100）。 */
data class PctPoint(val x: Double, val y: Double)

/** 场景动作。 */
sealed interface RuleAction {
    /** v1 的拟人上滑 + 停留节奏；[profile] 为 null = 用户当前选中的方案。 */
    data class SwipeFeed(val profile: String? = null) : RuleAction

    /** 随机等待 [minS]～[maxS] 秒（只在运行中计时）。 */
    data class Wait(val minS: Double, val maxS: Double) : RuleAction

    /** 全局返回键。 */
    data object Back : RuleAction

    /**
     * 点击选择器命中的控件（第 8 轮）。**必经安全闸门**（`ClickSafety`）。
     * [optional] = 找不到目标时跳过本动作继续往下执行；否则本场景的动作序列到此为止，等下一轮。
     */
    data class Tap(val selector: Selector, val optional: Boolean = false) : RuleAction

    /** 全局回桌面键（第 8 轮；恢复阶梯 L3 用）。 */
    data object Home : RuleAction

    /** 拉起规则中的 App（第 8 轮；取规则 `packages` 里第一个已安装的）。 */
    data object Launch : RuleAction
}
