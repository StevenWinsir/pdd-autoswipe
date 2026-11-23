package com.pddhelper.autoswipe.data

import com.pddhelper.autoswipe.engine.gesture.DoubleRange
import com.pddhelper.autoswipe.engine.gesture.GestureParams
import com.pddhelper.autoswipe.engine.gesture.GestureParamsValidator
import com.pddhelper.autoswipe.engine.gesture.Handedness
import com.pddhelper.autoswipe.engine.gesture.ParamError
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParams
import com.pddhelper.autoswipe.engine.scheduler.SchedulerParamsValidator

/**
 * 一套参数方案（2.8）：手势参数 + 调度参数 + 名称。内置模板 [builtIn] = true 且只读，
 * 要修改必须先复制。调试用的固定种子不属于方案（见 [SchedulerParams.debugSeed]）。
 */
data class ParamProfile(
    val id: String,
    val name: String,
    val gesture: GestureParams = GestureParams(),
    val scheduler: SchedulerParams = SchedulerParams(),
    val builtIn: Boolean = false,
)

/** 内置三套只读模板（2.8）。「佛系」即交接书 1.5 的参考默认值，是首次使用的默认方案。 */
object ProfileTemplates {
    const val FAST_ID = "builtin_fast"
    const val RELAXED_ID = "builtin_relaxed"
    const val IMMERSIVE_ID = "builtin_immersive"
    const val DEFAULT_ID = RELAXED_ID

    val fast = ParamProfile(
        id = FAST_ID, name = "快速", builtIn = true,
        gesture = GestureParams(durationMs = DoubleRange(150.0, 420.0)),
        scheduler = SchedulerParams(
            // 每次上滑间隔 1～3 秒；不设长停留（会破坏 1～3 秒的节奏），回看/补滑本身也很短
            dwellMinS = 1.0, dwellMeanS = 2.0, dwellMaxS = 3.0,
            revisitProb = 2.0, longDwellProb = 0.0, shortSwipeProb = 3.0,
            sessionMin = DoubleRange(20.0, 40.0), restMin = DoubleRange(1.0, 3.0),
        ),
    )
    val relaxed = ParamProfile(id = RELAXED_ID, name = "佛系", builtIn = true)
    val immersive = ParamProfile(
        id = IMMERSIVE_ID, name = "沉浸", builtIn = true,
        gesture = GestureParams(durationMs = DoubleRange(250.0, 650.0)),
        scheduler = SchedulerParams(
            dwellMinS = 6.0, dwellMeanS = 18.0, dwellMaxS = 90.0,
            revisitProb = 5.0, longDwellProb = 8.0, shortSwipeProb = 3.0,
            longDwellS = DoubleRange(40.0, 120.0),
            sessionMin = DoubleRange(10.0, 20.0), restMin = DoubleRange(3.0, 8.0),
        ),
    )

    val all: List<ParamProfile> = listOf(fast, relaxed, immersive)
}

object ProfileValidator {
    const val MAX_NAME_LENGTH = 20

    /** 整套方案的校验：手势 + 调度 + 名称。错误带字段名，设置页据此提示"哪一项错了"。 */
    fun validate(p: ParamProfile): List<ParamError> =
        validateName(p.name) + GestureParamsValidator.validate(p.gesture) + SchedulerParamsValidator.validate(p.scheduler)

    fun validateName(name: String): List<ParamError> = when {
        name.isBlank() -> listOf(ParamError("name", "方案名称不能为空"))
        name.trim().length > MAX_NAME_LENGTH -> listOf(ParamError("name", "方案名称不能超过 $MAX_NAME_LENGTH 个字"))
        name.any { it.isISOControl() } -> listOf(ParamError("name", "方案名称不能包含换行或控制字符"))
        else -> emptyList()
    }
}

/**
 * 方案集合的状态：只存用户自建方案（内置模板由代码提供）+ 默认方案 id。
 * 所有操作都是纯函数，返回新状态或失败原因，便于单元测试。
 */
data class ProfilesState(
    val custom: List<ParamProfile> = emptyList(),
    val defaultId: String = ProfileTemplates.DEFAULT_ID,
) {
    val all: List<ParamProfile> get() = ProfileTemplates.all + custom

    fun find(id: String?): ParamProfile? = all.firstOrNull { it.id == id }

    /** 默认方案；默认 id 失效（被删等）时回落到「佛系」。 */
    val default: ParamProfile get() = find(defaultId) ?: ProfileTemplates.relaxed
}

sealed interface ProfileOpResult {
    data class Ok(val state: ProfilesState, val profile: ParamProfile? = null) : ProfileOpResult
    data class Fail(val message: String) : ProfileOpResult
}

object ProfileOps {
    /** 复制：新方案可编辑，名称自动加"副本"并避开重名。 */
    fun copy(state: ProfilesState, sourceId: String, newId: String): ProfileOpResult {
        val src = state.find(sourceId) ?: return ProfileOpResult.Fail("找不到要复制的方案")
        val copy = src.copy(id = newId, name = uniqueName(state, "${src.name} 副本"), builtIn = false)
        return ProfileOpResult.Ok(state.copy(custom = state.custom + copy), copy)
    }

    fun rename(state: ProfilesState, id: String, name: String): ProfileOpResult {
        val p = state.find(id) ?: return ProfileOpResult.Fail("找不到方案")
        if (p.builtIn) return ProfileOpResult.Fail("内置模板是只读的，请先复制")
        val n = name.trim()
        ProfileValidator.validateName(n).firstOrNull()?.let { return ProfileOpResult.Fail(it.message) }
        if (state.all.any { it.id != id && it.name == n }) return ProfileOpResult.Fail("已有同名方案")
        val updated = p.copy(name = n)
        return ProfileOpResult.Ok(state.replace(updated), updated)
    }

    /** 保存编辑：先校验，非法则拒绝并返回具体哪一项错了。内置模板不可保存。 */
    fun save(state: ProfilesState, profile: ParamProfile): ProfileOpResult {
        val existing = state.find(profile.id) ?: return ProfileOpResult.Fail("找不到方案")
        if (existing.builtIn) return ProfileOpResult.Fail("内置模板是只读的，请先复制")
        val fixed = profile.copy(
            name = profile.name.trim(),
            builtIn = false,
            gesture = profile.gesture.withCenterClamped(),
        )
        ProfileValidator.validate(fixed).firstOrNull()?.let { return ProfileOpResult.Fail(it.message) }
        if (state.all.any { it.id != fixed.id && it.name == fixed.name }) return ProfileOpResult.Fail("已有同名方案")
        return ProfileOpResult.Ok(state.replace(fixed), fixed)
    }

    /** 删除：内置模板不可删；删掉默认方案时默认回落到「佛系」。 */
    fun delete(state: ProfilesState, id: String): ProfileOpResult {
        val p = state.find(id) ?: return ProfileOpResult.Fail("找不到方案")
        if (p.builtIn) return ProfileOpResult.Fail("内置模板不能删除")
        val next = state.copy(
            custom = state.custom.filterNot { it.id == id },
            defaultId = if (state.defaultId == id) ProfileTemplates.DEFAULT_ID else state.defaultId,
        )
        return ProfileOpResult.Ok(next)
    }

    fun setDefault(state: ProfilesState, id: String): ProfileOpResult {
        if (state.find(id) == null) return ProfileOpResult.Fail("找不到方案")
        return ProfileOpResult.Ok(state.copy(defaultId = id))
    }

    private fun ProfilesState.replace(p: ParamProfile) = copy(custom = custom.map { if (it.id == p.id) p else it })

    private fun uniqueName(state: ProfilesState, base: String): String {
        val taken = state.all.map { it.name }.toSet()
        if (base !in taken) return base
        var i = 2
        while ("$base $i" in taken) i++
        return "$base $i"
    }

    /** 起点 X 中心必须落在起点 X 范围内；用户拖动范围时自动夹紧，免得为这点小事报错。 */
    fun GestureParams.withCenterClamped(): GestureParams =
        if (startX.min <= startX.max) copy(startXCenter = startXCenter.coerceIn(startX.min, startX.max)) else this
}

/** 方案 ⇄ 文本（DataStore 里存一个字符串）。纯逻辑，缺失/损坏的字段回落到默认值。 */
object ProfileCodec {
    private const val SEPARATOR = "---"

    fun encode(list: List<ParamProfile>): String = list.joinToString("\n$SEPARATOR\n") { encodeOne(it) }

    fun decode(text: String?): List<ParamProfile> {
        if (text.isNullOrBlank()) return emptyList()
        return text.split("\n$SEPARATOR\n").mapNotNull { runCatching { decodeOne(it) }.getOrNull() }
            .filter { it.id.isNotBlank() && ProfileValidator.validateName(it.name).isEmpty() }
    }

    private fun encodeOne(p: ParamProfile): String {
        val g = p.gesture
        val s = p.scheduler
        val m = linkedMapOf<String, Any>(
            "id" to p.id, "name" to p.name,
            "sx0" to g.startX.min, "sx1" to g.startX.max, "sxc" to g.startXCenter,
            "sy0" to g.startY.min, "sy1" to g.startY.max, "ey0" to g.endY.min, "ey1" to g.endY.max,
            "minDist" to g.minDistance, "lat0" to g.lateralOffset.min, "lat1" to g.lateralOffset.max,
            "cur0" to g.curvature.min, "cur1" to g.curvature.max, "dur0" to g.durationMs.min, "dur1" to g.durationMs.max,
            "hand" to g.handedness.name, "edge" to g.edgeMargin,
            "dMin" to s.dwellMinS, "dMean" to s.dwellMeanS, "dMax" to s.dwellMaxS,
            "pRev" to s.revisitProb, "pLong" to s.longDwellProb, "pShort" to s.shortSwipeProb,
            "ld0" to s.longDwellS.min, "ld1" to s.longDwellS.max,
            "rp0" to s.revisitPauseS.min, "rp1" to s.revisitPauseS.max,
            "sr0" to s.shortRetryDelayS.min, "sr1" to s.shortRetryDelayS.max,
            "sd0" to s.shortSwipeDistance.min, "sd1" to s.shortSwipeDistance.max,
            "se0" to s.sessionMin.min, "se1" to s.sessionMin.max,
            "re0" to s.restMin.min, "re1" to s.restMin.max, "total" to s.totalLimitMin,
        )
        return m.entries.joinToString("\n") { "${it.key}=${it.value}" }
    }

    private fun decodeOne(block: String): ParamProfile {
        val m = block.lines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
        fun d(k: String, def: Double) = m[k]?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: def
        val g0 = GestureParams()
        val s0 = SchedulerParams()
        fun r(k0: String, k1: String, def: DoubleRange) = DoubleRange(d(k0, def.min), d(k1, def.max))
        val gesture = GestureParams(
            startX = r("sx0", "sx1", g0.startX), startXCenter = d("sxc", g0.startXCenter),
            startY = r("sy0", "sy1", g0.startY), endY = r("ey0", "ey1", g0.endY),
            minDistance = d("minDist", g0.minDistance), lateralOffset = r("lat0", "lat1", g0.lateralOffset),
            curvature = r("cur0", "cur1", g0.curvature), durationMs = r("dur0", "dur1", g0.durationMs),
            handedness = runCatching { Handedness.valueOf(m["hand"] ?: "") }.getOrDefault(g0.handedness),
            edgeMargin = d("edge", g0.edgeMargin),
        )
        val scheduler = SchedulerParams(
            dwellMinS = d("dMin", s0.dwellMinS), dwellMeanS = d("dMean", s0.dwellMeanS), dwellMaxS = d("dMax", s0.dwellMaxS),
            revisitProb = d("pRev", s0.revisitProb), longDwellProb = d("pLong", s0.longDwellProb), shortSwipeProb = d("pShort", s0.shortSwipeProb),
            longDwellS = r("ld0", "ld1", s0.longDwellS), revisitPauseS = r("rp0", "rp1", s0.revisitPauseS),
            shortRetryDelayS = r("sr0", "sr1", s0.shortRetryDelayS), shortSwipeDistance = r("sd0", "sd1", s0.shortSwipeDistance),
            sessionMin = r("se0", "se1", s0.sessionMin), restMin = r("re0", "re1", s0.restMin),
            totalLimitMin = d("total", s0.totalLimitMin),
        )
        return ParamProfile(id = m["id"].orEmpty(), name = m["name"].orEmpty(), gesture = gesture, scheduler = scheduler)
    }
}
