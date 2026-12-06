package com.pddhelper.autoswipe.tools

import com.pddhelper.autoswipe.rules.Condition
import com.pddhelper.autoswipe.rules.Selector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 规则片段的 JSON 写出（第 10 轮，规则生产工具用）：把选择器/条件写回规则文件格式（2.4），
 * 与 [com.pddhelper.autoswipe.rules.RuleParser] 读入的格式互逆（有单测保证"写出 → 解析"得到同一个选择器）。
 */
object SelectorJson {
    private val compact = Json { prettyPrint = false }
    private val pretty = Json { prettyPrint = true }

    fun encode(s: Selector): JsonObject = buildJsonObject {
        s.any?.let { put("any", JsonArray(it.map(::encode))); return@buildJsonObject }
        s.id?.let { put("id", it) }
        s.text?.let { put("text", it) }
        s.textAny?.let { l -> put("textAny", JsonArray(l.map { JsonPrimitive(it) })) }
        s.textContains?.let { put("textContains", it) }
        s.textRegex?.let { put("textRegex", it.pattern) }
        s.desc?.let { put("desc", it) }
        s.descRegex?.let { put("descRegex", it.pattern) }
        s.cls?.let { put("cls", it) }
        s.clickable?.let { put("clickable", it) }
        s.editable?.let { put("editable", it) }
        s.scrollable?.let { put("scrollable", it) }
        s.preset?.let { put("preset", it) }
        s.region?.let { r -> put("region", nums(r.left, r.top, r.right, r.bottom)) }
        s.sizeMaxPct?.let { put("sizeMaxPct", num(it)) }
        s.inside?.let { put("inside", encode(it)) }
        s.hasChild?.let { put("hasChild", encode(it)) }
        s.nearest?.let { put("nearest", encode(it)) }
        s.index?.let { put("index", it) }
        s.point?.let { p -> put("point", nums(p.x, p.y)) }
    }

    fun encode(c: Condition): JsonObject = when (c) {
        is Condition.All -> buildJsonObject { put("all", JsonArray(c.items.map(::encode))) }
        is Condition.AnyOf -> buildJsonObject { put("any", JsonArray(c.items.map(::encode))) }
        is Condition.Not -> buildJsonObject { put("not", encode(c.item)) }
        is Condition.Exists -> buildJsonObject { put("exists", encode(c.selector)) }
        is Condition.Activity -> buildJsonObject { put("activity", c.pattern) }
        is Condition.Setting -> buildJsonObject { put("setting", c.name) }
        is Condition.Counter -> buildJsonObject {
            put("counter", buildJsonObject { put("name", c.name); c.lt?.let { put("lt", it) }; c.gte?.let { put("gte", it) } })
        }
        is Condition.ElapsedS -> buildJsonObject {
            put("elapsedS", buildJsonObject { c.gte?.let { put("gte", num(it)) }; c.lt?.let { put("lt", num(it)) } })
        }
    }

    /** 单行 JSON（复制到剪贴板、粘进规则用）。 */
    fun toText(e: JsonElement): String = compact.encodeToString(JsonElement.serializer(), e)

    /** 缩进格式（规则草稿）。 */
    fun toPrettyText(e: JsonElement): String = pretty.encodeToString(JsonElement.serializer(), e)

    /** 整数值写成整数（`[60, 0, 100, 30]` 而不是 `60.0`），其余保留一位小数。 */
    fun num(d: Double): JsonPrimitive =
        if (d == Math.rint(d) && kotlin.math.abs(d) < 1e9) JsonPrimitive(d.toLong()) else JsonPrimitive(Math.round(d * 10) / 10.0)

    private fun nums(vararg d: Double) = buildJsonArray { d.forEach { add(num(it)) } }
}
