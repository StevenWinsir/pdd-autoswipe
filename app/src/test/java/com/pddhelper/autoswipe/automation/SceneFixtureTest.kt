package com.pddhelper.autoswipe.automation

import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotFingerprint
import com.pddhelper.autoswipe.automation.perception.SnapshotJson
import com.pddhelper.autoswipe.automation.perception.UiNode
import com.pddhelper.autoswipe.automation.perception.UiWindow
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.automation.scene.SceneMatcher
import com.pddhelper.autoswipe.automation.selector.SelectorEvaluator
import com.pddhelper.autoswipe.guard.GuardConfig
import com.pddhelper.autoswipe.guard.GuardEvaluator
import com.pddhelper.autoswipe.guard.PageClassifier
import com.pddhelper.autoswipe.guard.PageKind
import com.pddhelper.autoswipe.rules.Selector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 夹具驱动的场景测试（交接书第 4 节）：`src/test/resources/fixtures/<规则id>/<场景>_<序号>.json`
 * 必须被对应规则识别为文件名里的场景（`none_<序号>` = 应为未知场景）。
 * 真机"场景采样"导出的文件格式与夹具相同（第 10 轮），放进目录即自动纳入回归。
 */
class SceneFixtureTest {

    private fun expectedScene(fileName: String): String? =
        fileName.removeSuffix(".json").substringBeforeLast('_').takeIf { it != "none" }

    @Test
    fun `every fixture is recognised as the scene in its file name`() {
        val rules = EngineTestKit.builtinRules()
        var checked = 0
        for (rule in rules.rules) {
            val files = EngineTestKit.fixtureDir(rule.id).listFiles().orEmpty().filter { it.name.endsWith(".json") }.sortedBy { it.name }
            assertTrue("规则 ${rule.id} 至少需要一个夹具", files.isNotEmpty())
            for (f in files) {
                val snap = EngineTestKit.loadFixture(f)
                val eligible = GuardEvaluator.isVideoApp(snap.foregroundPackage, snap.foregroundIsHome, GuardConfig())
                assertEquals("${f.name}：前台包名应选中规则 ${rule.id}", rule.id, rules.select(snap.foregroundPackage, eligible)?.id)
                // 多任务规则（第 9 轮）：按文件名里的场景找到它所属的任务，在该任务的场景里识别；none = 每个任务都认不出
                val expected = expectedScene(f.name)
                val tasks = if (expected == null) rule.tasks else rule.tasks.filter { expected in it.scenes }.ifEmpty { listOf(rule.defaultTask) }
                for (task in tasks) {
                    val m = SceneMatcher.match(snap, rule.scenesOf(task), EngineTestKit.env(rule))
                    assertEquals("${rule.id}/${f.name}（任务 ${task.id}）", expected, m.scene?.id)
                    assertTrue("${rule.id}/${f.name} 不应有歧义：${m.ambiguous}", m.ambiguous.isEmpty())
                }
                checked++
            }
        }
        assertTrue(checked >= 4)
    }

    @Test
    fun `pdd fixtures agree with the v1 guard page classifier`() {
        // learned:pdd_video 预设与 v1 守卫用的是同一个判断：夹具上两者结论必须一致
        val rule = EngineTestKit.builtinRules().byId("builtin.pdd_video")!!
        for (f in EngineTestKit.fixtureDir(rule.id).listFiles().orEmpty()) {
            val snap = EngineTestKit.loadFixture(f)
            val v1 = PageClassifier.classify(snap.primaryRoot(rule.defaults.capture)?.toLite()).kind == PageKind.VIDEO
            val scene = SceneMatcher.match(snap, rule.scenesOf(rule.defaultTask), EngineTestKit.env(rule)).scene?.id
            assertEquals(f.name, v1, scene == "video_feed")
        }
    }

    @Test
    fun `ignorePageType makes every pdd page the any_page scene without touching the node tree`() {
        val rule = EngineTestKit.builtinRules().byId("builtin.pdd_video")!!
        for (root in listOf(EngineTestKit.pddVideoPage(), EngineTestKit.pddLivePage())) {
            val loads = IntArray(1)
            val snap = EngineTestKit.snapshot(EngineTestKit.PDD, root, loads = loads)
            assertEquals("any_page", SceneMatcher.match(snap, rule.scenesOf(rule.defaultTask), EngineTestKit.env(rule, ignorePageType = true)).scene?.id)
            assertEquals("忽略页面类型时不遍历节点树（v1.0.7）", 0, loads[0])
        }
    }

    @Test
    fun `any video rule never captures the node tree`() {
        val rule = EngineTestKit.builtinRules().byId("builtin.any_video")!!
        val loads = IntArray(1)
        val snap = EngineTestKit.snapshot(EngineTestKit.DOUYIN, EngineTestKit.pddVideoPage(), loads = loads)
        assertEquals("video_feed", SceneMatcher.match(snap, rule.scenesOf(rule.defaultTask), EngineTestKit.env(rule)).scene?.id)
        assertEquals(0, loads[0])
    }

    // ---- 场景匹配器 ----

    private val page = UiNode(
        className = "android.widget.FrameLayout", right = 1080, bottom = 2400,
        children = listOf(
            UiNode(className = "android.widget.TextView", viewId = "com.example.lite:id/title", text = "日常任务", path = "0/0"),
            UiNode(className = "android.widget.ImageView", viewId = "com.example.lite:id/close", desc = "关闭", clickable = true, path = "0/1"),
            UiNode(className = "android.widget.TextView", text = "看广告领 300 金币", visible = false, path = "0/2"),
            UiNode(className = "android.widget.EditText", editable = true, text = "搜索", path = "0/3"),
        ),
    )
    private val snap = ScreenSnapshot.of("com.example.lite", listOf(UiWindow(pkg = "com.example.lite", active = true, root = page)), activity = "com.ad.sdk.RewardVideoActivity")

    private fun rule(scenes: String) = EngineTestKit.parseOk(
        """{ "schema": 1, "id": "t", "name": "t", "version": "1", "packages": ["com.example.lite"],
             "tasks": [ { "id": "t", "scenes": [${Regex("\"id\": \"(\\w+)\"").findAll(scenes).joinToString { "\"${it.groupValues[1]}\"" }}] } ],
             "scenes": [ $scenes ] }""",
    )

    @Test
    fun `highest priority wins and same priority hits are reported as ambiguous`() {
        val r = rule(
            """{ "id": "low", "priority": 1, "actions": [ { "back": true } ] },
               { "id": "a", "priority": 5, "match": { "exists": { "text": "日常任务" } }, "actions": [ { "back": true } ] },
               { "id": "b", "priority": 5, "match": { "activity": "*RewardVideoActivity" }, "actions": [ { "back": true } ] },
               { "id": "never", "priority": 9, "match": { "exists": { "text": "不存在" } }, "actions": [ { "back": true } ] }""",
        )
        val m = SceneMatcher.match(snap, r.scenesOf(r.defaultTask), MatchEnv())
        assertEquals("a", m.scene?.id)
        assertEquals(listOf("a", "b"), m.ambiguous)
    }

    @Test
    fun `unknown scene when nothing matches`() {
        val r = rule("""{ "id": "x", "match": { "not": { "exists": { "editable": true } } }, "actions": [ { "back": true } ] }""")
        assertNull(SceneMatcher.match(snap, r.scenesOf(r.defaultTask), MatchEnv()).scene)
    }

    @Test
    fun `conditions all, any, not, activity and setting`() {
        val r = rule(
            """{ "id": "x", "match": { "all": [
                 { "any": [ { "exists": { "text": "无" } }, { "exists": { "id": "*:id/close", "clickable": true } } ] },
                 { "not": { "activity": "*MainActivity" } },
                 { "setting": "ignorePageType" } ] }, "actions": [ { "back": true } ] }""",
        )
        val scenes = r.scenesOf(r.defaultTask)
        assertNull(SceneMatcher.match(snap, scenes, MatchEnv()).scene)
        assertEquals("x", SceneMatcher.match(snap, scenes, MatchEnv(setting = { it == "ignorePageType" })).scene?.id)
        assertFalse(SceneMatcher.globMatches("*MainActivity", "com.ad.sdk.RewardVideoActivity"))
        assertTrue(SceneMatcher.globMatches("com.ad.*.Reward*", "com.ad.sdk.RewardVideoActivity"))
        assertTrue(SceneMatcher.globMatches("a.b\$C", "a.b\$C"))
    }

    // ---- 选择器 ----

    private fun hit(s: Selector) = SelectorEvaluator.exists(s, snap, CaptureLimits.DEFAULT, EngineTestKit.env(rule("""{ "id": "x", "actions": [ { "back": true } ] }""")).presets)

    @Test
    fun `selector fields - positives and negatives`() {
        assertTrue(hit(Selector(id = "*:id/close")))
        assertTrue(hit(Selector(id = "com.example.lite:id/close")))
        assertFalse(hit(Selector(id = "other:id/close_btn")))
        assertTrue(hit(Selector(text = "日常任务")))
        assertFalse(hit(Selector(text = "日常")))
        assertTrue(hit(Selector(textAny = listOf("x", "日常任务"))))
        assertTrue(hit(Selector(textContains = "日常")))
        assertTrue(hit(Selector(textRegex = Regex("^日常.务$"))))
        assertFalse("不可见节点不参与匹配", hit(Selector(textContains = "金币")))
        assertTrue(hit(Selector(desc = "关闭", cls = "ImageView", clickable = true)))
        assertFalse(hit(Selector(desc = "关闭", clickable = false)))
        assertTrue(hit(Selector(descRegex = Regex("关"))))
        assertTrue(hit(Selector(editable = true, cls = "EditText")))
        assertFalse(hit(Selector(scrollable = true)))
        assertEquals(listOf("0/1"), SelectorEvaluator.find(Selector(clickable = true), snap, CaptureLimits.DEFAULT).map { it.path })
    }

    // ---- 快照模型 ----

    @Test
    fun `snapshot json round trip keeps every field and recomputes paths`() {
        val text = SnapshotJson.encode(snap)
        val back = SnapshotJson.decode(text)
        assertEquals(snap.foregroundPackage, back.foregroundPackage)
        assertEquals(snap.activity, back.activity)
        val a = snap.allNodes().toList()
        val b = back.allNodes().toList()
        assertEquals(a.map { it.copy(children = emptyList()) }, b.map { it.copy(children = emptyList()) })
        assertEquals(text, SnapshotJson.encode(back))
    }

    @Test
    fun `fingerprint ignores node order but sees text and clickable changes`() {
        val w = UiWindow(root = page)
        val reordered = UiWindow(root = page.copy(children = page.children.reversed()))
        assertEquals(SnapshotFingerprint.of(listOf(w)), SnapshotFingerprint.of(listOf(reordered)))
        val changed = UiWindow(root = page.copy(children = page.children + UiNode(text = "倒计时 15s")))
        assertNotEquals(SnapshotFingerprint.of(listOf(w)), SnapshotFingerprint.of(listOf(changed)))
        val moved = UiWindow(root = page.copy(children = page.children.map { if (it.clickable) it.copy(left = 5) else it }))
        assertNotEquals(SnapshotFingerprint.of(listOf(w)), SnapshotFingerprint.of(listOf(moved)))
    }

    @Test
    fun `UiNode converts to the v1 NodeLite with 40 char text`() {
        val long = "长".repeat(120)
        val lite = UiNode(text = long, desc = long, viewId = "x:id/y", clickable = true, children = listOf(UiNode(scrollable = true))).toLite()
        assertEquals(40, lite.text!!.length)
        assertEquals(40, lite.desc!!.length)
        assertTrue(lite.clickable)
        assertTrue(lite.children.single().scrollable)
    }

    @Test
    fun `primary root prefers the active window of the foreground app, nodes are captured once`() {
        val loads = IntArray(1)
        val a = UiNode(text = "a")
        val b = UiNode(text = "b")
        val s = ScreenSnapshot("p") { _: CaptureLimits ->
            loads[0]++
            com.pddhelper.autoswipe.automation.perception.CapturedWindows(
                listOf(UiWindow(pkg = "p", layer = 9, root = a), UiWindow(pkg = "p", layer = 1, active = true, root = b), UiWindow(pkg = "q", layer = 99, root = UiNode())),
                3, false, 1,
            )
        }
        assertFalse(s.nodesLoaded)
        assertEquals(b, s.primaryRoot())
        assertEquals(3, s.allNodes().count())
        assertTrue(s.nodesLoaded)
        assertEquals(1, loads[0])
    }
}
