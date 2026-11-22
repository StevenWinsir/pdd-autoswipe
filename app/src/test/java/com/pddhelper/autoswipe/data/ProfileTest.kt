package com.pddhelper.autoswipe.data

import com.pddhelper.autoswipe.engine.gesture.DoubleRange
import com.pddhelper.autoswipe.engine.gesture.Handedness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileTest {
    private fun ok(r: ProfileOpResult) = (r as ProfileOpResult.Ok)
    private fun fail(r: ProfileOpResult) = (r as ProfileOpResult.Fail).message
    private val empty = ProfilesState()

    @Test fun `three builtin templates exist, are read only and valid`() {
        assertEquals(listOf("快速", "佛系", "沉浸"), ProfileTemplates.all.map { it.name })
        for (p in ProfileTemplates.all) {
            assertTrue(p.builtIn)
            assertEquals("${p.name}: ${ProfileValidator.validate(p)}", emptyList<Any>(), ProfileValidator.validate(p))
        }
        assertEquals(ProfileTemplates.relaxed, empty.default)
    }

    @Test fun `copy makes editable duplicate with unique name`() {
        val a = ok(ProfileOps.copy(empty, ProfileTemplates.FAST_ID, "u1"))
        assertEquals("快速 副本", a.profile!!.name)
        assertFalse(a.profile!!.builtIn)
        val b = ok(ProfileOps.copy(a.state, ProfileTemplates.FAST_ID, "u2"))
        assertEquals("快速 副本 2", b.profile!!.name)
        assertEquals(2, b.state.custom.size)
        assertEquals(a.profile!!.scheduler, ProfileTemplates.fast.scheduler)
    }

    @Test fun `builtin cannot be renamed saved or deleted`() {
        assertTrue(fail(ProfileOps.rename(empty, ProfileTemplates.FAST_ID, "x")).contains("只读"))
        assertTrue(fail(ProfileOps.save(empty, ProfileTemplates.fast)).contains("只读"))
        assertTrue(fail(ProfileOps.delete(empty, ProfileTemplates.FAST_ID)).contains("不能删除"))
    }

    @Test fun `rename validates and rejects duplicates`() {
        val s = ok(ProfileOps.copy(empty, ProfileTemplates.FAST_ID, "u1")).state
        assertEquals("我的", ok(ProfileOps.rename(s, "u1", "  我的 ")).profile!!.name)
        assertTrue(fail(ProfileOps.rename(s, "u1", "")).contains("不能为空"))
        assertTrue(fail(ProfileOps.rename(s, "u1", "佛系")).contains("同名"))
        assertTrue(fail(ProfileOps.rename(s, "u1", "a".repeat(21))).contains("不能超过"))
        assertTrue(fail(ProfileOps.rename(s, "u1", "a\nb")).contains("控制字符"))
    }

    @Test fun `delete default falls back to relaxed`() {
        var s = ok(ProfileOps.copy(empty, ProfileTemplates.FAST_ID, "u1")).state
        s = ok(ProfileOps.setDefault(s, "u1")).state
        assertEquals("u1", s.default.id)
        s = ok(ProfileOps.delete(s, "u1")).state
        assertEquals(ProfileTemplates.RELAXED_ID, s.defaultId)
        assertTrue(s.custom.isEmpty())
        assertEquals(ProfileTemplates.relaxed, s.default)
    }

    @Test fun `set default rejects unknown id`() {
        assertEquals("找不到方案", fail(ProfileOps.setDefault(empty, "nope")))
    }

    @Test fun `save rejects min greater than max and names the field`() {
        val s = ok(ProfileOps.copy(empty, ProfileTemplates.RELAXED_ID, "u1")).state
        val p = s.find("u1")!!
        val bad = p.copy(gesture = p.gesture.copy(durationMs = DoubleRange(600.0, 300.0)))
        assertEquals(listOf("durationMs"), ProfileValidator.validate(bad).map { it.field })
        assertTrue(fail(ProfileOps.save(s, bad)).contains("滑动时长"))
        // 失败时状态不变
        assertEquals(p, s.find("u1"))
    }

    @Test fun `validator reports each bad field separately`() {
        val p = ProfileTemplates.relaxed.copy(
            scheduler = ProfileTemplates.relaxed.scheduler.copy(dwellMinS = 20.0, dwellMeanS = 9.0, revisitProb = 10.0, longDwellProb = 10.0, shortSwipeProb = 5.0),
            gesture = ProfileTemplates.relaxed.gesture.copy(startY = DoubleRange(40.0, 45.0), endY = DoubleRange(30.0, 35.0)),
        )
        val fields = ProfileValidator.validate(p).map { it.field }
        assertTrue("dwellMeanS" in fields)
        assertTrue("totalProb" in fields)
        assertTrue("minDistance" in fields) // 起终点距离过短
    }

    @Test fun `mean outside min max is rejected`() {
        val s = ProfileTemplates.relaxed.scheduler
        assertTrue(ProfileValidator.validate(ProfileTemplates.relaxed.copy(scheduler = s.copy(dwellMeanS = 60.0))).any { it.field == "dwellMeanS" })
        assertTrue(ProfileValidator.validate(ProfileTemplates.relaxed.copy(scheduler = s.copy(dwellMeanS = 1.0))).any { it.field == "dwellMeanS" })
    }

    @Test fun `save clamps start x center into range`() {
        val s = ok(ProfileOps.copy(empty, ProfileTemplates.RELAXED_ID, "u1")).state
        val p = s.find("u1")!!
        val edited = p.copy(gesture = p.gesture.copy(startX = DoubleRange(30.0, 40.0)))
        val saved = ok(ProfileOps.save(s, edited)).profile!!
        assertEquals(40.0, saved.gesture.startXCenter, 1e-9)
    }

    @Test fun `codec round trips and survives garbage`() {
        val s = ok(ProfileOps.copy(empty, ProfileTemplates.IMMERSIVE_ID, "u1")).state
        val p = s.find("u1")!!.let { it.copy(gesture = it.gesture.copy(handedness = Handedness.LEFT, curvature = DoubleRange(1.5, 7.25))) }
        val q = ParamProfile("u2", "名称=含等号", scheduler = p.scheduler.copy(totalLimitMin = 77.5))
        val decoded = ProfileCodec.decode(ProfileCodec.encode(listOf(p, q)))
        assertEquals(listOf(p, q), decoded)
        assertEquals(emptyList<ParamProfile>(), ProfileCodec.decode(null))
        assertEquals(emptyList<ParamProfile>(), ProfileCodec.decode("garbage\n\n==="))
        // 缺失字段回落默认值，不崩
        val partial = ProfileCodec.decode("id=u9\nname=半截\nsx0=abc")
        assertEquals(1, partial.size)
        assertEquals(35.0, partial[0].gesture.startX.min, 1e-9)
    }

    @Test fun `unknown active id falls back`() {
        assertNull(empty.find("zzz"))
        assertEquals(ProfileTemplates.RELAXED_ID, ProfilesState(defaultId = "gone").default.id)
    }
}
