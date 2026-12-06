package com.pddhelper.autoswipe.rules

import com.pddhelper.autoswipe.automation.perception.CaptureLimits

/**
 * 规则文件数据模型（Rule Schema v1，交接书 2.4）。一个 App 一份规则；引擎本身不认识任何具体 App。
 *
 * 第 7 轮：动作 `swipeFeed` / `wait` / `back`；条件 `all` / `any` / `not` / `exists` / `activity`
 * （外加内置规则用的 `setting`）；选择器的文字/id/描述/类名/布尔标记与 `preset: learned:<名称>`。
 * 第 8 轮：动作 `tap` / `home` / `launch` 与 `optional`；选择器全部字段（`region` / `sizeMaxPct` / `inside` /
 * `hasChild` / `nearest` / `index` / `point` / `any` / `preset: closeIcon`）；App 专属弹窗 `popups`。
 * 第 9 轮：动作 `swipe` / `waitUntil` / `waitCountdown` / `count` / `ifExists` / `repeat` / `finishTask` 与 `tap.expect`；
 * 条件 `counter` / `elapsedS`；任务 `entry` / `budget`；场景 `allowLandscape` 生效。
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

    /** 第一个任务（没有编排时的默认任务；第 9 轮起任务按顺序依次执行，见 AppRunner）。 */
    val defaultTask: RuleTask get() = tasks.first()

    /**
     * 规则会点击（场景/入口里有 tap、launch，或有 App 专属弹窗）。会点击的规则：
     * - 需要用户在主界面手动启用（内置的"只上滑"规则始终启用）；
     * - 运行时"锁定"在目标 App：前台跳到别的 App（广告跳转、应用商店）交给恢复阶梯 L2 拉回，而不是像上滑规则那样跟着前台换规则。
     */
    val canClick: Boolean
        get() = popups.isNotEmpty() || scenes.any { s -> s.actions.any { it.clicks() } } || tasks.any { t -> t.entry.any { it.clicks() } }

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
    /**
     * 第 12 轮：节点树里几乎没有文字（WebView 活动页、自绘广告）时，只含文字类字段的选择器（`text` / `textAny` /
     * `textContains` / `textRegex`，可带 `region` / `index`）自动改用截图 OCR 求值。默认关闭：OCR 按需触发，
     * 只有规则作者明确需要时才打开；显式的 `preset: "ocr:…"` 不受此开关影响。需要 Android 11+。
     */
    val ocrFallback: Boolean = false,
)

data class RuleTask(
    val id: String,
    val name: String,
    val scenes: List<String>,
    /** 任务入口（第 9 轮）：任务开始时、恢复阶梯 L3 重启 App 之后执行一遍，如 `[launch, tap "赚钱"]`。 */
    val entry: List<RuleAction> = emptyList(),
    /** 任务预算（第 9 轮）；null = 不限（只受全局会话/总上限约束）。 */
    val budget: TaskBudget? = null,
)

/**
 * 任务预算：任一项用完即结束任务。
 * [minutes] 只计"运行中"的时间，任务开始时在区间里随机取一个值；[counter] + [dailyMax] = 按天计数达到上限即结束
 * （开始前已达上限的任务直接跳过）。
 */
data class TaskBudget(
    val minutes: ClosedFloatingPointRange<Double>? = null,
    val counter: String? = null,
    val dailyMax: Int? = null,
)

data class Scene(
    val id: String,
    val priority: Int = 0,
    /** null = 沿用 `defaults.allowLandscape`。横屏时只有允许横屏的场景能命中（第 9 轮）。 */
    val allowLandscape: Boolean? = null,
    /** null = 无条件命中。 */
    val match: Condition? = null,
    val actions: List<RuleAction>,
    /**
     * 在这个场景里是否做全局弹窗库 / "×"启发式 / 未知弹窗处理（默认 true；App 专属弹窗不受影响）。
     * 激励广告播放页写 false：广告页的"×"多半是"跳过广告"，点了就拿不到奖励。
     */
    val interceptPopups: Boolean = true,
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

    /** 今日计数器（第 9 轮）：`{ name, lt? , gte? }`，给出的边界都满足才成立。 */
    data class Counter(val name: String, val lt: Int? = null, val gte: Int? = null) : Condition

    /**
     * 场景已停留时长（第 9 轮，秒）：在场景 `match` 里指"该场景连续命中了多久"（没在该场景里 = 0）；
     * 在 `waitUntil` / `ifExists` 等动作里指"当前场景已停留多久"。
     */
    data class ElapsedS(val gte: Double? = null, val lt: Double? = null) : Condition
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
     * 内置复合选择器：`learned:<名称>`（页面级判断，不能与其他字段组合）、`closeIcon`（"×"启发式，2.6；
     * 第 12 轮起节点里找不到时用截图模板比对兜底），第 12 轮的 `ocr:<文字>` / `ocr`（截图 OCR，见 `vision/OcrSelector`）。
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

        /** 第 12 轮：`{ "preset": "ocr", 文字字段… }` 或简写 `{ "preset": "ocr:领取" }`（OCR 文字包含"领取"）。 */
        const val PRESET_OCR = "ocr"
        const val PRESET_OCR_PREFIX = "ocr:"
    }
}

/** 屏幕百分比矩形（0～100）。 */
data class PctRect(val left: Double, val top: Double, val right: Double, val bottom: Double)

/** 屏幕百分比坐标（0～100）。 */
data class PctPoint(val x: Double, val y: Double)

/** 场景动作。 */
sealed interface RuleAction {
    /**
     * v1 的拟人上滑 + 停留节奏；[profile] 为 null = 用户当前选中的方案。
     * [dwellS]（第 10 轮）= 内联停留区间（秒）：用它覆盖方案的停留设置（平均取中点，其余参数仍取方案），
     * 与主界面"自定义上滑间隔"同一种覆盖方式。
     */
    data class SwipeFeed(val profile: String? = null, val dwellS: ClosedFloatingPointRange<Double>? = null) : RuleAction

    /** 随机等待 [minS]～[maxS] 秒（只在运行中计时）。 */
    data class Wait(val minS: Double, val maxS: Double) : RuleAction

    /** 全局返回键。 */
    data object Back : RuleAction

    /**
     * 点击选择器命中的控件（第 8 轮）。**必经安全闸门**（`ClickSafety`）。
     * [optional] = 找不到目标时跳过本动作继续往下执行；否则本场景的动作序列到此为止，等下一轮。
     */
    data class Tap(val selector: Selector, val optional: Boolean = false, val expect: TapExpect? = null) : RuleAction

    /** 全局回桌面键（第 8 轮；恢复阶梯 L3 用）。 */
    data object Home : RuleAction

    /** 拉起规则中的 App（第 8 轮；取规则 `packages` 里第一个已安装的）。 */
    data object Launch : RuleAction

    /** 单次方向滑动（第 9 轮，翻任务列表等）：沿 [dir] 滑过可用区域 [distancePct]% 的距离。 */
    data class Swipe(val dir: SwipeDir, val distancePct: Double = 40.0) : RuleAction

    /**
     * 等到条件成立（第 9 轮），每个 tickMs 看一次屏幕（期间仍处理弹窗）；[timeoutS] 秒后按 [onTimeout] 处理。
     */
    data class WaitUntil(val cond: Condition, val timeoutS: Double, val onTimeout: OnTimeout = OnTimeout.RECOVER) : RuleAction

    /**
     * 等倒计时（第 9 轮）：从命中 [textRegex] 的文字里解析剩余秒数（`CountdownParser`），等"剩余 + [extraS]"秒，最长 [maxS]；
     * 解析不到就退化为"等到离开当前场景"（最长 [maxS]）。
     */
    data class WaitCountdown(
        val textRegex: Regex? = null,
        val extraS: ClosedFloatingPointRange<Double> = 1.0..3.0,
        val maxS: Double,
    ) : RuleAction

    /** 今日计数器 +1（第 9 轮，按天持久化），预算和统计都用它。 */
    data class Count(val name: String) : RuleAction

    /** 简单分支（第 9 轮）。 */
    data class IfExists(val cond: Condition, val then: List<RuleAction>, val otherwise: List<RuleAction> = emptyList()) : RuleAction

    /** 重复执行（第 9 轮）：[times] 次，或直到 [until] 成立；内部上限 [MAX] 次，防止死循环。 */
    data class Repeat(val times: Int? = null, val until: Condition? = null, val body: List<RuleAction>) : RuleAction {
        companion object { const val MAX = 50 }
    }

    /** 主动结束当前任务（第 9 轮），如"今日次数已领完"文字出现时。 */
    data object FinishTask : RuleAction
}

/** tap 的期望（第 9 轮）：点击后 [timeoutS] 秒内应进入 [scenes] 之一；否则重试一次，仍不行交给恢复阶梯。 */
data class TapExpect(val scenes: List<String>, val timeoutS: Double = 8.0)

enum class SwipeDir { UP, DOWN, LEFT, RIGHT }

/** `waitUntil` 超时后：交给恢复阶梯（默认）/ 继续执行后面的动作 / 结束任务。 */
enum class OnTimeout { RECOVER, CONTINUE, FINISH_TASK }

/** 动作（含 ifExists/repeat 的子动作）是否会点击。 */
fun RuleAction.clicks(): Boolean = when (this) {
    is RuleAction.Tap, RuleAction.Launch -> true
    is RuleAction.IfExists -> then.any { it.clicks() } || otherwise.any { it.clicks() }
    is RuleAction.Repeat -> body.any { it.clicks() }
    else -> false
}

/** 展开 ifExists/repeat，按书写顺序列出全部动作（校验与"场景第一个 tap"判断用）。 */
fun List<RuleAction>.flatten(): List<RuleAction> = flatMap { a ->
    when (a) {
        is RuleAction.IfExists -> listOf(a) + a.then.flatten() + a.otherwise.flatten()
        is RuleAction.Repeat -> listOf(a) + a.body.flatten()
        else -> listOf(a)
    }
}

/** 规则里的全部选择器（含条件、动作、弹窗、入口；递归展开 any/inside/hasChild/nearest）。 */
fun Rule.allSelectors(): List<Selector> {
    val out = ArrayList<Selector>()
    fun sel(s: Selector?) {
        s ?: return
        out += s
        s.any?.forEach(::sel); sel(s.inside); sel(s.hasChild); sel(s.nearest)
    }
    fun cond(c: Condition?) {
        when (c) {
            is Condition.All -> c.items.forEach(::cond)
            is Condition.AnyOf -> c.items.forEach(::cond)
            is Condition.Not -> cond(c.item)
            is Condition.Exists -> sel(c.selector)
            else -> {}
        }
    }
    fun acts(l: List<RuleAction>) {
        for (a in l.flatten()) when (a) {
            is RuleAction.Tap -> sel(a.selector)
            is RuleAction.WaitUntil -> cond(a.cond)
            is RuleAction.IfExists -> cond(a.cond)
            is RuleAction.Repeat -> cond(a.until)
            else -> {}
        }
    }
    scenes.forEach { cond(it.match); acts(it.actions) }
    tasks.forEach { acts(it.entry) }
    popups.forEach { cond(it.match); sel(it.tap) }
    return out
}

/** 规则用到了视觉兜底（第 12 轮）：`ocr:` 选择器或 `defaults.ocrFallback`。Android 8～10 上这些部分不会命中。 */
val Rule.usesVision: Boolean
    get() = defaults.ocrFallback || allSelectors().any { it.preset == Selector.PRESET_OCR || it.preset?.startsWith(Selector.PRESET_OCR_PREFIX) == true }
