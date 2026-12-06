package com.pddhelper.autoswipe.app.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pddhelper.autoswipe.data.AppSettings
import com.pddhelper.autoswipe.data.ProfilesState
import com.pddhelper.autoswipe.data.StopSchedule
import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.displayText

private val Green = Color(0xFF2E9E4F)
private val Grey = Color(0xFF9E9E9E)
private val Red = Color(0xFFD32F2F)

private val PAGE_REASONS = setOf(
    com.pddhelper.autoswipe.state.AutoPauseReason.NOT_VIDEO_PAGE, com.pddhelper.autoswipe.state.AutoPauseReason.LIVE_ROOM,
    com.pddhelper.autoswipe.state.AutoPauseReason.PRODUCT_PAGE, com.pddhelper.autoswipe.state.AutoPauseReason.SEARCH_PAGE,
    com.pddhelper.autoswipe.state.AutoPauseReason.PAYMENT_PAGE, com.pddhelper.autoswipe.state.AutoPauseReason.DIALOG,
)

@Composable
fun MainScreen(
    permissions: PermissionSnapshot,
    runState: RunState,
    stats: SchedulerStats,
    gestureIssue: String?,
    quickTest: Boolean,
    fixedSeed: Boolean,
    runMessage: String?,
    profiles: ProfilesState,
    activeId: String,
    settings: AppSettings,
    onSelectProfile: (String) -> Unit,
    onOverlayEnabled: (Boolean) -> Unit,
    onHideOverlayWhenRunning: (Boolean) -> Unit,
    onIgnorePageType: (Boolean) -> Unit,
    onDwellOverride: (com.pddhelper.autoswipe.data.DwellOverride) -> Unit,
    onStopSchedule: (StopSchedule) -> Unit,
    onOpenSettings: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onQuickTest: (Boolean) -> Unit,
    onFixedSeed: (Boolean) -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenNotification: () -> Unit,
    onOpenBattery: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onOpenGestureTest: () -> Unit,
    onOpenClickTest: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenKeepAlive: () -> Unit,
    onOpenCalibration: () -> Unit,
    onShowDisclaimer: () -> Unit,
    versionName: String,
    taskRules: List<TaskRuleInfo> = emptyList(),
    runContext: String? = null,
    onToggleRule: (String, Boolean) -> Unit = { _, _ -> },
    onOpenTools: () -> Unit = {},
    onOpenRuleManager: () -> Unit = {},
    onOpenSamples: () -> Unit = {},
    todayRows: List<PlanRow> = emptyList(),
    versionNotices: List<Pair<String, String>> = emptyList(),
    runMode: com.pddhelper.autoswipe.service.foreground.SchedulerController.RunMode? = null,
    onStartPlan: () -> Unit = {},
    onOpenPlan: () -> Unit = {},
    onAckVersion: (String) -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("拼多多上滑助手", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        StatusCard(runState, permissions, gestureIssue, settings.ignorePageType, onIgnorePageType, onOpenCalibration)

        // 第 11 轮主界面：顶部今日进度 → 开始按钮（按计划 / 当前 App）→ 方案与选项 → 权限清单 → 规则与工具
        TodayCard(todayRows, taskRules, versionNotices, runContext, onOpenPlan, onAckVersion)

        RunControlCard(runState, stats, quickTest, fixedSeed, runMessage, todayRows.any { it.item.enabled }, runMode, onStartPlan, onStart, onStop, onPause, onResume, onQuickTest, onFixedSeed)

        RunOptionsCard(
            profiles, activeId, settings, runState,
            onSelectProfile, onOverlayEnabled, onHideOverlayWhenRunning, onIgnorePageType, onDwellOverride, onStopSchedule, onOpenSettings,
        )

        Text("权限检查清单", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        PermissionItem(
            title = "无障碍服务",
            desc = if (permissions.accessibilityEnabled && runState is RunState.Error)
                "已在系统中开启，但服务尚未连接"
            else "用于执行滑动手势、判断前台页面（必需）",
            granted = permissions.accessibilityEnabled && runState !is RunState.Error,
            onClick = onOpenAccessibility,
        )
        PermissionItem(
            title = "悬浮窗权限",
            desc = "用于运行时的悬浮控制面板（必需）",
            granted = permissions.overlayGranted,
            onClick = onOpenOverlay,
        )
        PermissionItem(
            title = "通知权限",
            desc = "用于前台服务的常驻通知（必需）",
            granted = permissions.notificationGranted,
            onClick = onOpenNotification,
        )
        PermissionItem(
            title = "电池优化白名单",
            desc = "建议开启，降低后台被系统清理的概率（可选）",
            granted = permissions.batteryIgnored,
            onClick = onOpenBattery,
        )

        VisionCard()

        TaskRulesCard(taskRules, settings.enabledRules, runContext, onToggleRule)

        RuleToolsCard(onOpenTools, onOpenRuleManager, onOpenSamples)

        Text("更多", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Button(onClick = onOpenCalibration, modifier = Modifier.fillMaxWidth()) { Text("页面校准（视频页被误判时用）") }
        Button(onClick = onOpenKeepAlive, modifier = Modifier.fillMaxWidth()) { Text("后台保活引导（防被系统清理）") }
        OutlinedButton(onClick = onOpenStats, modifier = Modifier.fillMaxWidth()) { Text("运行统计与调试日志") }
        OutlinedButton(onClick = onShowDisclaimer, modifier = Modifier.fillMaxWidth()) { Text("使用说明与风险提示") }
        OutlinedButton(onClick = onOpenGestureTest, modifier = Modifier.fillMaxWidth()) { Text("手势测试页") }
        OutlinedButton(onClick = onOpenClickTest, modifier = Modifier.fillMaxWidth()) { Text("点击测试页（安全闸门 / 弹窗拦截）") }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            RestrictedSettingsGuide(onOpenAppDetails)
        }
        Text("版本 $versionName", style = MaterialTheme.typography.bodySmall, color = Grey)
    }
}

private val Amber = Color(0xFFB8860B)

/**
 * 今日进度（第 11 轮）：每日计划每一项的计数器/目标与完成状态；没有计划时列出已启用任务规则的今日进度。
 * 规则健康度警告（黄）、不能运行的原因（红）、目标 App 版本变化提示（可"知道了"）。
 */
@Composable
private fun TodayCard(
    rows: List<PlanRow>,
    taskRules: List<TaskRuleInfo>,
    versionNotices: List<Pair<String, String>>,
    runContext: String?,
    onOpenPlan: () -> Unit,
    onAckVersion: (String) -> Unit,
) {
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("今日进度", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                androidx.compose.material3.TextButton(onClick = onOpenPlan) { Text(if (rows.isEmpty()) "创建每日计划" else "编辑计划") }
            }
            runContext?.let { Text("当前：$it", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) }
            if (rows.isEmpty()) {
                Text("还没有每日计划。计划 = 按顺序跑多个 App 的任务（如：抖音极速版看广告 → 快手极速版签到 → 拼多多刷 30 分钟）。", style = MaterialTheme.typography.bodySmall)
                taskRules.forEach { r -> Text("${r.name}：${r.tasks.joinToString(" · ")}", style = MaterialTheme.typography.bodySmall) }
            }
            rows.forEachIndexed { i, r ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Dot(when { !r.item.enabled -> Grey; r.done -> Green; r.issues.isNotEmpty() -> Red; r.healthWarnings.isNotEmpty() -> Amber; else -> Grey })
                    Column(Modifier.weight(1f)) {
                        Text("${i + 1}. ${r.title}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(r.status + (r.today?.let { " · $it" } ?: "") + " · ${r.budget}", style = MaterialTheme.typography.bodySmall)
                        r.issues.firstOrNull()?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Red) }
                        r.healthWarnings.firstOrNull()?.let { Text("⚠ $it", style = MaterialTheme.typography.bodySmall, color = Amber) }
                    }
                }
            }
            versionNotices.forEach { (pkg, msg) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("⚠ $msg", style = MaterialTheme.typography.bodySmall, color = Amber, modifier = Modifier.weight(1f))
                    androidx.compose.material3.TextButton(onClick = { onAckVersion(pkg) }) { Text("知道了") }
                }
            }
        }
    }
}

/** 规则生产工具（第 10 轮）：适配新 App = 示教一遍 + 微调。 */
@Composable
private fun RuleToolsCard(onOpenTools: () -> Unit, onOpenRuleManager: () -> Unit, onOpenSamples: () -> Unit) {
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("规则工具（适配新 App）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "工具条浮在目标 App 上：“检查”框出可点击控件并生成选择器；“采样”保存当前页面（测试夹具格式）；" +
                    "“录制”记下你手动点的每一步，结束后生成规则草稿。工具只读页面、不会点击。",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = onOpenTools, modifier = Modifier.fillMaxWidth()) { Text("打开规则工具条（检查 / 采样 / 录制）") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenRuleManager, modifier = Modifier.weight(1f)) { Text("规则管理") }
                OutlinedButton(onClick = onOpenSamples, modifier = Modifier.weight(1f)) { Text("采样管理") }
            }
        }
    }
}

/** 运行控制：开始/暂停/停止 + 统计文字（悬浮窗、通知提供同样的控制，三处状态同步）。 */
@Composable
private fun RunControlCard(
    runState: RunState,
    stats: SchedulerStats,
    quickTest: Boolean,
    fixedSeed: Boolean,
    runMessage: String?,
    hasPlan: Boolean,
    runMode: com.pddhelper.autoswipe.service.foreground.SchedulerController.RunMode?,
    onStartPlan: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onQuickTest: (Boolean) -> Unit,
    onFixedSeed: (Boolean) -> Unit,
) {
    val canStart = runState == RunState.Idle || runState == RunState.Stopped
    val active = runState == RunState.Running || runState is RunState.AutoPaused ||
        runState == RunState.ManualPaused || runState == RunState.Resting
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("运行控制", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "“按计划运行”：依次打开计划里的 App 跑完各自的预算，全部完成后自动停止。" +
                    "“只跑当前 App”：点了之后切换到任意视频 App（拼多多、抖音、快手、B 站等），按它的规则运行（与以前的“开始”相同）。" +
                    "回到桌面/本应用、灭屏会自动暂停。",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onStartPlan, enabled = canStart && hasPlan, modifier = Modifier.weight(1f)) { Text("按计划运行") }
                OutlinedButton(onClick = onStart, enabled = canStart, modifier = Modifier.weight(1f)) { Text("只跑当前 App") }
            }
            if (active && runMode != null) {
                Text(if (runMode == com.pddhelper.autoswipe.service.foreground.SchedulerController.RunMode.PLAN) "正在按计划运行" else "正在运行当前 App", style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (runState == RunState.ManualPaused) Button(onClick = onResume) { Text("继续") }
                else OutlinedButton(onClick = onPause, enabled = active) { Text("暂停") }
                OutlinedButton(onClick = onStop, enabled = active) { Text("停止") }
            }
            Text(runState.displayText(), fontWeight = FontWeight.SemiBold)
            if (runMessage != null) Text(runMessage, color = Red, style = MaterialTheme.typography.bodySmall)
            Text(
                "上滑 ${stats.swipes} 次 · 回看 ${stats.revisits} · 长停留 ${stats.longDwells} · 补滑 ${stats.shortSwipes}\n" +
                    "会话 ${stats.sessions} 个 · 休息 ${stats.rests} 次 · 最近停留 ${"%.1f".format(stats.lastDwellMs / 1000.0)} s",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(quickTest, onQuickTest, enabled = canStart)
                Text("  测试模式：会话 2 分钟、休息 1 分钟", style = MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(fixedSeed, onFixedSeed, enabled = canStart)
                Text("  调试：固定随机种子", style = MaterialTheme.typography.bodySmall)
            }
            if (runState == RunState.Stopped) Text("已停止；再次开始会重新开始（按计划运行时，今天已完成的项会跳过）。", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun StatusCard(runState: RunState, permissions: PermissionSnapshot, gestureIssue: String?, lenient: Boolean, onIgnorePageType: (Boolean) -> Unit, onOpenCalibration: () -> Unit) {
    val color = when (runState) {
        is RunState.Error -> Red
        RunState.Idle -> Green
        else -> Grey
    }
    Card(colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.12f))) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Dot(color)
            Column {
                Text(runState.displayText(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (runState is RunState.Error && !permissions.accessibilityEnabled) {
                    Text("请先在下方开启无障碍服务", style = MaterialTheme.typography.bodySmall)
                }
                if (runState is RunState.AutoPaused && runState.reason == com.pddhelper.autoswipe.state.AutoPauseReason.GESTURE_UNAVAILABLE) {
                    Text("原因：${gestureIssue ?: "未记录（请再试一次）"}", style = MaterialTheme.typography.bodySmall)
                }
                if (runState is RunState.AutoPaused && runState.reason != com.pddhelper.autoswipe.state.AutoPauseReason.GESTURE_UNAVAILABLE && runState.reason.showsDetail) {
                    Text(gestureIssue ?: "已拦截一次点击", style = MaterialTheme.typography.bodySmall)
                    if (runState.reason == com.pddhelper.autoswipe.state.AutoPauseReason.OVERHEAT) {
                        Text("降温后会自动继续；也可以确认无误后点“暂停”再“继续”。过热阈值可在“统计 → 长稳与设备保护”里调整。", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("出于安全考虑，这类暂停不会自动继续：确认无误后点“暂停”再“继续”，或停止运行检查规则。", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (runState is RunState.AutoPaused && runState.reason in PAGE_REASONS) {
                    Text("这是页面类型判断引起的暂停。想不管什么页面都继续上滑，可开启“忽略页面类型”；或停止运行后做“页面校准”。", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!lenient) Button(onClick = { onIgnorePageType(true) }) { Text("忽略页面类型") }
                        OutlinedButton(onClick = onOpenCalibration) { Text("去校准") }
                    }
                }
            }
        }
    }
}

/**
 * 视觉兜底状态（第 12 轮）：Android 8～10 上明确告诉用户不可用（降级提示）；11+ 上显示最近一次截图/OCR 的问题（如升级后需重开无障碍服务）。
 * 不是权限，不需要用户操作就能用；只在节点树里找不到目标时才按需截图。
 */
@Composable
private fun VisionCard() {
    val problem = com.pddhelper.autoswipe.vision.VisionSupport.problem()
    Card {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Dot(if (problem == null) Green else Amber)
            Column(modifier = Modifier.weight(1f)) {
                Text("视觉兜底（截图 + 离线 OCR）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    problem ?: "可用：规则里的 ocr: 选择器、节点里找不到的“×”按钮会按需截图并在本机识别，截图不保存",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (problem == null) Color.Unspecified else Amber,
                )
            }
        }
    }
}

@Composable
private fun PermissionItem(title: String, desc: String, granted: Boolean, onClick: () -> Unit) {
    Card {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Dot(if (granted) Green else Grey)
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(desc, style = MaterialTheme.typography.bodySmall)
                Text(
                    if (granted) "已开启" else "未开启",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (granted) Green else Red,
                )
            }
            if (!granted) Button(onClick = onClick) { Text("去开启") }
            else OutlinedButton(onClick = onClick) { Text("查看") }
        }
    }
}

/** Android 13+ 侧载应用开启无障碍前，需先"允许受限设置"。 */
@Composable
private fun RestrictedSettingsGuide(onOpenAppDetails: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "无法开启无障碍？（Android 13 及以上）",
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
            )
            Text(
                "侧载安装的应用，系统会把无障碍选项置灰并提示“受限制的设置”。需要先放开限制：",
                style = MaterialTheme.typography.bodySmall,
            )
            GuideStep(1, "点下方按钮，打开本应用的“应用信息”页。")
            GuideStep(2, "点击右上角“⋮”菜单（部分系统在页面底部或“更多”里）。")
            GuideStep(3, "选择“允许受限设置”，按提示验证锁屏密码或指纹。")
            GuideStep(4, "返回本页，点上方无障碍的“去开启”，在列表里找到“拼多多上滑助手”并打开。")
            Text(
                "提示：若“⋮”菜单里没有该选项，请先回到无障碍设置点击一次本应用（会弹出受限提示），再回来重试。",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = onOpenAppDetails, modifier = Modifier.fillMaxWidth()) { Text("打开应用信息页") }
        }
    }
}

@Composable
private fun GuideStep(index: Int, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        Text(
            "$index",
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
                .padding(top = 2.dp),
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Dot(color: Color) {
    Spacer(Modifier.size(14.dp).clip(CircleShape).background(color))
}
