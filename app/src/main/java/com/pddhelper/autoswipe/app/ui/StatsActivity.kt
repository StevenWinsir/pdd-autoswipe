package com.pddhelper.autoswipe.app.ui

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pddhelper.autoswipe.data.AppData
import com.pddhelper.autoswipe.data.DebugLog
import com.pddhelper.autoswipe.data.LogExporter
import com.pddhelper.autoswipe.stats.SessionRecord
import com.pddhelper.autoswipe.stats.SessionRepository
import com.pddhelper.autoswipe.stats.StatsFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 运行统计页 + 调试日志（开关 / 导出 / 清除），第 6 轮。 */
class StatsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { StatsScreen(onBack = { finish() }) } }
    }
}

private val TIME_FMT = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

@Composable
private fun StatsScreen(onBack: () -> Unit) {
    val records by SessionRepository.records.collectAsState()
    val settings by AppData.settings.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var expandedId by rememberSaveable { mutableStateOf<Long?>(null) }

    SubScreen("运行统计", onBack) {
        Card {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("调试日志", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(settings.debugLogEnabled, { on -> AppData.updateSettings { it.copy(debugLogEnabled = on) } })
                    Text("  记录调试日志（每次滑动的起终点、时长、停留）", style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    "日志只在本机，只保留最近 7 天，不含页面文字（点击只记控件 id/类名与节点路径，被拦截的点击只记禁点词）。每次运行以 [RUN 开始时间] 标记，可与下方记录对照。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { LogExporter.export(context.applicationContext) }
                            Toast.makeText(context, r.message, Toast.LENGTH_LONG).show()
                        }
                    }) { Text("导出到下载目录") }
                    OutlinedButton(onClick = {
                        DebugLog.clear()
                        Toast.makeText(context, "已清除日志", Toast.LENGTH_SHORT).show()
                    }) { Text("清除日志") }
                }
            }
        }

        Card {
            var samples by remember { mutableStateOf(com.pddhelper.autoswipe.data.PopupSamples.count(context)) }
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("未知弹窗采样（$samples）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "引擎遇到认不出的弹窗时会自动保存当时的页面结构与文字（只在本机私有目录，最多 ${com.pddhelper.autoswipe.data.PopupSamples.MAX_FILES} 份），" +
                        "用来补充弹窗规则。导出的文件含页面文字，注意不要外传。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = samples > 0, onClick = {
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { com.pddhelper.autoswipe.data.PopupSamples.exportAll(context.applicationContext) }
                            Toast.makeText(context, r.message, Toast.LENGTH_LONG).show()
                        }
                    }) { Text("导出到下载目录") }
                    OutlinedButton(enabled = samples > 0, onClick = {
                        com.pddhelper.autoswipe.data.PopupSamples.clear(context)
                        samples = 0
                        Toast.makeText(context, "已清除采样", Toast.LENGTH_SHORT).show()
                    }) { Text("清除采样") }
                }
            }
        }

        StabilityCard()

        AppSummaryCard(records)

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("最近会话（${records.size}）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (records.isNotEmpty()) TextButton(onClick = { confirmClear = true }) { Text("清空") }
        }
        if (records.isEmpty()) {
            Text("还没有运行记录。点“开始”运行一次后，这里会出现每次会话的统计。", style = MaterialTheme.typography.bodyMedium)
        }
        records.forEach { r ->
            SessionCard(r, expanded = expandedId == r.startedAtMs, onToggle = {
                expandedId = if (expandedId == r.startedAtMs) null else r.startedAtMs
            })
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空统计？") },
            text = { Text("将删除全部会话统计记录，无法恢复（调试日志不受影响）。") },
            confirmButton = { TextButton(onClick = { SessionRepository.clear(); confirmClear = false }) { Text("清空") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun SessionCard(r: SessionRecord, expanded: Boolean, onToggle: () -> Unit) {
    val start = TIME_FMT.format(Instant.ofEpochMilli(r.startedAtMs).atZone(ZoneId.systemDefault()))
    Card(Modifier.fillMaxWidth().clickable(onClick = onToggle)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("$start · ${StatsFormat.duration(r.durationMs)}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text("上滑 ${r.swipes} 次 · ${r.profileName} · ${r.cause.label}", style = MaterialTheme.typography.bodyMedium)
            if (expanded) {
                Text(
                    "回看 ${r.revisits} · 长停留 ${r.longDwells} · 补滑 ${r.shortSwipes}\n" +
                        "节奏会话 ${r.rhythmSessions} 个 · 休息 ${r.rests} 次\n" +
                        "手动暂停 ${r.manualPauses} 次 · 自动暂停 ${r.autoPauses} 次 · 手势取消 ${r.gestureCancels} 次",
                    style = MaterialTheme.typography.bodyMedium,
                )
                val shares = StatsFormat.reasonShares(r)
                if (shares.isNotEmpty()) {
                    Text("自动暂停原因分布", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    shares.forEach { Text("• ${it.reason.label}：${it.count} 次（${it.percent}%）", style = MaterialTheme.typography.bodyMedium) }
                }
                if (r.apps.isNotEmpty()) {
                    Text(if (r.planned) "按计划运行 · 各项明细" else "按 App / 任务明细", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    r.apps.forEach { a -> Text("• " + appLine(a), style = MaterialTheme.typography.bodyMedium) }
                }
                Text("日志标记：[RUN ${r.tag()}]", style = MaterialTheme.typography.bodySmall)
            } else {
                Text("点击查看详情", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** 一行明细："抖音极速版 · 看广告领奖励：12 分 30 秒 · ad_reward +3 · L1×2 L3×1 · 暂停 1 次 · 已完成"。 */
private fun appLine(a: com.pddhelper.autoswipe.stats.AppStat): String = buildList {
    add("${a.ruleName} · ${a.taskName}：${StatsFormat.duration(a.runningMs)}")
    a.counts.forEach { (k, v) -> add("$k +$v") }
    if (a.recoveries.isNotEmpty()) add(a.recoveries.toSortedMap().entries.joinToString(" ") { "L${it.key}×${it.value}" })
    val p = a.pauses.values.sum()
    if (p > 0) add("自动暂停 $p 次（" + a.pauses.entries.joinToString("、") { "${it.key.label} ${it.value}" } + "）")
    a.result?.let { add(it.label) }
}.joinToString(" · ")

/**
 * 按 App 汇总（第 11 轮，交接书 2.11）：最近 7 天各 App 的运行时长、计数器增加、恢复阶梯次数、自动暂停次数，
 * 以及规则健康度（2.10）。只统计记录了明细的运行（v2.2.0 起）。
 */
@Composable
private fun AppSummaryCard(records: List<SessionRecord>) {
    val since = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
    val sums = remember(records) { com.pddhelper.autoswipe.stats.AppStatsAggregate.byApp(records.filter { it.startedAtMs >= since }) }
    val rules = remember { com.pddhelper.autoswipe.service.foreground.SchedulerController.ruleSet().first }
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("按 App（近 7 天）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (sums.isEmpty()) Text("还没有按 App 的统计（v2.2.0 起记录）。", style = MaterialTheme.typography.bodySmall)
            sums.forEach { s ->
                Text(s.ruleName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                val parts = buildList {
                    add("运行 ${StatsFormat.duration(s.runningMs)}")
                    s.counts.forEach { (k, v) -> add("$k +$v") }
                    if (s.recoveries.isNotEmpty()) add("恢复 " + s.recoveries.toSortedMap().entries.joinToString(" ") { "L${it.key}×${it.value}" })
                    if (s.pauses > 0) add("自动暂停 ${s.pauses} 次")
                }
                Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                if (s.tasks.size > 1) s.tasks.forEach { t -> Text("  · ${t.taskName}：${StatsFormat.duration(t.runningMs)}" + t.counts.entries.joinToString("") { " · ${it.key} +${it.value}" }, style = MaterialTheme.typography.bodySmall) }
                rules?.byId(s.ruleId)?.let { rule ->
                    val h = com.pddhelper.autoswipe.service.foreground.SchedulerController.health(rule)
                    Text(h.summary(), style = MaterialTheme.typography.bodySmall, color = if (h.healthy) androidx.compose.ui.graphics.Color(0xFF9E9E9E) else androidx.compose.ui.graphics.Color(0xFFB8860B))
                    h.warnings.forEach { Text("⚠ $it", style = MaterialTheme.typography.bodySmall, color = androidx.compose.ui.graphics.Color(0xFFB8860B)) }
                }
            }
        }
    }
}
