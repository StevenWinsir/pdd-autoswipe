package com.pddhelper.autoswipe.automation.perception

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import com.pddhelper.autoswipe.vision.OcrLine
import com.pddhelper.autoswipe.vision.VisionFrame

/**
 * 快照的 JSON 格式（第 7 轮）：测试夹具 `src/test/resources/fixtures/<规则id>/<场景>_<序号>.json` 用它，
 * 第 10 轮的"场景采样导出"也会写同一格式，采样文件放进测试目录即可直接当夹具。
 *
 * ```
 * { "format": 1, "foregroundPackage": "…", "activity": "…", "screen": [w, h],
 *   "windows": [ { "id": 1, "type": 1, "layer": 0, "pkg": "…", "active": true, "bounds": [l,t,r,b],
 *                  "root": { "cls": "…", "id": "…", "text": "…", "desc": "…", "bounds": [l,t,r,b],
 *                            "flags": "CSEH", "children": [ … ] } } ] }
 * ```
 * flags：C=可点击，S=可滚动，E=可编辑，H=不可见。节点路径在读取时重新计算。
 *
 * 第 12 轮：可选字段 `"ocr": [ { "text": "…", "bounds": [l,t,r,b], "elements": [ 同结构 ] } ]`——采样时做过 OCR
 * （采样附带截图）才有；夹具里有这个字段时，快照的 OCR 结果就是它（`ocr:` 选择器、安全闸门的视觉检查可直接单测）。
 * 没有这个字段 = 没有截图（视觉不可用）。格式号不变，旧版本读到会忽略它。
 */
object SnapshotJson {
    const val FORMAT = 1

    private val json = Json { prettyPrint = true }

    fun encode(snapshot: ScreenSnapshot, limits: CaptureLimits = CaptureLimits.DEFAULT): String {
        val cap = snapshot.windows(limits)
        val obj = buildJsonObject {
            put("format", FORMAT)
            snapshot.foregroundPackage?.let { put("foregroundPackage", it) }
            snapshot.activity?.let { put("activity", it) }
            put("screen", buildJsonArray { add(JsonPrimitive(snapshot.screenWidth)); add(JsonPrimitive(snapshot.screenHeight)) })
            put("windows", JsonArray(cap.windows.map(::window)))
            snapshot.loadedFrame?.takeIf { it.ocrLoaded }?.ocr()?.let { r -> put("ocr", JsonArray(r.lines.map(::ocrLine))) }
        }
        return json.encodeToString(JsonElement.serializer(), obj)
    }

    /** @throws IllegalArgumentException 格式不对（夹具写错应让测试直接失败）。 */
    fun decode(text: String): ScreenSnapshot {
        val o = Json.parseToJsonElement(text).jsonObject
        val format = o["format"]?.jsonPrimitive?.int ?: 0
        require(format == FORMAT) { "不支持的快照格式：$format" }
        val screen = o["screen"]?.jsonArray?.map { it.jsonPrimitive.int } ?: listOf(0, 0)
        val windows = o["windows"]?.jsonArray?.map { readWindow(it.jsonObject) } ?: emptyList()
        val w = screen.getOrElse(0) { 0 }
        val h = screen.getOrElse(1) { 0 }
        val frame = o["ocr"]?.jsonArray?.let { arr -> VisionFrame.of(w, h, arr.map { readOcr(it.jsonObject) }) }
        return ScreenSnapshot.of(
            foregroundPackage = o.str("foregroundPackage"),
            windows = windows,
            activity = o.str("activity"),
            screenWidth = w,
            screenHeight = h,
            frame = frame,
        )
    }

    private fun ocrLine(l: OcrLine): JsonObject = buildJsonObject {
        put("text", l.text)
        put("bounds", bounds(l.left, l.top, l.right, l.bottom))
        if (l.elements.isNotEmpty()) put("elements", JsonArray(l.elements.map(::ocrLine)))
    }

    private fun readOcr(o: JsonObject): OcrLine {
        val b = o.bounds()
        return OcrLine(
            text = o.str("text") ?: "",
            left = b[0], top = b[1], right = b[2], bottom = b[3],
            elements = o["elements"]?.jsonArray?.map { readOcr(it.jsonObject) } ?: emptyList(),
        )
    }

    private fun window(w: UiWindow): JsonObject = buildJsonObject {
        put("id", w.id)
        put("type", w.type)
        put("layer", w.layer)
        w.pkg?.let { put("pkg", it) }
        put("active", w.active)
        put("bounds", bounds(w.left, w.top, w.right, w.bottom))
        w.root?.let { put("root", node(it)) }
    }

    private fun node(n: UiNode): JsonObject = buildJsonObject {
        n.className?.let { put("cls", it) }
        n.viewId?.let { put("id", it) }
        n.text?.let { put("text", it) }
        n.desc?.let { put("desc", it) }
        put("bounds", bounds(n.left, n.top, n.right, n.bottom))
        val flags = buildString {
            if (n.clickable) append('C'); if (n.scrollable) append('S'); if (n.editable) append('E'); if (!n.visible) append('H')
        }
        if (flags.isNotEmpty()) put("flags", flags)
        if (n.children.isNotEmpty()) put("children", JsonArray(n.children.map(::node)))
    }

    private fun bounds(l: Int, t: Int, r: Int, b: Int) =
        buildJsonArray { add(JsonPrimitive(l)); add(JsonPrimitive(t)); add(JsonPrimitive(r)); add(JsonPrimitive(b)) }

    private fun readWindow(o: JsonObject): UiWindow {
        val b = o.bounds()
        return UiWindow(
            id = o["id"]?.jsonPrimitive?.int ?: 0,
            type = o["type"]?.jsonPrimitive?.int ?: UiWindow.TYPE_APPLICATION,
            layer = o["layer"]?.jsonPrimitive?.int ?: 0,
            pkg = o.str("pkg"),
            active = o["active"]?.jsonPrimitive?.contentOrNull == "true",
            left = b[0], top = b[1], right = b[2], bottom = b[3],
            root = o["root"]?.jsonObject?.let { readNode(it, "0") },
        )
    }

    private fun readNode(o: JsonObject, path: String): UiNode {
        val b = o.bounds()
        val flags = o.str("flags") ?: ""
        return UiNode(
            className = o.str("cls"),
            viewId = o.str("id"),
            text = o.str("text"),
            desc = o.str("desc"),
            left = b[0], top = b[1], right = b[2], bottom = b[3],
            clickable = 'C' in flags,
            scrollable = 'S' in flags,
            editable = 'E' in flags,
            visible = 'H' !in flags,
            path = path,
            children = o["children"]?.jsonArray?.mapIndexed { i, c -> readNode(c.jsonObject, "$path/$i") } ?: emptyList(),
        )
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.bounds(): List<Int> {
        val l = this["bounds"]?.jsonArray?.map { it.jsonPrimitive.int } ?: emptyList()
        require(l.isEmpty() || l.size == 4) { "bounds 必须是 4 个整数" }
        return if (l.isEmpty()) listOf(0, 0, 0, 0) else l
    }
}
