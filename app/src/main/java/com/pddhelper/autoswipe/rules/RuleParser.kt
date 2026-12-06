package com.pddhelper.autoswipe.rules

import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.guard.GuardConfig
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** 一条校验问题。[path] 是字段路径，如 `scenes[2].match.exists.textRegex`。 */
data class RuleIssue(val path: String, val message: String) {
    override fun toString(): String = if (path.isEmpty()) message else "$path：$message"
}

/** 全局弹窗库的解析结果：有错误时 [popups] 为空（不确定就不用）。 */
data class GlobalPopupsResult(
    val popups: List<PopupRule>,
    val errors: List<RuleIssue> = emptyList(),
    val warnings: List<RuleIssue> = emptyList(),
)

sealed interface RuleParseResult {
    val warnings: List<RuleIssue>

    data class Ok(val rule: Rule, override val warnings: List<RuleIssue> = emptyList()) : RuleParseResult
    data class Failed(val errors: List<RuleIssue>, override val warnings: List<RuleIssue> = emptyList()) : RuleParseResult
}

/** 校验时需要的外部信息。 */
data class RuleContext(
    /** 已保存的方案名；null = 不检查 `swipeFeed.profile` 引用（如在没有设置数据的单测里）。 */
    val knownProfiles: Set<String>? = null,
    val knownPresets: Set<String> = setOf(PRESET_PDD_VIDEO),
    val knownSettings: Set<String> = setOf(SETTING_IGNORE_PAGE_TYPE),
) {
    companion object {
        const val PRESET_PDD_VIDEO = "learned:pdd_video"
        const val SETTING_IGNORE_PAGE_TYPE = "ignorePageType"
    }
}

/**
 * 规则解析 + 校验（交接书 2.4）。手工遍历 JSON 树（kotlinx.serialization 的 JsonElement），
 * 而不是反射式反序列化：这样**所有**错误一次性列出并带字段路径，且 R8 混淆无需额外规则。
 *
 * 必查项：schema 版本；id 唯一；被引用的场景/方案名存在；正则可编译；选择器非空；每个任务至少一个场景；
 * 包名非空且不含系统包名；未知字段与"暂不支持"的字段一律报错（不静默忽略）。以 `_` 开头的键视为注释。
 */
object RuleParser {

    fun parse(text: String, ctx: RuleContext = RuleContext()): RuleParseResult {
        val root = try {
            Json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            return RuleParseResult.Failed(listOf(RuleIssue("", "不是合法的 JSON：${e.message?.lineSequence()?.firstOrNull()}")))
        } catch (e: IllegalArgumentException) {
            return RuleParseResult.Failed(listOf(RuleIssue("", "不是合法的 JSON：${e.message?.lineSequence()?.firstOrNull()}")))
        }
        val r = Reader(ctx)
        val rule = r.rule(root)
        return if (r.errors.isEmpty() && rule != null) RuleParseResult.Ok(rule, r.warnings)
        else RuleParseResult.Failed(r.errors, r.warnings)
    }

    /** 不可作为目标的包：系统界面、权限控制器、安装器、安全中心、桌面、本应用（2.4 / 2.8）。 */
    fun isSystemPackage(pkg: String): Boolean =
        pkg == "android" || pkg.startsWith("com.android.") || pkg in SYSTEM_PACKAGES || pkg in GuardConfig.DEFAULT_EXCLUDED

    private val SYSTEM_PACKAGES = setOf(
        "com.google.android.permissioncontroller", "com.google.android.packageinstaller",
        "com.miui.securitycenter", "com.miui.packageinstaller", "com.lbe.security.miui",
        "com.huawei.systemmanager", "com.hihonor.systemmanager", "com.coloros.safecenter",
        "com.oplus.safecenter", "com.iqoo.secure", "com.vivo.permissionmanager", "com.samsung.android.lool",
    )

    private val ID_PATTERN = Regex("[A-Za-z0-9_.\\-]+")

    /** 全局弹窗库的规则文件版本。 */
    const val GLOBAL_POPUPS_SCHEMA = 1

    /**
     * 解析全局弹窗库（`assets/rules/_global_popups.json`，2.6 第 2 层）：
     * `{ "schema": 1, "version": "…", "popups": [ { "id": "…", "tap": 选择器, "match"?: 条件 } ] }`。
     * 条目只在"检测到弹窗形态"时生效，且只在弹窗范围内找按钮。
     */
    fun parseGlobalPopups(text: String, ctx: RuleContext = RuleContext()): GlobalPopupsResult {
        val root = try {
            Json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            return GlobalPopupsResult(emptyList(), listOf(RuleIssue("", "不是合法的 JSON：${e.message?.lineSequence()?.firstOrNull()}")))
        } catch (e: IllegalArgumentException) {
            return GlobalPopupsResult(emptyList(), listOf(RuleIssue("", "不是合法的 JSON：${e.message?.lineSequence()?.firstOrNull()}")))
        }
        val r = Reader(ctx)
        val popups = r.globalPopups(root)
        return GlobalPopupsResult(if (r.errors.isEmpty()) popups else emptyList(), r.errors, r.warnings)
    }

    /** 下一轮才实现的字段/动作 → 对应轮次（报错信息里告诉作者）。第 9 轮起全部动作与条件都已支持。 */
    private val UNSUPPORTED_ACTIONS = emptyMap<String, Int>()
    /** 动作修饰字段（与动作类型并列）：`optional`（第 8 轮）、`expect` / `timeoutS`（第 9 轮），都只用于 tap。 */
    private const val OPTIONAL = "optional"
    private const val EXPECT = "expect"
    private const val TIMEOUT_S = "timeoutS"
    private val ACTION_MODIFIERS = setOf(OPTIONAL, EXPECT, TIMEOUT_S)
    private val UNSUPPORTED_CONDITIONS = emptyMap<String, Int>()

    private val ON_TIMEOUT = mapOf("recover" to OnTimeout.RECOVER, "continue" to OnTimeout.CONTINUE, "finishTask" to OnTimeout.FINISH_TASK)

    /** `swipeFeed.dwellS` 的范围（与 `DwellOverride` 一致）。 */
    private const val DWELL_MIN_S = 0.3
    private const val DWELL_MAX_S = 600.0

    /** 任务入口里不能出现的动作：入口只负责"进到任务起点"。 */
    private val ENTRY_FORBIDDEN = setOf("swipeFeed", "finishTask", "waitCountdown")

    /** 计数器名：与 id 同样的字符集。 */
    private val COUNTER_PATTERN = ID_PATTERN

    private val SELECTOR_FIELDS = setOf(
        "id", "text", "textAny", "textContains", "textRegex", "desc", "descRegex", "cls", "clickable", "editable", "scrollable",
        "preset", "region", "sizeMaxPct", "inside", "hasChild", "nearest", "index", "point", "any",
    )

    /** 选择器用在哪里：决定哪些字段可用。 */
    private enum class SelUse {
        /** `exists` 条件 / 弹窗 match。 */
        MATCH,

        /** `tap` 的目标（可用 point 兜底）。 */
        TAP,

        /** `inside` / `hasChild` / `nearest` 里的参照选择器。 */
        REF,
    }

    private class Reader(val ctx: RuleContext) {
        val errors = mutableListOf<RuleIssue>()
        val warnings = mutableListOf<RuleIssue>()

        /** 第 9 轮交叉校验：`count` 产生的计数器、条件/预算引用的计数器、tap.expect 引用的场景（路径 → 名称）。 */
        private val countersProduced = mutableSetOf<String>()
        private val counterRefs = mutableListOf<Pair<String, String>>()
        private val sceneRefs = mutableListOf<Pair<String, String>>()

        fun err(path: String, msg: String) { errors += RuleIssue(path, msg) }

        private var visionWarned = false

        /** 用到视觉能力（第 12 轮）时提示一次：Android 8～10 上不可用。 */
        fun visionWarning(path: String) {
            if (visionWarned) return
            visionWarned = true
            warnings += RuleIssue(path, "用到了视觉兜底（截图 + OCR）：需要 Android 11+；Android 8～10 上 ocr: 选择器一律视为不命中")
        }

        fun rule(e: JsonElement): Rule? {
            val o = obj(e, "") ?: return null
            keys(o, "", setOf("schema", "id", "name", "version", "packages", "appVersionHint", "defaults", "tasks", "scenes", "popups", "recovery"))

            val schema = int(o, "schema", "schema", required = true)
            if (schema != null && schema != Rule.SCHEMA) err("schema", "不支持的规则版本 $schema（本版本只支持 ${Rule.SCHEMA}）")
            val id = idField(o, "id", "id")
            val name = string(o, "name", "name", required = true)?.also { if (it.isBlank()) err("name", "不能为空") }
            val version = string(o, "version", "version", required = true)?.also { if (it.isBlank()) err("version", "不能为空") }
            val packages = packages(o)
            val hint = string(o, "appVersionHint", "appVersionHint", required = false)
            val defaults = o["defaults"]?.let { defaults(it, "defaults") } ?: RuleDefaults()
            val recovery = o["recovery"]?.let { recovery(it, "recovery") } ?: RecoveryConfig()

            val popups = list(o, "popups", "popups", required = false)
                ?.mapIndexedNotNull { i, p -> popup(p, "popups[$i]", global = false) }
                .orEmpty()
            duplicates(popups.map { it.id }).forEach { err("popups", "弹窗 id 重复：$it") }

            val scenes = list(o, "scenes", "scenes", required = true)?.mapIndexedNotNull { i, s -> scene(s, "scenes[$i]") }
            if (scenes != null && scenes.isEmpty() && o["scenes"] is JsonArray) err("scenes", "至少需要一个场景")
            val tasks = list(o, "tasks", "tasks", required = true)?.mapIndexedNotNull { i, t -> task(t, "tasks[$i]") }
            if (tasks != null && tasks.isEmpty() && o["tasks"] is JsonArray) err("tasks", "至少需要一个任务")

            // 交叉校验：id 唯一、引用存在
            val sceneIds = scenes.orEmpty().map { it.id }
            duplicates(sceneIds).forEach { err("scenes", "场景 id 重复：$it") }
            duplicates(tasks.orEmpty().map { it.id }).forEach { err("tasks", "任务 id 重复：$it") }
            tasks.orEmpty().forEachIndexed { i, t ->
                t.scenes.forEachIndexed { j, s ->
                    if (s !in sceneIds) err("tasks[$i].scenes[$j]", "引用了不存在的场景：$s")
                }
                duplicates(t.scenes).forEach { err("tasks[$i].scenes", "场景重复列出：$it") }
            }
            for ((path, c) in counterRefs) {
                if (c !in countersProduced) err(path, "引用了没有任何 count 动作产生的计数器：$c")
            }
            for ((path, sc) in sceneRefs) {
                if (sc !in sceneIds) err(path, "引用了不存在的场景：$sc")
            }
            val used = tasks.orEmpty().flatMap { it.scenes }.toSet()
            scenes.orEmpty().forEachIndexed { i, s ->
                if (s.id !in used) warnings += RuleIssue("scenes[$i]", "场景 ${s.id} 没有被任何任务使用")
            }

            if (errors.isNotEmpty() || schema == null || id == null || name == null || version == null ||
                packages == null || scenes == null || tasks == null
            ) return null
            if (packages.contains(Rule.WILDCARD) &&
                (scenes.any { s -> s.actions.any { it.clicks() } } || tasks.any { t -> t.entry.any { it.clicks() } })
            ) {
                err("packages", "通配规则（*）不允许 tap/launch：点击只能针对明确列出的 App")
            }
            if (packages.contains(Rule.WILDCARD) && popups.isNotEmpty()) err("popups", "通配规则（*）不允许弹窗点击")
            if (errors.isNotEmpty()) return null
            return Rule(schema, id, name, version, packages, hint, defaults, tasks, scenes, recovery, popups)
        }

        fun globalPopups(e: JsonElement): List<PopupRule> {
            val o = obj(e, "") ?: return emptyList()
            keys(o, "", setOf("schema", "version", "popups"))
            val schema = int(o, "schema", "schema", required = true)
            if (schema != null && schema != GLOBAL_POPUPS_SCHEMA) err("schema", "不支持的弹窗库版本 $schema（本版本只支持 $GLOBAL_POPUPS_SCHEMA）")
            string(o, "version", "version", required = true)
            val popups = list(o, "popups", "popups", required = true)?.mapIndexedNotNull { i, p -> popup(p, "popups[$i]", global = true) }.orEmpty()
            duplicates(popups.map { it.id }).forEach { err("popups", "弹窗 id 重复：$it") }
            return popups
        }

        /** 弹窗条目：App 专属的必须写 match；全局库的 match 可省略（= 检测到弹窗形态）。tap 与 back 二选一。 */
        private fun popup(e: JsonElement, path: String, global: Boolean): PopupRule? {
            val o = obj(e, path) ?: return null
            keys(o, path, setOf("id", "match", "tap", "back"))
            val id = idField(o, "id", "$path.id")
            val match = o["match"]?.let { condition(it, "$path.match") }
            if (!global && o["match"] == null) missing("$path.match")
            val tap = o["tap"]?.let { selector(it, "$path.tap", SelUse.TAP) }
            val back = o["back"]?.let {
                val ok = (it as? JsonPrimitive)?.booleanOrNull == true || (it as? JsonObject)?.isEmpty() == true
                if (!ok) err("$path.back", "应为 true 或 {}")
                ok
            } ?: false
            if ((o["tap"] == null) == !back) err(path, "tap 与 back 必须二选一")
            if (id == null || (o["match"] != null && match == null) || (o["tap"] != null && tap == null)) return null
            return PopupRule(id, match, tap, back)
        }

        private fun packages(o: JsonObject): List<String>? {
            val arr = list(o, "packages", "packages", required = true) ?: return null
            if (arr.isEmpty()) { err("packages", "至少需要一个包名"); return null }
            val out = arr.mapIndexedNotNull { i, p ->
                val s = (p as? JsonPrimitive)?.takeIf { it.isString }?.content
                when {
                    s == null -> { err("packages[$i]", "应为字符串"); null }
                    s.isBlank() -> { err("packages[$i]", "不能为空"); null }
                    s == Rule.WILDCARD -> s
                    isSystemPackage(s) -> { err("packages[$i]", "不能以系统界面/桌面/本应用为目标：$s"); null }
                    else -> s
                }
            }
            duplicates(out).forEach { err("packages", "包名重复：$it") }
            return out
        }

        private fun defaults(e: JsonElement, path: String): RuleDefaults? {
            val o = obj(e, path) ?: return null
            keys(o, path, setOf("tickMs", "allowLandscape", "capture", "globalPopups", "ocrFallback"))
            var d = RuleDefaults()
            o["tickMs"]?.let { t ->
                range(t, "$path.tickMs", 100.0, 10_000.0)?.let { (a, b) -> d = d.copy(tickMs = a.toLong()..b.toLong()) }
            }
            bool(o, "allowLandscape", "$path.allowLandscape")?.let { d = d.copy(allowLandscape = it) }
            bool(o, "globalPopups", "$path.globalPopups")?.let { d = d.copy(globalPopups = it) }
            bool(o, "ocrFallback", "$path.ocrFallback")?.let {
                d = d.copy(ocrFallback = it)
                if (it) visionWarning("$path.ocrFallback")
            }
            o["capture"]?.let { c ->
                val co = obj(c, "$path.capture") ?: return@let
                keys(co, "$path.capture", setOf("maxDepth", "maxNodes"))
                val depth = int(co, "maxDepth", "$path.capture.maxDepth", required = false) ?: CaptureLimits.DEFAULT.maxDepth
                val nodes = int(co, "maxNodes", "$path.capture.maxNodes", required = false) ?: CaptureLimits.DEFAULT.maxNodes
                if (depth !in 1..100) err("$path.capture.maxDepth", "需在 1～100 之间")
                if (nodes !in 10..5000) err("$path.capture.maxNodes", "需在 10～5000 之间")
                d = d.copy(capture = CaptureLimits(maxDepth = depth, maxNodes = nodes))
            }
            return d
        }

        private fun recovery(e: JsonElement, path: String): RecoveryConfig? {
            val o = obj(e, path) ?: return null
            keys(o, path, setOf("unknownSceneMaxS", "sameSceneMaxRepeat"))
            var r = RecoveryConfig()
            int(o, "unknownSceneMaxS", "$path.unknownSceneMaxS", required = false)?.let {
                if (it !in 2..600) err("$path.unknownSceneMaxS", "需在 2～600 之间") else r = r.copy(unknownSceneMaxS = it)
            }
            int(o, "sameSceneMaxRepeat", "$path.sameSceneMaxRepeat", required = false)?.let {
                if (it !in 1..100) err("$path.sameSceneMaxRepeat", "需在 1～100 之间") else r = r.copy(sameSceneMaxRepeat = it)
            }
            return r
        }

        private fun task(e: JsonElement, path: String): RuleTask? {
            val o = obj(e, path) ?: return null
            keys(o, path, setOf("id", "name", "scenes", "entry", "budget"))
            val id = idField(o, "id", "$path.id")
            val name = string(o, "name", "$path.name", required = false) ?: id
            val scenes = list(o, "scenes", "$path.scenes", required = true)?.mapIndexedNotNull { i, s ->
                (s as? JsonPrimitive)?.takeIf { it.isString }?.content ?: run { err("$path.scenes[$i]", "应为场景 id 字符串"); null }
            }
            if (scenes != null && scenes.isEmpty()) err("$path.scenes", "每个任务至少需要一个场景")
            val before = errors.size
            val entry = list(o, "entry", "$path.entry", required = false)?.mapIndexedNotNull { i, a -> action(a, "$path.entry[$i]", inEntry = true) }.orEmpty()
            val budget = o["budget"]?.let { budget(it, "$path.budget") }
            if (id == null || name == null || scenes == null || errors.size > before) return null
            return RuleTask(id, name, scenes, entry, budget)
        }

        private fun budget(e: JsonElement, path: String): TaskBudget? {
            val o = obj(e, path) ?: return null
            keys(o, path, setOf("minutes", "counter", "dailyMax"))
            val minutes = o["minutes"]?.let { range(it, "$path.minutes", 0.5, 24 * 60.0) }?.let { (a, b) -> a..b }
            val counter = string(o, "counter", "$path.counter", required = false)?.also { counterName(it, "$path.counter") }
            val max = int(o, "dailyMax", "$path.dailyMax", required = false)?.also { if (it !in 1..10_000) err("$path.dailyMax", "需在 1～10000 之间") }
            if ((counter == null) != (max == null)) err(path, "counter 与 dailyMax 需要同时给出")
            if (o["minutes"] == null && counter == null && max == null) err(path, "至少需要 minutes 或 counter + dailyMax")
            return TaskBudget(minutes, counter, max)
        }

        /** 计数器名：校验格式并登记引用（交叉校验"有 count 动作产生它"）。 */
        private fun counterName(n: String, path: String) {
            if (!COUNTER_PATTERN.matches(n)) err(path, "计数器名只能包含字母、数字、点、下划线、短横线：“$n”")
            else counterRefs += path to n
        }

        private fun scene(e: JsonElement, path: String): Scene? {
            val o = obj(e, path) ?: return null
            keys(o, path, setOf("id", "priority", "allowLandscape", "match", "actions", "popups"))
            val id = idField(o, "id", "$path.id")
            val priority = int(o, "priority", "$path.priority", required = false) ?: 0
            val landscape = bool(o, "allowLandscape", "$path.allowLandscape")
            val intercept = bool(o, "popups", "$path.popups") ?: true
            val match = o["match"]?.let { condition(it, "$path.match") }
            val actions = list(o, "actions", "$path.actions", required = true)?.mapIndexedNotNull { i, a -> action(a, "$path.actions[$i]") }
            if (actions != null && actions.isEmpty() && (o["actions"] as? JsonArray)?.isEmpty() == true) err("$path.actions", "至少需要一个动作")
            if (id == null || actions == null) return null
            if (o["match"] != null && match == null) return null
            return Scene(id, priority, landscape, match, actions, intercept)
        }

        private fun condition(e: JsonElement, path: String): Condition? {
            val o = obj(e, path) ?: return null
            val k = single(o, path, "条件") ?: return null
            val v = o.getValue(k)
            val p = "$path.$k"
            return when (k) {
                "all", "any" -> {
                    val arr = v as? JsonArray ?: run { err(p, "应为条件数组"); return null }
                    if (arr.isEmpty()) { err(p, "至少需要一个条件"); return null }
                    val items = arr.mapIndexed { i, c -> condition(c, "$p[$i]") }
                    if (items.any { it == null }) return null
                    if (k == "all") Condition.All(items.filterNotNull()) else Condition.AnyOf(items.filterNotNull())
                }
                "not" -> condition(v, p)?.let { Condition.Not(it) }
                "exists" -> selector(v, p, SelUse.MATCH)?.let { Condition.Exists(it) }
                "activity" -> {
                    val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.content
                    if (s.isNullOrBlank()) { err(p, "应为非空的类名通配字符串"); null } else Condition.Activity(s)
                }
                "setting" -> {
                    val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.content
                    when {
                        s == null -> { err(p, "应为设置名字符串"); null }
                        s !in ctx.knownSettings -> { err(p, "未知设置：$s（可用：${ctx.knownSettings.joinToString()}）"); null }
                        else -> Condition.Setting(s)
                    }
                }
                "counter" -> {
                    val co = obj(v, p) ?: return null
                    keys(co, p, setOf("name", "lt", "gte"))
                    val n = string(co, "name", "$p.name", required = true)?.also { counterName(it, "$p.name") }
                    val lt = int(co, "lt", "$p.lt", required = false)
                    val gte = int(co, "gte", "$p.gte", required = false)
                    if (co["lt"] == null && co["gte"] == null) err(p, "至少需要 lt 或 gte")
                    if (n == null) null else Condition.Counter(n, lt, gte)
                }
                "elapsedS" -> {
                    val eo = obj(v, p) ?: return null
                    keys(eo, p, setOf("gte", "lt"))
                    val gte = number(eo, "gte", "$p.gte", 0.0, 3600.0)
                    val lt = number(eo, "lt", "$p.lt", 0.0, 3600.0)
                    if (eo["gte"] == null && eo["lt"] == null) { err(p, "至少需要 gte 或 lt"); null } else Condition.ElapsedS(gte, lt)
                }
                in UNSUPPORTED_CONDITIONS -> { err(p, "暂不支持（第 ${UNSUPPORTED_CONDITIONS[k]} 轮实现）"); null }
                else -> { err(p, "未知条件类型：$k"); null }
            }
        }

        private fun selector(e: JsonElement, path: String, use: SelUse): Selector? {
            val o = obj(e, path) ?: return null
            keys(o, path, SELECTOR_FIELDS)
            val before = errors.size
            val given = o.keys.filter { !it.startsWith("_") && it in SELECTOR_FIELDS }

            // any：依次尝试的备选，只能单独使用
            if (o.containsKey("any")) {
                if (given.size != 1) err("$path.any", "any 只能单独使用（把其他条件写进各个备选里）")
                val arr = o["any"] as? JsonArray
                if (arr == null || arr.isEmpty()) { err("$path.any", "应为非空的选择器数组"); return null }
                val alts = arr.mapIndexed { i, a -> selector(a, "$path.any[$i]", use) }
                if (errors.size > before || alts.any { it == null }) return null
                return Selector(any = alts.filterNotNull())
            }

            val textAny = o["textAny"]?.let { v ->
                val arr = v as? JsonArray
                val l = arr?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                if (arr == null || l == null || l.size != arr.size || l.isEmpty()) { err("$path.textAny", "应为非空的字符串数组"); null } else l
            }
            val preset = string(o, "preset", "$path.preset", required = false)
            val region = o["region"]?.let { pctRect(it, "$path.region") }
            val sizeMax = o["sizeMaxPct"]?.let { v ->
                val d = (v as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
                if (d == null || d <= 0.0 || d > 100.0) { err("$path.sizeMaxPct", "应为 0～100 之间的数（不含 0）"); null } else d
            }
            val index = int(o, "index", "$path.index", required = false)?.also {
                if (it !in -50..50) err("$path.index", "需在 -50～50 之间")
            }
            val point = o["point"]?.let { pctPoint(it, "$path.point") }
            val s = Selector(
                id = string(o, "id", "$path.id", required = false),
                text = string(o, "text", "$path.text", required = false),
                textAny = textAny,
                textContains = string(o, "textContains", "$path.textContains", required = false),
                textRegex = regex(o, "textRegex", "$path.textRegex"),
                desc = string(o, "desc", "$path.desc", required = false),
                descRegex = regex(o, "descRegex", "$path.descRegex"),
                cls = string(o, "cls", "$path.cls", required = false),
                clickable = bool(o, "clickable", "$path.clickable"),
                editable = bool(o, "editable", "$path.editable"),
                scrollable = bool(o, "scrollable", "$path.scrollable"),
                preset = preset,
                region = region,
                sizeMaxPct = sizeMax,
                inside = o["inside"]?.let { selector(it, "$path.inside", SelUse.REF) },
                hasChild = o["hasChild"]?.let { selector(it, "$path.hasChild", SelUse.REF) },
                nearest = o["nearest"]?.let { selector(it, "$path.nearest", SelUse.REF) },
                index = index,
                point = point,
            )
            if (preset != null) {
                when {
                    preset == Selector.PRESET_CLOSE_ICON -> if (use == SelUse.REF) err("$path.preset", "closeIcon 不能用作参照控件")
                    preset == Selector.PRESET_OCR || preset.startsWith(Selector.PRESET_OCR_PREFIX) -> ocrSelector(s, path, use)
                    preset !in ctx.knownPresets -> err("$path.preset", "未知预设：$preset（可用：${(ctx.knownPresets + Selector.PRESET_CLOSE_ICON).joinToString()}）")
                    preset.startsWith("learned:") && s.copy(preset = null) != Selector.EMPTY ->
                        err("$path.preset", "learned: 是页面级判断，不能与其他选择器字段组合")
                    preset.startsWith("learned:") && use != SelUse.MATCH ->
                        err("$path.preset", "learned: 是页面级判断，只能用在 exists 条件里，不能用来定位要点击的控件")
                }
            }
            if (point != null) {
                when {
                    use != SelUse.TAP -> err("$path.point", "point 只能用于 tap 的目标")
                    given.size != 1 -> err("$path.point", "point 不能与其他字段组合（它不看控件，只是坐标兜底）")
                    else -> warnings += RuleIssue("$path.point", "坐标兜底：App 改版或换机型后容易点错，尽量改用文字/id/结构定位")
                }
            }
            if (errors.size > before) return null
            if (s.isEmpty) { err(path, "空选择器：至少需要一个条件字段"); return null }
            if (use == SelUse.TAP && s.copy(index = null, nearest = null) == Selector.EMPTY) {
                err(path, "空选择器：tap 的目标至少需要一个条件字段"); return null
            }
            return s
        }

        /**
         * `ocr:` 选择器（第 12 轮）：只能与文字字段（text/textAny/textContains/textRegex）和 region/index 组合；
         * 不能当参照控件（截图里没有节点关系）；`ocr:` 后的文字不能为空，单独的 `ocr` 至少要一个文字字段。
         */
        private fun ocrSelector(s: Selector, path: String, use: SelUse) {
            val p = "$path.preset"
            if (use == SelUse.REF) { err(p, "ocr 选择器不能用作参照控件（截图识别没有节点结构）"); return }
            val short = s.preset!!.removePrefix(Selector.PRESET_OCR)
            if (short.isNotEmpty() && short.removePrefix(":").isBlank()) { err(p, "ocr: 后面需要要找的文字，如 \"ocr:领取\""); return }
            val rest = s.copy(preset = null, text = null, textAny = null, textContains = null, textRegex = null, region = null, index = null)
            if (rest != Selector.EMPTY) {
                err(p, "ocr 选择器只能与 text / textAny / textContains / textRegex / region / index 组合"); return
            }
            val textual = s.text != null || s.textAny != null || s.textContains != null || s.textRegex != null
            if (short.isEmpty() && !textual) { err(p, "单独的 \"ocr\" 需要至少一个文字字段（text / textAny / textContains / textRegex），或写成 \"ocr:文字\""); return }
            visionWarning(p)
        }

        private fun pctRect(e: JsonElement, path: String): PctRect? {
            val n = numbers(e)
            if (n == null || n.size != 4) { err(path, "应为 [左, 上, 右, 下] 四个 0～100 的百分比"); return null }
            if (n.any { it < 0.0 || it > 100.0 }) { err(path, "百分比需在 0～100 之间"); return null }
            if (n[0] >= n[2] || n[1] >= n[3]) { err(path, "左需小于右、上需小于下"); return null }
            return PctRect(n[0], n[1], n[2], n[3])
        }

        private fun pctPoint(e: JsonElement, path: String): PctPoint? {
            val n = numbers(e)
            if (n == null || n.size != 2) { err(path, "应为 [x, y] 两个 0～100 的百分比"); return null }
            if (n.any { it < 0.0 || it > 100.0 }) { err(path, "百分比需在 0～100 之间"); return null }
            return PctPoint(n[0], n[1])
        }

        private fun numbers(e: JsonElement): List<Double>? {
            val arr = e as? JsonArray ?: return null
            val l = arr.map { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.doubleOrNull }
            return if (l.any { it == null }) null else l.filterNotNull()
        }

        /** @param inEntry 任务入口里的动作（不能用 swipeFeed / finishTask / waitCountdown）。 */
        private fun action(e: JsonElement, path: String, inEntry: Boolean = false): RuleAction? {
            val o = obj(e, path) ?: return null
            val names = o.keys.filter { !it.startsWith("_") && it !in ACTION_MODIFIERS }
            if (names.size != 1) {
                err(path, if (names.isEmpty()) "缺少动作类型" else "一个动作只能有一种类型，发现：${names.joinToString()}")
                return null
            }
            val k = names.single()
            val v = o.getValue(k)
            val p = "$path.$k"
            val optional = bool(o, OPTIONAL, "$path.$OPTIONAL") ?: false
            if (o.containsKey(OPTIONAL) && k != "tap") err("$path.$OPTIONAL", "只有 tap 动作可以是 optional")
            if (o.containsKey(EXPECT) && k != "tap") err("$path.$EXPECT", "只有 tap 动作可以带 expect")
            if (o.containsKey(TIMEOUT_S) && !o.containsKey(EXPECT)) err("$path.$TIMEOUT_S", "timeoutS 只能与 expect 一起使用")
            if (inEntry && k in ENTRY_FORBIDDEN) { err(p, "任务入口里不能用 $k"); return null }
            val before = errors.size
            val a: RuleAction? = when (k) {
                "swipeFeed" -> {
                    val so = obj(v, p) ?: return null
                    keys(so, p, setOf("profile", "dwellS"))
                    val profile = string(so, "profile", "$p.profile", required = false)
                    if (profile != null) {
                        if (profile.isBlank()) err("$p.profile", "不能为空")
                        else if (ctx.knownProfiles != null && profile !in ctx.knownProfiles) err("$p.profile", "引用了不存在的方案：$profile")
                    }
                    // 第 10 轮：内联停留区间，范围与主界面"自定义上滑间隔"一致
                    val dwell = so["dwellS"]?.let { range(it, "$p.dwellS", DWELL_MIN_S, DWELL_MAX_S) }?.let { (lo, hi) -> lo..hi }
                    RuleAction.SwipeFeed(profile, dwell)
                }
                "wait" -> range(v, p, 0.0, 3600.0)?.let { (a, b) ->
                    if (a <= 0.0) { err(p, "等待时长必须大于 0"); null } else RuleAction.Wait(a, b)
                }
                "back" -> if (!flag(v, p)) null else RuleAction.Back
                "home" -> if (!flag(v, p)) null else RuleAction.Home
                "launch" -> if (!flag(v, p)) null else RuleAction.Launch
                "finishTask" -> if (!flag(v, p)) null else RuleAction.FinishTask
                "tap" -> {
                    val sel = selector(v, p, SelUse.TAP)
                    val expect = if (o.containsKey(EXPECT)) expect(o, path) else null
                    sel?.let { RuleAction.Tap(it, optional, expect) }
                }
                "swipe" -> {
                    val so = obj(v, p) ?: return null
                    keys(so, p, setOf("dir", "distancePct"))
                    val dir = string(so, "dir", "$p.dir", required = true)?.let { d ->
                        SwipeDir.entries.firstOrNull { it.name.equals(d, ignoreCase = true) } ?: run { err("$p.dir", "应为 up / down / left / right"); null }
                    }
                    val dist = number(so, "distancePct", "$p.distancePct", 5.0, 90.0) ?: 40.0
                    dir?.let { RuleAction.Swipe(it, dist) }
                }
                "waitUntil" -> {
                    val wo = obj(v, p) ?: return null
                    keys(wo, p, setOf("cond", "timeoutS", "onTimeout"))
                    val cond = wo["cond"]?.let { condition(it, "$p.cond") } ?: run { if (wo["cond"] == null) missing("$p.cond"); null }
                    val timeout = number(wo, "timeoutS", "$p.timeoutS", 1.0, 600.0) ?: run { if (wo["timeoutS"] == null) err("$p.timeoutS", "缺少必填字段（等待必须有超时）"); null }
                    val on = string(wo, "onTimeout", "$p.onTimeout", required = false)?.let { t ->
                        ON_TIMEOUT[t] ?: run { err("$p.onTimeout", "应为 ${ON_TIMEOUT.keys.joinToString(" / ")}"); null }
                    } ?: OnTimeout.RECOVER
                    if (cond == null || timeout == null) null else RuleAction.WaitUntil(cond, timeout, on)
                }
                "waitCountdown" -> {
                    val wo = obj(v, p) ?: return null
                    keys(wo, p, setOf("textRegex", "extraS", "maxS"))
                    val re = regex(wo, "textRegex", "$p.textRegex")
                    val extra = wo["extraS"]?.let { range(it, "$p.extraS", 0.0, 60.0) }?.let { (a, b) -> a..b } ?: (1.0..3.0)
                    val max = number(wo, "maxS", "$p.maxS", 1.0, 600.0) ?: run { if (wo["maxS"] == null) err("$p.maxS", "缺少必填字段（等待必须有上限）"); null }
                    max?.let { RuleAction.WaitCountdown(re, extra, it) }
                }
                "count" -> {
                    val n = (v as? JsonPrimitive)?.takeIf { it.isString }?.content
                    when {
                        n == null -> { err(p, "应为计数器名字符串"); null }
                        !COUNTER_PATTERN.matches(n) -> { err(p, "计数器名只能包含字母、数字、点、下划线、短横线：“$n”"); null }
                        else -> { countersProduced += n; RuleAction.Count(n) }
                    }
                }
                "ifExists" -> {
                    val io = obj(v, p) ?: return null
                    keys(io, p, setOf("cond", "then", "else"))
                    val cond = io["cond"]?.let { condition(it, "$p.cond") } ?: run { if (io["cond"] == null) missing("$p.cond"); null }
                    val then = list(io, "then", "$p.then", required = true)?.mapIndexedNotNull { i, a -> action(a, "$p.then[$i]", inEntry) }
                    val otherwise = list(io, "else", "$p.else", required = false)?.mapIndexedNotNull { i, a -> action(a, "$p.else[$i]", inEntry) }.orEmpty()
                    if (then != null && then.isEmpty() && otherwise.isEmpty() && (io["then"] as? JsonArray)?.isEmpty() == true) err("$p.then", "至少需要一个动作")
                    if (cond == null || then == null) null else RuleAction.IfExists(cond, then, otherwise)
                }
                "repeat" -> {
                    val ro = obj(v, p) ?: return null
                    keys(ro, p, setOf("times", "until", "do"))
                    val times = int(ro, "times", "$p.times", required = false)?.also {
                        if (it !in 1..RuleAction.Repeat.MAX) err("$p.times", "需在 1～${RuleAction.Repeat.MAX} 之间")
                    }
                    val until = ro["until"]?.let { condition(it, "$p.until") }
                    if ((ro["times"] == null) == (ro["until"] == null)) err(p, "times 与 until 必须二选一（内部最多 ${RuleAction.Repeat.MAX} 次）")
                    val body = list(ro, "do", "$p.do", required = true)?.mapIndexedNotNull { i, a -> action(a, "$p.do[$i]", inEntry) }
                    if (body != null && body.isEmpty() && (ro["do"] as? JsonArray)?.isEmpty() == true) err("$p.do", "至少需要一个动作")
                    if (body == null) null else RuleAction.Repeat(times, until, body)
                }
                in UNSUPPORTED_ACTIONS -> { err(p, "暂不支持（第 ${UNSUPPORTED_ACTIONS[k]} 轮实现）"); null }
                else -> { err(p, "未知动作：$k"); null }
            }
            return if (errors.size > before) null else a
        }

        /** tap 的 `expect`（场景 id 或数组）+ `timeoutS`（默认 8 s）。 */
        private fun expect(o: JsonObject, path: String): TapExpect? {
            val v = o.getValue(EXPECT)
            val ids = when (v) {
                is JsonPrimitive -> if (v.isString) listOf(v.content) else null
                is JsonArray -> v.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.takeIf { l -> l.isNotEmpty() && l.none { it == null } }?.filterNotNull()
                else -> null
            }
            if (ids == null) { err("$path.$EXPECT", "应为场景 id 或非空的场景 id 数组"); return null }
            ids.forEachIndexed { i, id -> sceneRefs += "$path.$EXPECT[$i]" to id }
            val timeout = number(o, TIMEOUT_S, "$path.$TIMEOUT_S", 1.0, 120.0) ?: 8.0
            return TapExpect(ids, timeout)
        }

        /** 单个数值字段，需在 [lo]～[hi] 之间。 */
        private fun number(o: JsonObject, key: String, path: String, lo: Double, hi: Double): Double? {
            val v = o[key] ?: return null
            val d = (v as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
            if (d == null) { err(path, "应为数值"); return null }
            if (d < lo || d > hi) { err(path, "需在 ${fmt(lo)}～${fmt(hi)} 之间"); return null }
            return d
        }

        /** 无参数动作：`true` 或 `{}`。 */
        private fun flag(v: JsonElement, p: String): Boolean {
            val ok = (v as? JsonPrimitive)?.booleanOrNull == true || (v as? JsonObject)?.isEmpty() == true
            if (!ok) err(p, "应为 true 或 {}")
            return ok
        }

        // ---- 基础读取 ----

        private fun obj(e: JsonElement, path: String): JsonObject? =
            e as? JsonObject ?: run { err(path, "应为对象"); null }

        private fun keys(o: JsonObject, path: String, allowed: Set<String>, unsupported: Map<String, Int> = emptyMap()) {
            for (k in o.keys) {
                if (k.startsWith("_") || k in allowed) continue
                val p = if (path.isEmpty()) k else "$path.$k"
                val round = unsupported[k]
                if (round != null) err(p, "暂不支持（第 $round 轮实现）") else err(p, "未知字段")
            }
        }

        private fun single(o: JsonObject, path: String, what: String): String? {
            val ks = o.keys.filter { !it.startsWith("_") }
            if (ks.size != 1) {
                err(path, if (ks.isEmpty()) "缺少${what}类型" else "一个${what}只能有一种类型，发现：${ks.joinToString()}")
                return null
            }
            return ks.single()
        }

        private fun missing(path: String) = err(path, "缺少必填字段")

        private fun string(o: JsonObject, key: String, path: String, required: Boolean): String? {
            val v = o[key] ?: run { if (required) missing(path); return null }
            val p = v as? JsonPrimitive
            if (p == null || !p.isString) { err(path, "应为字符串"); return null }
            return p.content
        }

        private fun idField(o: JsonObject, key: String, path: String): String? {
            val s = string(o, key, path, required = true) ?: return null
            if (!ID_PATTERN.matches(s)) { err(path, "只能包含字母、数字、点、下划线、短横线：“$s”"); return null }
            return s
        }

        private fun int(o: JsonObject, key: String, path: String, required: Boolean): Int? {
            val v = o[key] ?: run { if (required) missing(path); return null }
            val p = v as? JsonPrimitive
            val i = if (p == null || p.isString) null else p.intOrNull
            if (i == null) err(path, "应为整数")
            return i
        }

        private fun bool(o: JsonObject, key: String, path: String): Boolean? {
            val v = o[key] ?: return null
            val p = v as? JsonPrimitive
            val b = if (p == null || p.isString) null else p.booleanOrNull
            if (b == null) err(path, "应为 true 或 false")
            return b
        }

        private fun list(o: JsonObject, key: String, path: String, required: Boolean): JsonArray? {
            val v = o[key] ?: run { if (required) missing(path); return null }
            if (v is JsonNull) { if (required) missing(path); return null }
            return v as? JsonArray ?: run { err(path, "应为数组"); null }
        }

        private fun regex(o: JsonObject, key: String, path: String): Regex? {
            val s = string(o, key, path, required = false) ?: return null
            return try {
                Regex(s)
            } catch (e: IllegalArgumentException) {
                err(path, "正则表达式无法编译：${e.message?.lineSequence()?.firstOrNull()}")
                null
            }
        }

        /** `[最小, 最大]` 或单个数（最小=最大）。 */
        private fun range(e: JsonElement, path: String, lo: Double, hi: Double): Pair<Double, Double>? {
            val nums = when (e) {
                is JsonArray -> e.map { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.doubleOrNull }
                is JsonPrimitive -> listOf(if (e.isString) null else e.doubleOrNull ?: e.longOrNull?.toDouble())
                else -> listOf(null)
            }
            if (nums.any { it == null } || nums.size !in 1..2) { err(path, "应为 [最小, 最大] 数值区间"); return null }
            val a = nums.first()!!
            val b = nums.last()!!
            if (a > b) { err(path, "最小值不能大于最大值"); return null }
            if (a < lo || b > hi) { err(path, "需在 ${fmt(lo)}～${fmt(hi)} 之间"); return null }
            return a to b
        }

        private fun fmt(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else d.toString()

        private fun duplicates(l: List<String>): Set<String> = l.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
    }
}
