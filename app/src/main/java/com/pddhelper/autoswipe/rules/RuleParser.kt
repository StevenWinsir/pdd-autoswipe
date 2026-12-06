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

    /** 下一轮才实现的字段/动作 → 对应轮次（报错信息里告诉作者）。 */
    private val UNSUPPORTED_ACTIONS = mapOf(
        "tap" to 8, "home" to 8, "launch" to 8,
        "swipe" to 9, "waitUntil" to 9, "waitCountdown" to 9, "count" to 9, "ifExists" to 9, "repeat" to 9, "finishTask" to 9,
    )
    private val ACTION_MODIFIERS = mapOf("optional" to 8, "expect" to 9, "timeoutS" to 9, "onTimeout" to 9)
    private val UNSUPPORTED_CONDITIONS = mapOf("counter" to 9, "elapsedS" to 9)
    private val UNSUPPORTED_SELECTOR = mapOf(
        "region" to 8, "sizeMaxPct" to 8, "inside" to 8, "hasChild" to 8, "nearest" to 8, "index" to 8, "point" to 8,
    )

    private class Reader(val ctx: RuleContext) {
        val errors = mutableListOf<RuleIssue>()
        val warnings = mutableListOf<RuleIssue>()

        fun err(path: String, msg: String) { errors += RuleIssue(path, msg) }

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

            o["popups"]?.let { p ->
                val arr = p as? JsonArray
                if (arr == null) err("popups", "应为数组")
                else if (arr.isNotEmpty()) err("popups", "暂不支持（第 8 轮实现弹窗拦截）")
            }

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
            val used = tasks.orEmpty().flatMap { it.scenes }.toSet()
            scenes.orEmpty().forEachIndexed { i, s ->
                if (s.id !in used) warnings += RuleIssue("scenes[$i]", "场景 ${s.id} 没有被任何任务使用")
            }

            if (errors.isNotEmpty() || schema == null || id == null || name == null || version == null ||
                packages == null || scenes == null || tasks == null
            ) return null
            return Rule(schema, id, name, version, packages, hint, defaults, tasks, scenes, recovery)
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
            keys(o, path, setOf("tickMs", "allowLandscape", "capture"))
            var d = RuleDefaults()
            o["tickMs"]?.let { t ->
                range(t, "$path.tickMs", 100.0, 10_000.0)?.let { (a, b) -> d = d.copy(tickMs = a.toLong()..b.toLong()) }
            }
            bool(o, "allowLandscape", "$path.allowLandscape")?.let { d = d.copy(allowLandscape = it) }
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
            keys(o, path, setOf("id", "name", "scenes"), unsupported = mapOf("entry" to 8, "budget" to 9))
            val id = idField(o, "id", "$path.id")
            val name = string(o, "name", "$path.name", required = false) ?: id
            val scenes = list(o, "scenes", "$path.scenes", required = true)?.mapIndexedNotNull { i, s ->
                (s as? JsonPrimitive)?.takeIf { it.isString }?.content ?: run { err("$path.scenes[$i]", "应为场景 id 字符串"); null }
            }
            if (scenes != null && scenes.isEmpty()) err("$path.scenes", "每个任务至少需要一个场景")
            if (id == null || name == null || scenes == null) return null
            return RuleTask(id, name, scenes)
        }

        private fun scene(e: JsonElement, path: String): Scene? {
            val o = obj(e, path) ?: return null
            keys(o, path, setOf("id", "priority", "allowLandscape", "match", "actions"))
            val id = idField(o, "id", "$path.id")
            val priority = int(o, "priority", "$path.priority", required = false) ?: 0
            val landscape = bool(o, "allowLandscape", "$path.allowLandscape")
            val match = o["match"]?.let { condition(it, "$path.match") }
            val actions = list(o, "actions", "$path.actions", required = true)?.mapIndexedNotNull { i, a -> action(a, "$path.actions[$i]") }
            if (actions != null && actions.isEmpty() && (o["actions"] as? JsonArray)?.isEmpty() == true) err("$path.actions", "至少需要一个动作")
            if (id == null || actions == null) return null
            if (o["match"] != null && match == null) return null
            return Scene(id, priority, landscape, match, actions)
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
                "exists" -> selector(v, p)?.let { Condition.Exists(it) }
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
                in UNSUPPORTED_CONDITIONS -> { err(p, "暂不支持（第 ${UNSUPPORTED_CONDITIONS[k]} 轮实现）"); null }
                else -> { err(p, "未知条件类型：$k"); null }
            }
        }

        private fun selector(e: JsonElement, path: String): Selector? {
            val o = obj(e, path) ?: return null
            keys(
                o, path,
                setOf("id", "text", "textAny", "textContains", "textRegex", "desc", "descRegex", "cls", "clickable", "editable", "scrollable", "preset", "any"),
                unsupported = UNSUPPORTED_SELECTOR,
            )
            if (o.containsKey("any")) err("$path.any", "暂不支持（第 8 轮实现选择器组合）")
            val before = errors.size
            val textAny = o["textAny"]?.let { v ->
                val arr = v as? JsonArray
                val l = arr?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                if (arr == null || l == null || l.size != arr.size || l.isEmpty()) { err("$path.textAny", "应为非空的字符串数组"); null } else l
            }
            val preset = string(o, "preset", "$path.preset", required = false)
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
            )
            if (preset != null) {
                when {
                    preset == "closeIcon" -> err("$path.preset", "暂不支持（第 8 轮实现“×”启发式）")
                    preset.startsWith("ocr:") -> err("$path.preset", "暂不支持（第 12 轮实现视觉兜底）")
                    preset !in ctx.knownPresets -> err("$path.preset", "未知预设：$preset（可用：${ctx.knownPresets.joinToString()}）")
                    preset.startsWith("learned:") && s.copy(preset = null) != Selector() ->
                        err("$path.preset", "learned: 是页面级判断，不能与其他选择器字段组合")
                }
            }
            if (errors.size > before) return null
            if (s.isEmpty && o.keys.none { it in UNSUPPORTED_SELECTOR || it == "any" }) { err(path, "空选择器：至少需要一个条件字段"); return null }
            return if (s.isEmpty) null else s
        }

        private fun action(e: JsonElement, path: String): RuleAction? {
            val o = obj(e, path) ?: return null
            for (k in o.keys) {
                if (k.startsWith("_")) continue
                ACTION_MODIFIERS[k]?.let { err("$path.$k", "暂不支持（第 $it 轮实现）") }
            }
            val names = o.keys.filter { !it.startsWith("_") && it !in ACTION_MODIFIERS }
            if (names.size != 1) {
                err(path, if (names.isEmpty()) "缺少动作类型" else "一个动作只能有一种类型，发现：${names.joinToString()}")
                return null
            }
            val k = names.single()
            val v = o.getValue(k)
            val p = "$path.$k"
            return when (k) {
                "swipeFeed" -> {
                    val so = obj(v, p) ?: return null
                    keys(so, p, setOf("profile"), unsupported = mapOf("dwellS" to 9))
                    val profile = string(so, "profile", "$p.profile", required = false)
                    if (profile != null) {
                        if (profile.isBlank()) err("$p.profile", "不能为空")
                        else if (ctx.knownProfiles != null && profile !in ctx.knownProfiles) err("$p.profile", "引用了不存在的方案：$profile")
                    }
                    RuleAction.SwipeFeed(profile)
                }
                "wait" -> range(v, p, 0.0, 3600.0)?.let { (a, b) ->
                    if (a <= 0.0) { err(p, "等待时长必须大于 0"); null } else RuleAction.Wait(a, b)
                }
                "back" -> {
                    val ok = (v as? JsonPrimitive)?.booleanOrNull == true || (v as? JsonObject)?.isEmpty() == true
                    if (!ok) { err(p, "应为 true 或 {}"); null } else RuleAction.Back
                }
                in UNSUPPORTED_ACTIONS -> { err(p, "暂不支持（第 ${UNSUPPORTED_ACTIONS[k]} 轮实现）"); null }
                else -> { err(p, "未知动作：$k"); null }
            }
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
