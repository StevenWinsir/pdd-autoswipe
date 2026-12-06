package com.pddhelper.autoswipe.automation

import com.pddhelper.autoswipe.automation.UiKit.box
import com.pddhelper.autoswipe.automation.UiKit.node
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.automation.scene.SceneMatcher
import com.pddhelper.autoswipe.rules.Condition
import com.pddhelper.autoswipe.rules.RuleAction
import com.pddhelper.autoswipe.rules.Scene
import com.pddhelper.autoswipe.rules.Selector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 第 9 轮：场景优先级、counter / elapsedS 条件、横屏只认 allowLandscape 的场景、歧义报告。 */
class SceneConditionsTest {
    private val wait = listOf(RuleAction.Wait(1.0, 1.0))
    private val portrait = UiKit.snap(node(kids = arrayOf(node(text = "日常任务", b = box(0, 0, 400, 100)))))
    private val landscape = ScreenSnapshot.of(UiKit.APP, listOf(UiKit.window(node(b = box(0, 0, 2400, 1080)), b = box(0, 0, 2400, 1080))), screenWidth = 2400, screenHeight = 1080)

    @Test fun `counter condition compares today's value`() {
        val s = listOf(Scene("more", 10, match = Condition.Counter("ad", lt = 3), actions = wait), Scene("done", 0, actions = wait))
        assertEquals("more", SceneMatcher.match(portrait, s, MatchEnv(counter = { 2 })).scene?.id)
        assertEquals("done", SceneMatcher.match(portrait, s, MatchEnv(counter = { 3 })).scene?.id)
        val g = Condition.Counter("ad", gte = 1, lt = 3)
        assertEquals(listOf(false, true, true, false), (0..3).map { v -> SceneMatcher.eval(g, portrait, MatchEnv(counter = { v })) })
    }

    @Test fun `elapsedS refers to how long that scene has been matched`() {
        val stuck = Scene("stuck", 20, match = Condition.All(listOf(Condition.Exists(Selector(text = "日常任务")), Condition.ElapsedS(gte = 30.0))), actions = wait)
        val center = Scene("center", 10, match = Condition.Exists(Selector(text = "日常任务")), actions = wait)
        val env = { inCenterFor: Double -> MatchEnv(elapsedS = { id -> if (id == "center" || id == null) inCenterFor else 0.0 }) }
        assertEquals("center", SceneMatcher.match(portrait, listOf(stuck, center), env(5.0)).scene?.id)
        // "stuck" 自己没在命中中 → 0 秒：不会因为 center 停留久了就命中 stuck
        assertEquals("center", SceneMatcher.match(portrait, listOf(stuck, center), env(40.0)).scene?.id)
        // 动作里的条件（sceneId = null）指当前场景
        assertEquals(true, SceneMatcher.eval(Condition.ElapsedS(gte = 30.0), portrait, env(40.0)))
    }

    @Test fun `in landscape only scenes that allow it can match`() {
        val feed = Scene("feed", 10, actions = wait)
        val ad = Scene("ad", 0, allowLandscape = true, actions = wait)
        assertEquals("feed", SceneMatcher.match(portrait, listOf(feed, ad), MatchEnv()).scene?.id)
        assertEquals("ad", SceneMatcher.match(landscape, listOf(feed, ad), MatchEnv()).scene?.id)
        assertNull(SceneMatcher.match(landscape, listOf(feed), MatchEnv()).scene)
        assertEquals("规则默认允许横屏", "feed", SceneMatcher.match(landscape, listOf(feed), MatchEnv(allowLandscape = true)).scene?.id)
        assertEquals("场景可单独禁止", null, SceneMatcher.match(landscape, listOf(feed.copy(allowLandscape = false)), MatchEnv(allowLandscape = true)).scene?.id)
    }

    @Test fun `higher priority wins and ties are reported as ambiguous`() {
        val s = listOf(Scene("low", 0, actions = wait), Scene("a", 5, actions = wait), Scene("b", 5, actions = wait))
        val m = SceneMatcher.match(portrait, s, MatchEnv())
        assertEquals("a", m.scene?.id)
        assertEquals(listOf("a", "b"), m.ambiguous)
    }
}
