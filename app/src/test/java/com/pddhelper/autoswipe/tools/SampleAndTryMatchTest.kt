package com.pddhelper.autoswipe.tools

import com.pddhelper.autoswipe.automation.EngineTestKit
import com.pddhelper.autoswipe.automation.FakeApp.Companion.page
import com.pddhelper.autoswipe.automation.FakeApp.Companion.row
import com.pddhelper.autoswipe.automation.FakeApp.Companion.text
import com.pddhelper.autoswipe.automation.perception.SnapshotFingerprint
import com.pddhelper.autoswipe.automation.perception.SnapshotJson
import com.pddhelper.autoswipe.automation.UiKit
import com.pddhelper.autoswipe.automation.scene.SceneMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 场景采样（第 10 轮验收："采样文件放进测试资源目录后，夹具测试可以直接读取，无需转换"）与"试匹配"。
 */
class SampleAndTryMatchTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `a sample saved by the sampler is read by the fixture loader unchanged and recognised as the scene in its name`() {
        val rules = EngineTestKit.builtinRules()
        for ((dir, file, snap) in ToolTestKit.allFixtures()) {
            val rule = rules.byId(dir) ?: continue
            // 采样 = SnapshotJson.encode（SceneSamples.save 写的就是它），放进 fixtures/<规则id>/<场景>_<n>.json
            val folder = tmp.newFolder("fixtures-$dir-$file", dir)
            val name = SampleNaming.nextName(SampleNaming.sceneOf(file), folder.list().orEmpty().toList())
            val f = java.io.File(folder, name).apply { writeText(SnapshotJson.encode(snap, rule.defaults.capture)) }
            val back = EngineTestKit.loadFixture(f)
            assertEquals("$dir/$file 往返后内容一致", SnapshotFingerprint.of(snap.windows().windows), SnapshotFingerprint.of(back.windows().windows))
            assertEquals(snap.foregroundPackage, back.foregroundPackage)
            assertEquals(snap.activity, back.activity)
            val r = SampleCheck.check(rule, name, back, EngineTestKit.env(rule))
            assertTrue("$dir/$name：${r}", r.pass)
            assertEquals(SampleCheck.expectedScene(file), r.expected)
        }
    }

    @Test
    fun `sample names follow the fixture convention`() {
        assertEquals("task_center_1.json", SampleNaming.nextName("task_center", emptyList()))
        assertEquals("task_center_3.json", SampleNaming.nextName("task_center", listOf("task_center_1.json", "task_center_2.json")))
        assertEquals("ad_done", SampleNaming.sceneOf("ad_done_12.json"))
        assertEquals("ad_done", SampleNaming.sceneOf("ad_done.json"))
        assertEquals("none", SampleNaming.sceneOf("none_1.json"))
        assertNull(SampleCheck.expectedScene("none_2.json"))
        assertEquals("etc_passwd", SampleNaming.sanitize("../../etc/passwd"))
        assertFalse("不能逃出目录", '/' in SampleNaming.sanitize("../../etc/passwd"))
        assertEquals("builtin.douyin_lite", SampleNaming.group("builtin.douyin_lite", "com.ss.android.ugc.aweme.lite"))
        assertEquals("com.example.app", SampleNaming.group(null, "com.example.app"))
        assertEquals("scene", SampleNaming.sanitize("  "))
        assertEquals("非 ASCII 场景名退回默认", "scene", SampleNaming.sanitize("看广告"))
    }

    @Test
    fun `try match reports hit or miss, the control a tap would hit, and what the safety gate would block`() {
        val rule = EngineTestKit.builtinRules().byId("builtin.douyin_lite")!!
        val env = EngineTestKit.env(rule)
        val center = UiKit.snap(
            UiKit.window(page(text("日常任务", intArrayOf(40, 700, 400, 780)), row(820, "看广告赚金币", "去领取")), pkg = "com.ss.android.ugc.aweme.lite"),
            fg = "com.ss.android.ugc.aweme.lite",
        )
        val hit = TryMatch.run(rule, "task_center", center, env)!!
        assertTrue(hit.foregroundOk)
        assertTrue(hit.matched)
        assertEquals("task_center", hit.engineScene)
        assertEquals("“去领取”", hit.taps.single().hit)
        assertNull(hit.taps.single().blocked)
        assertNotNull(hit.taps.single().bounds)
        assertTrue(hit.summary(), hit.summary().startsWith("场景 task_center：命中"))

        val miss = TryMatch.run(rule, "ad_done", center, env)!!
        assertFalse(miss.matched)
        assertTrue(miss.summary(), "未命中" in miss.summary() && "引擎会认成：task_center" in miss.summary())

        // "去领取"旁边是"下载App领金币"：安全闸门会拦，试匹配要说出来（但不会点）
        val trap = UiKit.snap(
            UiKit.window(page(text("日常任务", intArrayOf(40, 700, 400, 780)), text("看广告赚金币", intArrayOf(40, 1500, 600, 1560)),
                row(820, "下载App领金币", "去领取")), pkg = "com.ss.android.ugc.aweme.lite"),
            fg = "com.ss.android.ugc.aweme.lite",
        )
        val blocked = TryMatch.run(rule, "task_center", trap, env)!!
        assertNotNull(blocked.taps.single().blocked)
        assertTrue(blocked.summary(), "安全闸门会拦截" in blocked.summary())

        val elsewhere = TryMatch.run(rule, "task_center", UiKit.snap(page(text("日常任务", intArrayOf(0, 0, 10, 10))), fg = "com.other"), env)!!
        assertFalse(elsewhere.foregroundOk)
        assertTrue(elsewhere.summary().startsWith("前台是 com.other"))
        assertNull(TryMatch.run(rule, "nope", center, env))
        assertEquals("task_center", SceneMatcher.match(center, rule.scenes, env).scene?.id)
    }
}
