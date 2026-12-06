package com.pddhelper.autoswipe.app.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.pddhelper.autoswipe.data.AppData
import com.pddhelper.autoswipe.monitor.CrashRecorder
import com.pddhelper.autoswipe.monitor.DeviceGuardConfig
import com.pddhelper.autoswipe.monitor.ExitHistory
import com.pddhelper.autoswipe.monitor.ExitReasons
import com.pddhelper.autoswipe.monitor.LongRunReport
import com.pddhelper.autoswipe.monitor.LongRunStore
import com.pddhelper.autoswipe.service.foreground.SchedulerController
import com.pddhelper.autoswipe.stats.StatsFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val FMT = DateTimeFormatter.ofPattern("MM-dd HH:mm")
private val WARN = Color(0xFFB8860B)
private val MUTED = Color(0xFF9E9E9E)

private fun time(ms: Long) = FMT.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

/**
 * 第 13 轮：长稳与设备保护（统计页）。
 * 设备保护阈值、运行中的实时电量/温度/内存、最近的长稳报告、异常退出与崩溃记录、自检入口。
 */
@Composable
fun StabilityCard() {
    val context = LocalContext.current
    val settings by AppData.settings.collectAsState()
    val live by SchedulerController.lastSample.collectAsState()
    var reports by remember { mutableStateOf(LongRunStore.all(context)) }
    var exits by remember { mutableStateOf(ExitHistory.stored(context)) }
    var crash by remember { mutableStateOf(CrashRecorder.last(context)) }

    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("长稳与设备保护", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

            DeviceGuardEditor(settings.deviceGuard) { c -> AppData.updateSettings { it.copy(deviceGuard = c) } }

            live?.let { s ->
                val parts = buildList {
                    if (s.batteryPct >= 0) add("电量 ${s.batteryPct}%" + if (s.charging) "（充电中）" else "")
                    s.tempDeciC?.let { add(String.format(Locale.US, "电池 %.1f ℃", it / 10.0)) }
                    add("内存 ${s.memKb / 1024} MB")
                }
                Text("运行中：" + parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }

            Text("长稳报告（最近 ${reports.size} 次运行）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (reports.isEmpty()) {
                Text("运行超过 1 分钟后，这里会出现内存趋势、每小时耗电和最高温度。", style = MaterialTheme.typography.bodySmall)
            }
            reports.take(5).forEach { r -> ReportRow(r) }

            Text("异常退出记录", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (exits.isEmpty() && crash == null) {
                Text(
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) "没有记录到被系统终止或崩溃。"
                    else "没有记录到崩溃（Android 11 以下无法读取系统的终止原因）。",
                    style = MaterialTheme.typography.bodySmall, color = MUTED,
                )
            }
            crash?.let { (at, text) ->
                Text("${time(at)} 应用崩溃：" + text.lineSequence().first().take(120), style = MaterialTheme.typography.bodySmall, color = WARN)
            }
            exits.take(5).forEach { e ->
                Text(
                    "${time(e.atMs)} ${e.label}" + (if (e.wasForeground) "（运行在前台时）" else "（在后台时）") +
                        (if (e.pssKb > 0) " · 内存 ${e.pssKb / 1024} MB" else "") +
                        (ExitReasons.advice(e)?.let { "\n  建议：$it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = WARN,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { context.startActivity(Intent(context, SelfTestActivity::class.java)) }) { Text("运行自检") }
                OutlinedButton(
                    enabled = reports.isNotEmpty() || exits.isNotEmpty() || crash != null,
                    onClick = {
                        LongRunStore.clear(context); ExitHistory.clear(context); CrashRecorder.clear(context)
                        reports = emptyList(); exits = emptyList(); crash = null
                    },
                ) { Text("清除记录") }
            }
            Text(
                "自检会在本机检查内置规则、安全闸门、各种存档格式与离线 OCR 是否正常（正式版经过混淆，升级后建议跑一次）。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ReportRow(r: LongRunReport) {
    val line1 = buildList {
        add("${time(r.startedAtWall)} · ${StatsFormat.duration(r.durationMs)}")
        add("内存 ${r.memStartMb}→${r.memEndMb} MB（峰值 ${r.memMaxMb}）")
        r.memSlopeMbPerH?.let { add(String.format(Locale.US, "趋势 %+.1f MB/时", it)) }
    }.joinToString(" · ")
    val line2 = buildList {
        r.drainPctPerH?.let { add(String.format(Locale.US, "耗电 %.1f%%/时", it)) }
            ?: if (r.batteryStart >= 0) add("电量 ${r.batteryStart}%→${r.batteryEnd}%（充电或时间太短，不计耗电）") else Unit
        r.maxTempDeciC?.let { add(String.format(Locale.US, "最高 %.1f ℃", it / 10.0)) }
        if (r.threadsStart >= 0) add("线程 ${r.threadsStart}→${r.threadsMax}")
    }.joinToString(" · ")
    Text(line1, style = MaterialTheme.typography.bodySmall)
    if (line2.isNotEmpty()) Text("  $line2", style = MaterialTheme.typography.bodySmall)
    if (r.stable) Text("  平稳", style = MaterialTheme.typography.bodySmall, color = MUTED)
    else r.warnings.forEach { Text("  ⚠ $it", style = MaterialTheme.typography.bodySmall, color = WARN) }
}

@Composable
private fun DeviceGuardEditor(current: DeviceGuardConfig, onChange: (DeviceGuardConfig) -> Unit) {
    var batt by remember(current.lowBatteryPct) { mutableStateOf(current.lowBatteryPct.toString()) }
    var temp by remember(current.overheatC) { mutableStateOf(current.overheatC.toString()) }
    val candidate = DeviceGuardConfig(batt.toIntOrNull() ?: -1, temp.toIntOrNull() ?: -1)
    val err = DeviceGuardConfig.validate(candidate)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            batt, { v -> batt = v.filter(Char::isDigit).take(2); DeviceGuardConfig(batt.toIntOrNull() ?: -1, current.overheatC).let { if (DeviceGuardConfig.validate(it) == null) onChange(it) } },
            label = { Text("低电量停止 %") }, singleLine = true, isError = err != null && batt.toIntOrNull()?.let { it != 0 && it !in DeviceGuardConfig.BATTERY_RANGE } != false,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.width(150.dp),
        )
        OutlinedTextField(
            temp, { v -> temp = v.filter(Char::isDigit).take(2); DeviceGuardConfig(current.lowBatteryPct, temp.toIntOrNull() ?: -1).let { if (DeviceGuardConfig.validate(it) == null) onChange(it) } },
            label = { Text("过热暂停 ℃") }, singleLine = true, isError = err != null && temp.toIntOrNull()?.let { it != 0 && it !in DeviceGuardConfig.TEMP_RANGE } != false,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.width(150.dp),
        )
    }
    Text(
        err?.let { "$it（未生效）" } ?: DeviceGuardConfig.describe(current) + "。填 0 关闭。",
        style = MaterialTheme.typography.bodySmall,
        color = if (err != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
