package com.pddhelper.autoswipe.monitor

import com.pddhelper.autoswipe.automation.action.CountdownParser
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotJson
import com.pddhelper.autoswipe.automation.perception.UiNode
import com.pddhelper.autoswipe.automation.perception.UiWindow
import com.pddhelper.autoswipe.automation.plan.DayPlan
import com.pddhelper.autoswipe.automation.plan.DayPlanCodec
import com.pddhelper.autoswipe.automation.plan.PlanItem
import com.pddhelper.autoswipe.automation.safety.ClickSafety
import com.pddhelper.autoswipe.automation.scene.MatchEnv
import com.pddhelper.autoswipe.automation.scene.SceneMatcher
import com.pddhelper.autoswipe.automation.selector.SelectorEvaluator
import com.pddhelper.autoswipe.automation.selector.TapTarget
import com.pddhelper.autoswipe.engine.scheduler.MonotonicClock
import com.pddhelper.autoswipe.rules.RuleContext
import com.pddhelper.autoswipe.rules.RuleParseResult
import com.pddhelper.autoswipe.rules.RuleParser
import com.pddhelper.autoswipe.rules.RuleRepository
import com.pddhelper.autoswipe.rules.usesVision
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.stats.EndCause
import com.pddhelper.autoswipe.stats.SessionCodec
import com.pddhelper.autoswipe.stats.SessionRecord
import com.pddhelper.autoswipe.vision.CloseIconTemplate
import com.pddhelper.autoswipe.vision.GrayImage

/**
 * 第 13 轮：本机自检（纯逻辑部分，JVM 单测里也整套跑一遍）。
 *
 * 目的：**正式版经过 R8 混淆/优化**，单测只覆盖未混淆的代码。自检在真机上跑同一批核心路径——
 * 规则解析（kotlinx.serialization 的 JsonElement 树）、选择器与场景匹配、安全闸门、快照 json、各种存档编码、
 * 按名字持久化的枚举、倒计时解析、"×"模板比对——任何一项被混淆破坏都会在这里失败。
 * OCR（ML Kit 原生库）的自检需要 Android，在 `SelfTestActivity` 里追加。
 */
data class CheckResult(val name: String, val ok: Boolean, val detail: String, val ms: Long = 0)

object SelfTest {
    private const val APP = "com.example.selftest"

    /** 跑全部纯逻辑检查。[builtinSources] = APK 内置规则（文件名 → 文本）。 */
    fun runAll(builtinSources: Map<String, String>): List<CheckResult> = listOf(
        check("内置规则与全局弹窗库") { builtinRules(builtinSources) },
        check("规则解析与校验（含错误清单）") { ruleParsing() },
        check("场景匹配与选择器") { sceneAndSelector() },
        check("安全闸门（禁点词/放行/系统界面）") { safety() },
        check("快照 json 往返") { snapshotJson() },
        check("存档编码（统计/计划/长稳报告）") { codecs() },
        check("按名字保存的枚举") { enums() },
        check("倒计时解析") { countdown() },
        check("“×”图标模板比对") { closeIcon() },
        check("设备保护判定") { deviceProtection() },
    )

    fun check(name: String, block: () -> String): CheckResult {
        val t0 = System.nanoTime()
        return try {
            CheckResult(name, true, block(), (System.nanoTime() - t0) / 1_000_000)
        } catch (t: Throwable) {
            CheckResult(name, false, "${t.javaClass.simpleName}: ${t.message}".take(300), (System.nanoTime() - t0) / 1_000_000)
        }
    }

    private fun ensure(cond: Boolean, msg: () -> String) { if (!cond) throw IllegalStateException(msg()) }

    private fun builtinRules(sources: Map<String, String>): String {
        ensure(sources.isNotEmpty()) { "没有读到内置规则文件" }
        val set = RuleRepository.parseAll(sources, RuleContext())
        ensure(set.failures.isEmpty()) { "校验失败：" + set.failures.entries.joinToString { "${it.key} ${it.value.firstOrNull()}" } }
        ensure(set.globalPopupIssues.isEmpty()) { "全局弹窗库：${set.globalPopupIssues.first()}" }
        ensure(set.byId(RuleRepository.ANY_VIDEO) != null && set.byId(RuleRepository.PDD_VIDEO) != null) { "缺少内置上滑规则" }
        ensure(set.globalPopups.isNotEmpty()) { "全局弹窗库为空" }
        return "${set.rules.size} 份规则、${set.globalPopups.size} 条全局弹窗"
    }

    private const val SAMPLE_RULE = """
    {
      "schema": 1, "id": "selftest.app", "name": "自检", "version": "1",
      "packages": ["$APP"],
      "defaults": { "tickMs": [500, 900] },
      "tasks": [ { "id": "t", "name": "任务", "budget": { "counter": "ad", "dailyMax": 3, "minutes": 5 }, "scenes": ["center", "ad", "done"] } ],
      "scenes": [
        { "id": "center", "priority": 10, "match": { "exists": { "text": "日常任务" } },
          "actions": [ { "tap": { "text": "去完成", "nearest": { "textRegex": "^看广告.*金币$" } }, "expect": ["ad"], "timeoutS": 8 } ] },
        { "id": "ad", "priority": 30, "allowLandscape": true,
          "match": { "any": [ { "activity": "*RewardVideoActivity" }, { "exists": { "textRegex": "\\d+\\s*[sS秒]" } } ] },
          "actions": [ { "waitCountdown": { "textRegex": "(\\d+)\\s*[sS秒]", "extraS": [1, 3], "maxS": 90 } } ] },
        { "id": "done", "priority": 40, "match": { "exists": { "textAny": ["奖励已发放", "领取成功"] } },
          "actions": [ { "wait": [0.8, 2.0] }, { "tap": { "any": [ { "textAny": ["关闭", "跳过"] }, { "preset": "closeIcon" } ] } }, { "count": "ad" },
                       { "tap": { "preset": "ocr:领取" }, "optional": true } ] }
      ],
      "popups": [ { "id": "upgrade", "match": { "exists": { "text": "发现新版本" } }, "tap": { "textAny": ["以后再说", "暂不更新"] } } ]
    }
    """

    private fun sampleRule() = when (val r = RuleParser.parse(SAMPLE_RULE, RuleContext())) {
        is RuleParseResult.Ok -> r.rule
        is RuleParseResult.Failed -> throw IllegalStateException("样例规则应合法：${r.errors.first()}")
    }

    private fun ruleParsing(): String {
        val rule = sampleRule()
        ensure(rule.scenes.size == 3 && rule.popups.size == 1 && rule.usesVision) { "样例规则字段不完整" }
        val bad = """{ "schema": 1, "id": "x", "name": "x", "version": "1", "packages": [],
            "tasks": [ { "id": "t", "name": "t", "scenes": ["nope"] } ],
            "scenes": [ { "id": "s", "match": { "exists": { "textRegex": "([" } }, "actions": [ { "tap": {} } ] } ] }"""
        val r = RuleParser.parse(bad, RuleContext())
        ensure(r is RuleParseResult.Failed) { "错误规则应被拒绝" }
        val errs = (r as RuleParseResult.Failed).errors
        ensure(errs.size >= 3) { "错误清单应一次列出多处（实际 ${errs.size}）" }
        ensure(errs.all { it.path.isNotBlank() }) { "每处错误都应有字段路径" }
        return "样例规则合法；错误规则报出 ${errs.size} 处"
    }

    private fun node(cls: String = "android.view.View", text: String? = null, desc: String? = null, b: IntArray = intArrayOf(0, 0, 1080, 2400),
                     clickable: Boolean = false, kids: List<UiNode> = emptyList()) =
        UiNode(className = cls, text = text, desc = desc, left = b[0], top = b[1], right = b[2], bottom = b[3], clickable = clickable, children = kids)

    private fun paths(n: UiNode, p: String = "0"): UiNode = n.copy(path = p, children = n.children.mapIndexed { i, c -> paths(c, "$p/$i") })

    private fun snap(root: UiNode, fg: String = APP): ScreenSnapshot = ScreenSnapshot.of(
        fg, listOf(UiWindow(1, UiWindow.TYPE_APPLICATION, 0, fg, active = true, right = 1080, bottom = 2400, root = paths(root))),
        screenWidth = 1080, screenHeight = 2400,
    )

    private fun taskCenter() = snap(node(kids = listOf(
        node(cls = "android.widget.TextView", text = "日常任务", b = intArrayOf(40, 200, 400, 260)),
        node(cls = "android.widget.TextView", text = "看广告领100金币", b = intArrayOf(40, 400, 600, 460)),
        node(cls = "android.widget.Button", text = "去完成", b = intArrayOf(800, 400, 1040, 460), clickable = true),
        node(cls = "android.widget.TextView", text = "签到领金币", b = intArrayOf(40, 600, 600, 660)),
        node(cls = "android.widget.Button", text = "去完成", b = intArrayOf(800, 600, 1040, 660), clickable = true),
    )))

    private fun sceneAndSelector(): String {
        val rule = sampleRule()
        val s = taskCenter()
        val m = SceneMatcher.match(s, rule.scenes, MatchEnv())
        ensure(m.scene?.id == "center") { "任务中心应识别为 center，实际 ${m.scene?.id}" }
        val tap = rule.scenes.first { it.id == "center" }.actions.first()
        val sel = (tap as com.pddhelper.autoswipe.rules.RuleAction.Tap).selector
        val t = SelectorEvaluator.target(sel, s, rule.defaults.capture)
        ensure(t is TapTarget.Node && t.entry.node.text == "去完成" && t.entry.node.top == 400) { "nearest 应选中同一行的“去完成”" }
        val ad = snap(node(kids = listOf(node(cls = "android.widget.TextView", text = "15秒后可领取", b = intArrayOf(800, 100, 1040, 160)))))
        ensure(SceneMatcher.match(ad, rule.scenes, MatchEnv()).scene?.id == "ad") { "倒计时页应识别为 ad" }
        ensure(SceneMatcher.match(snap(node()), rule.scenes, MatchEnv()).scene == null) { "空白页不应命中任何场景" }
        return "识别 3 种页面、nearest 定位正确"
    }

    private fun safety(): String {
        var now = 0L
        val gate = ClickSafety(MonotonicClock { now })
        val rule = sampleRule()
        fun page(text: String, fg: String = APP) = snap(node(kids = listOf(node(cls = "android.widget.Button", text = text, b = intArrayOf(100, 1000, 500, 1100), clickable = true))), fg)
        fun verdict(text: String, fg: String = APP): ClickSafety.Verdict {
            now += 20_000
            val s = page(text, fg)
            return gate.check(TapTarget.Node(s.index().entries.first { it.node.clickable }), s, rule)
        }
        for (w in ClickSafety.FORBIDDEN_WORDS) {
            val v = verdict("立即$w")
            ensure(v is ClickSafety.Verdict.Blocked && v.reason == AutoPauseReason.SAFETY_BLOCKED) { "“立即$w”应被拦截" }
        }
        for (ok in listOf("关闭", "跳过", "领取奖励", "以后再说")) ensure(verdict(ok) is ClickSafety.Verdict.Approved) { "“$ok”应放行" }
        ensure(verdict("关闭", fg = "com.android.settings") is ClickSafety.Verdict.Blocked) { "系统界面应被拦截" }
        // 频率上限
        var blockedByRate = false
        repeat(12) {
            now += 500
            val s = page("关闭")
            val v = gate.check(TapTarget.Node(s.index().entries.first { it.node.clickable }), s, rule)
            if (v is ClickSafety.Verdict.Blocked && v.reason == AutoPauseReason.CLICK_RATE) blockedByRate = true
        }
        ensure(blockedByRate) { "连续点击应触发频率上限" }
        return "${ClickSafety.FORBIDDEN_WORDS.size} 个禁点词全部拦截；放行、系统界面、频率上限正确"
    }

    private fun snapshotJson(): String {
        val s = taskCenter()
        val text = SnapshotJson.encode(s)
        val back = SnapshotJson.decode(text)
        val a = s.index().entries.map { it.node.text to it.node.path }
        val b = back.index().entries.map { it.node.text to it.node.path }
        ensure(a == b) { "往返后节点不一致" }
        ensure(back.foregroundPackage == APP) { "包名丢失" }
        return "${a.size} 个节点往返一致"
    }

    private fun codecs(): String {
        val rec = SessionRecord(
            startedAtMs = 1_000, endedAtMs = 61_000, profileName = "自检 | 方案", swipes = 7,
            pauseReasons = mapOf(AutoPauseReason.USER_TOUCH to 2, AutoPauseReason.OVERHEAT to 1), cause = EndCause.LOW_BATTERY,
        )
        ensure(SessionCodec.decode(SessionCodec.encode(rec)) == rec) { "统计记录往返不一致" }
        val plan = DayPlan(listOf(PlanItem("p1", "selftest.app", "t", minutes = 5.0..10.0, maxCount = 3), PlanItem("p2", RuleRepository.PDD_VIDEO, "feed", enabled = false)))
        val p2 = DayPlanCodec.decode(DayPlanCodec.encode(plan))
        ensure(p2.items == plan.items) { "每日计划往返不一致" }
        val r = LongRunReport.of(0, 3_600_000, (0..120).map { DeviceSample(it * 30_000L, 20_000, 30_000, 80_000, 40, 120, 90 - it / 6, false, 380) })!!
        ensure(LongRunCodec.decode(LongRunCodec.encode(r))?.durationMs == r.durationMs) { "长稳报告往返不一致" }
        return "统计、计划、长稳报告往返一致"
    }

    private fun enums(): String {
        // 这些名字写进了用户的存档（DataStore/SharedPreferences），混淆后也必须不变
        val pause = listOf("LEFT_APP", "NOT_VIDEO_PAGE", "USER_TOUCH", "SCREEN_OFF", "GESTURE_CANCELLED", "SAFETY_BLOCKED", "CLICK_RATE", "RULE_STALE", "OVERHEAT")
        pause.forEach { AutoPauseReason.valueOf(it) }
        listOf("USER", "TIMER", "LIMIT", "TASKS_DONE", "PLAN_DONE", "LOW_BATTERY", "FAULT", "INTERRUPTED", "RUNNING").forEach { EndCause.valueOf(it) }
        listOf("DONE", "FAILED", "SKIPPED").forEach { com.pddhelper.autoswipe.automation.plan.ItemStatus.valueOf(it) }
        com.pddhelper.autoswipe.data.OverlaySide.valueOf("RIGHT")
        return "${pause.size + 9 + 3 + 1} 个名字可还原"
    }

    private fun countdown(): String {
        val cases = mapOf("15s" to 15, "15 秒" to 15, "00:15" to 15, "15秒后可领取" to 15, "倒计时 30S" to 30, "01:05" to 65)
        for ((raw, want) in cases) ensure(CountdownParser.parse(raw) == want) { "“$raw”应解析为 $want，实际 ${CountdownParser.parse(raw)}" }
        ensure(CountdownParser.parse("领取奖励") == null) { "没有数字时应解析失败" }
        return "${cases.size} 种写法正确"
    }

    private fun closeIcon(): String {
        // 合成一张 270×600 的灰度图：浅色背景上画一个深色"×"
        val w = 270; val h = 600
        val px = IntArray(w * h) { 235 }
        val cx = 220; val cy = 60; val r = 12
        for (d in -r..r) for (t in -1..1) {
            fun put(x: Int, y: Int) { if (x in 0 until w && y in 0 until h) px[y * w + x] = 40 }
            put(cx + d + t, cy + d); put(cx + d + t, cy - d)
        }
        val img = GrayImage(w, h, px, scale = 4.0)
        val hit = CloseIconTemplate.find(img, listOf(com.pddhelper.autoswipe.automation.popup.Bounds(540, 0, 1080, 720)), 1080)
            ?: throw IllegalStateException("没有找到合成的“×”")
        val b = hit.box
        ensure(b.left <= cx * 4 && b.right >= cx * 4 && b.top <= cy * 4 && b.bottom >= cy * 4) { "“×”位置不对：$b" }
        return "命中 (${(b.left + b.right) / 2}, ${(b.top + b.bottom) / 2})"
    }

    private fun deviceProtection(): String {
        val p = DeviceProtection { DeviceGuardConfig(15, 45) }
        val run = com.pddhelper.autoswipe.state.RunState.Running
        ensure(p.evaluate(DeviceSample(0, 1, 1, batteryPct = 50, tempDeciC = 460), run) is DeviceAction.PauseOverheat) { "46 ℃ 应暂停" }
        val low = DeviceProtection { DeviceGuardConfig(15, 45) }
        low.evaluate(DeviceSample(0, 1, 1, batteryPct = 10, tempDeciC = 300), run)
        ensure(low.evaluate(DeviceSample(30_000, 1, 1, batteryPct = 10, tempDeciC = 300), run) is DeviceAction.StopLowBattery) { "低电量应停止" }
        return "过热暂停、低电量停止正确"
    }
}
