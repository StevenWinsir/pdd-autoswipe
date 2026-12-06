package com.pddhelper.autoswipe.automation.safety

import com.pddhelper.autoswipe.automation.UiKit
import com.pddhelper.autoswipe.automation.UiKit.box
import com.pddhelper.autoswipe.automation.UiKit.node
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.UiWindow
import com.pddhelper.autoswipe.automation.selector.TapTarget
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.state.AutoPauseReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 安全闸门（交接书 2.8，第 8 轮验收）：词表逐词、祖先子树、系统包名、频率上限。 */
class ClickSafetyTest {
    private var now = 0L
    private val safety = ClickSafety(MonotonicClock { now })
    private val rule = UiKit.rule()

    /** 页面：一个可点击的按钮（文字 [text]）。 */
    private fun page(text: String?, desc: String? = null) = UiKit.snap(
        node(kids = arrayOf(node(cls = "android.widget.Button", text = text, desc = desc, b = box(100, 1000, 500, 1100), clickable = true))),
    )

    private fun target(s: ScreenSnapshot, pred: (com.pddhelper.autoswipe.automation.perception.UiNode) -> Boolean) =
        TapTarget.Node(s.index().entries.first { pred(it.node) })

    private fun check(s: ScreenSnapshot, r: Rule = rule, pred: (com.pddhelper.autoswipe.automation.perception.UiNode) -> Boolean = { it.clickable }) =
        safety.check(target(s, pred), s, r)

    private fun ClickSafety.Verdict.blocked(reason: AutoPauseReason = AutoPauseReason.SAFETY_BLOCKED): ClickSafety.Verdict.Blocked {
        assertTrue("应被拦截：$this", this is ClickSafety.Verdict.Blocked)
        this as ClickSafety.Verdict.Blocked
        assertEquals(reason, this.reason)
        return this
    }

    @Test fun `every forbidden word is blocked in text and in description`() {
        for (w in ClickSafety.FORBIDDEN_WORDS) {
            now += 20_000 // 不触发频率上限
            val b = check(page("立即$w")).blocked()
            assertEquals("已拦截：立即$w", b.detail)
            assertTrue("日志只记被拒词与路径，不含页面原文：${b.log}", b.log.startsWith("word=") && "立即$w" !in b.log)
            check(page(null, desc = "${w}按钮")).blocked()
        }
    }

    @Test fun `matching ignores whitespace and case`() {
        check(page("立 即 支 付")).blocked()
        check(page("Install Now")).blocked()
        check(page("打开 APP 领取")).blocked()
        assertEquals("支付", ClickSafety.findForbidden("立即\\n支付"))
        assertNull(ClickSafety.findForbidden("看广告领金币"))
    }

    @Test fun `harmless buttons are approved and the click goes to the nearest clickable ancestor`() {
        for (t in listOf("关闭", "跳过", "领取奖励", "去完成", "开心收下", "以后再说", "签到")) {
            now += 20_000
            assertTrue("$t 应放行", check(page(t)) is ClickSafety.Verdict.Approved)
        }
        // 文字在不可点击的子节点上，点击落到可点击的父节点
        val s = UiKit.snap(node(kids = arrayOf(
            node(cls = "android.widget.FrameLayout", b = box(100, 1000, 500, 1100), clickable = true, kids = arrayOf(
                node(cls = "android.widget.TextView", text = "领取奖励", b = box(150, 1020, 450, 1080)),
            )),
        )))
        now += 20_000
        val v = safety.check(target(s) { it.text == "领取奖励" }, s, rule) as ClickSafety.Verdict.Approved
        assertEquals("0/0", v.tap.nodePath)
        assertEquals("android.widget.FrameLayout", v.tap.nodeClass)
        assertTrue("取点区域在控件中心", v.tap.area.left > 100 && v.tap.area.right < 500 && v.tap.area.top > 1000 && v.tap.area.bottom < 1100)
        assertTrue("日志标签不含页面文字：${v.tap.label}", "领取" !in v.tap.label)
    }

    @Test fun `forbidden word in the clickable ancestor subtree is blocked`() {
        // 目标是“领取”，但它所在的可点击卡片里还有“立即下载”：点下去等于点了广告
        val s = UiKit.snap(node(kids = arrayOf(
            node(cls = "android.widget.LinearLayout", b = box(0, 800, 1080, 1200), clickable = true, kids = arrayOf(
                node(cls = "android.widget.TextView", text = "领取", b = box(40, 820, 300, 900)),
                node(cls = "android.widget.TextView", text = "立即下载", b = box(700, 820, 1040, 900)),
            )),
        )))
        val b = safety.check(target(s) { it.text == "领取" }, s, rule).blocked()
        assertEquals("已拦截：立即下载", b.detail)
        // 禁点词在目标自己的子树里同样拦截
        val s2 = UiKit.snap(node(kids = arrayOf(
            node(cls = "android.widget.Button", b = box(0, 800, 1080, 1200), clickable = true, kids = arrayOf(
                node(cls = "android.widget.TextView", desc = "了解详情", b = box(40, 820, 300, 900)),
            )),
        )))
        safety.check(target(s2) { it.clickable }, s2, rule).blocked()
    }

    @Test fun `an action button is checked against the label text in its row, dismiss buttons are not`() {
        // 任务列表一行：“下载App领金币”（说明，不可点击）+ “去完成”（按钮）：按钮本身没有禁点词，但做的是下载任务
        fun row(label: String, button: String?, desc: String? = null) = UiKit.snap(node(kids = arrayOf(
            node(cls = "android.widget.LinearLayout", b = box(0, 1000, 1080, 1100), kids = arrayOf(
                node(cls = "android.widget.TextView", text = label, b = box(40, 1020, 600, 1080)),
                node(cls = "android.widget.Button", text = button, desc = desc, b = box(800, 1020, 1040, 1080), clickable = true),
                node(cls = "android.widget.Button", text = "立即安装", b = box(600, 1020, 780, 1080), clickable = true),
            )),
        )))
        val b = safety.check(target(row("下载App领金币", "去完成")) { it.text == "去完成" }, row("下载App领金币", "去完成"), rule).blocked()
        assertEquals("已拦截：下载App领金币", b.detail)
        now += 20_000
        // 同一行别的按钮（“立即安装”）是另一个选项，不算说明
        assertTrue(safety.check(target(row("看视频领金币", "去完成")) { it.text == "去完成" }, row("看视频领金币", "去完成"), rule) is ClickSafety.Verdict.Approved)
        // 关闭类按钮与无文字图标不看行内说明：升级/广告弹窗正文里有“下载/安装”也要能关掉
        for (dismiss in listOf("以后再说", "关闭", "取消", "跳过", "×")) {
            now += 20_000
            val s = row("新版本安装包 30MB，立即下载体验", dismiss)
            assertTrue(dismiss, safety.check(target(s) { it.text == dismiss }, s, rule) is ClickSafety.Verdict.Approved)
        }
        now += 20_000
        val icon = row("下载App领红包", null)
        assertTrue(safety.check(target(icon) { it.clickable && it.text == null }, icon, rule) is ClickSafety.Verdict.Approved)
        // 但关闭按钮自身含禁点词时照样拦截（“关闭并下载”不是关闭类文字）
        val tricky = row("x", "关闭并下载")
        safety.check(target(tricky) { it.text == "关闭并下载" }, tricky, rule).blocked()
    }

    @Test fun `global popup library buttons are all dismiss words`() {
        val texts = com.pddhelper.autoswipe.automation.EngineTestKit.builtinRules().globalPopups
            .flatMap { p -> p.tap?.textAny.orEmpty() + p.tap?.any.orEmpty().flatMap { listOfNotNull(it.desc) } }
        val dismiss = ClickSafety.DISMISS_WORDS.map(ClickSafety::normalize).toSet()
        texts.forEach { assertTrue("$it 应在 DISMISS_WORDS 里", ClickSafety.normalize(it) in dismiss) }
    }

    @Test fun `system packages, launchers, this app, foreign apps and wildcard rules are always blocked`() {
        val sys = listOf(
            "android", "com.android.systemui", "com.android.settings", "com.android.packageinstaller",
            "com.google.android.permissioncontroller", "com.google.android.packageinstaller", "com.miui.securitycenter",
            "com.miui.home", "com.pddhelper.autoswipe", "com.huawei.systemmanager",
        )
        for (pkg in sys) {
            assertTrue(pkg, ClickSafety.isForbiddenPackage(pkg))
            val s = UiKit.snap(UiKit.window(node(kids = arrayOf(node(text = "确定", b = box(0, 0, 100, 100), clickable = true))), pkg = pkg), fg = pkg)
            // 即使规则（被篡改/手写）把系统包列为目标也不点
            val b = safety.check(target(s) { it.clickable }, s, UiKit.rule(listOf(pkg))).blocked()
            assertTrue(b.detail, "系统界面" in b.detail)
        }
        // 前台不是规则的 App
        val other = UiKit.snap(UiKit.window(node(kids = arrayOf(node(text = "关闭", b = box(0, 0, 100, 100), clickable = true))), pkg = "com.other"), fg = "com.other")
        safety.check(target(other) { it.clickable }, other, rule).blocked()
        // 前台不确定 / 桌面
        val unknown = UiKit.snap(UiKit.window(node(kids = arrayOf(node(text = "关闭", b = box(0, 0, 100, 100), clickable = true)))), fg = null)
        safety.check(target(unknown) { it.clickable }, unknown, rule).blocked()
        val home = UiKit.snap(UiKit.window(node(kids = arrayOf(node(text = "关闭", b = box(0, 0, 100, 100), clickable = true)))), home = true)
        safety.check(target(home) { it.clickable }, home, rule).blocked()
        // 通配规则不允许点击
        safety.check(target(page("关闭")) { it.clickable }, page("关闭"), UiKit.rule(listOf(Rule.WILDCARD))).blocked()
    }

    @Test fun `targets in system windows or other packages' windows are blocked even when the foreground is right`() {
        val sysWin = UiKit.window(node(kids = arrayOf(node(text = "允许", b = box(0, 0, 100, 100), clickable = true))), id = 2, layer = 5, pkg = "com.android.systemui", type = UiWindow.TYPE_SYSTEM)
        val app = UiKit.window(node(kids = arrayOf(node(text = "关闭", b = box(0, 500, 100, 600), clickable = true))))
        val s = UiKit.snap(app, sysWin)
        val e = s.index().entries.first { it.window.type == UiWindow.TYPE_SYSTEM && it.node.clickable }
        safety.check(TapTarget.Node(e), s, rule).blocked()
    }

    @Test fun `the ninth click within 10 seconds is blocked as click rate, and the window slides`() {
        val s = page("领取奖励")
        repeat(8) { i -> now = i * 1_000L; assertTrue(check(s) is ClickSafety.Verdict.Approved) }
        now = 9_000
        val b = check(s).blocked(AutoPauseReason.CLICK_RATE)
        assertTrue(b.detail, "8" in b.detail)
        now = 10_500 // 第 1、2 次（0 s、1 s）已滑出 10 秒窗口
        assertTrue(check(s) is ClickSafety.Verdict.Approved)
    }

    @Test fun `point fallback is checked against the node under the point`() {
        val s = page("立即支付")
        safety.check(TapTarget.Point(300.0, 1050.0), s, rule).blocked() // 坐标落在“立即支付”上
        val ok = page("关闭")
        val v = safety.check(TapTarget.Point(300.0, 1050.0), ok, rule) as ClickSafety.Verdict.Approved
        assertNull("坐标兜底不做节点点击，只发手势", v.tap.nodePath)
        assertTrue(v.tap.area.left <= 300 && v.tap.area.right >= 300)
        // 坐标处没有任何控件：无法做安全检查，不点
        val empty = UiKit.snap(UiKit.window(node(b = box(0, 0, 10, 10))))
        safety.check(TapTarget.Point(500.0, 500.0), empty, rule).blocked()
    }

    @Test fun `self test package is only allowed when constructed for the click test page`() {
        val self = "com.pddhelper.autoswipe"
        val s = UiKit.snap(UiKit.window(node(kids = arrayOf(node(text = "普通按钮", b = box(0, 0, 400, 200), clickable = true))), pkg = self), fg = self)
        val r = UiKit.rule(listOf(self))
        safety.check(target(s) { it.clickable }, s, r).blocked()
        val test = ClickSafety(MonotonicClock { now }, selfTestPackage = self)
        assertTrue(test.check(target(s) { it.clickable }, s, r) is ClickSafety.Verdict.Approved)
        // 测试页里禁点词照样拦截
        val pay = UiKit.snap(UiKit.window(node(kids = arrayOf(node(text = "立即支付", b = box(0, 0, 400, 200), clickable = true))), pkg = self), fg = self)
        assertEquals("已拦截：立即支付", (test.check(target(pay) { it.clickable }, pay, r) as ClickSafety.Verdict.Blocked).detail)
    }
}
