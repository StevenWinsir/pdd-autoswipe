package com.pddhelper.autoswipe.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.pddhelper.autoswipe.engine.gesture.DoubleRange
import com.pddhelper.autoswipe.engine.gesture.GestureParams
import com.pddhelper.autoswipe.engine.gesture.GestureStats
import com.pddhelper.autoswipe.engine.gesture.Handedness
import com.pddhelper.autoswipe.engine.gesture.ScatterSummary
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.RunStateHub
import com.pddhelper.autoswipe.state.displayText
import java.util.Locale

@Composable
fun GestureTestScreen(vm: GestureTestViewModel, onBack: () -> Unit) {
    val ui by vm.ui.collectAsState()
    val counters by GestureStats.counters.collectAsState()
    val runState by RunStateHub.state.collectAsState()
    val connected = runState !is RunState.Error
    var summary by remember { mutableStateOf<ScatterSummary?>(null) }
    var showParams by remember { mutableStateOf(false) }
    val canvas = remember { mutableStateOf<TraceCanvasView?>(null) }
    val area = { canvas.value?.areaOnScreen() }
    val canRun = connected && !ui.busy && ui.errors.isEmpty()

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ 返回") }
            Text("手势测试页", style = MaterialTheme.typography.titleMedium)
        }

        AndroidView(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = { ctx ->
                TraceCanvasView(ctx).also { v ->
                    v.onSummaryChanged = { summary = it }
                    canvas.value = v
                }
            },
        )

        Column(
            Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                (if (connected) "服务已连接" else "无障碍服务未连接：${runState.displayText()}") + " · ${ui.message}" +
                    (if (ui.progress.isNotEmpty()) "（${ui.progress}）" else ""),
                style = MaterialTheme.typography.bodySmall,
                color = if (connected) Color.Unspecified else Color(0xFFD32F2F),
            )
            Text(
                "完成 ${counters.completed} · 取消 ${counters.cancelled} · 拒绝 ${counters.rejected} · 忙 ${counters.busy}",
                style = MaterialTheme.typography.bodySmall,
            )
            summary?.let {
                Text(
                    String.format(
                        Locale.US, "起点散点 n=%d：均值 X %.0f%% Y %.0f%%，标准差 X %.1f%% Y %.1f%%，不同位置 %d",
                        it.count, it.meanXPct, it.meanYPct, it.sdXPct, it.sdYPct, it.distinctCells,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            ui.errors.forEach { Text("参数错误 · ${it.message}", style = MaterialTheme.typography.bodySmall, color = Color(0xFFD32F2F)) }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.runOnce(area) }, enabled = canRun) { Text("执行一次") }
                Button(onClick = { vm.runBatch(50, area) }, enabled = canRun) { Text("连续 50 次") }
                OutlinedButton(onClick = vm::stop, enabled = ui.busy) { Text("停止") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.runOnForeground(5) }, enabled = canRun) { Text("5 秒后在前台应用执行") }
                OutlinedButton(onClick = { canvas.value?.clear() }) { Text("清空画布") }
                TextButton(onClick = { showParams = !showParams }) { Text(if (showParams) "收起参数" else "调参数") }
            }
            if (showParams) ParamPanel(ui.params, vm::updateParams, vm::resetParams)
        }
    }
}

@Composable
private fun ParamPanel(p: GestureParams, onChange: (GestureParams) -> Unit, onReset: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("左右手", style = MaterialTheme.typography.labelMedium)
            FilterChip(p.handedness == Handedness.RIGHT, { onChange(p.copy(handedness = Handedness.RIGHT)) }, { Text("右手") })
            FilterChip(p.handedness == Handedness.LEFT, { onChange(p.copy(handedness = Handedness.LEFT)) }, { Text("左手") })
            TextButton(onClick = onReset) { Text("恢复默认") }
        }
        RangeRow("起点 X（屏宽 %）", p.startX, 0.0..100.0) { r ->
            onChange(p.copy(startX = r, startXCenter = p.startXCenter.coerceIn(r.min, r.max)))
        }
        RangeRow("起点 Y（屏高 %）", p.startY, 0.0..100.0) { onChange(p.copy(startY = it)) }
        RangeRow("终点 Y（屏高 %）", p.endY, 0.0..100.0) { onChange(p.copy(endY = it)) }
        RangeRow("横向偏移（屏宽 %）", p.lateralOffset, -30.0..30.0) { onChange(p.copy(lateralOffset = it)) }
        RangeRow("弯曲度（屏宽 %）", p.curvature, 0.0..20.0) { onChange(p.copy(curvature = it)) }
        RangeRow("滑动时长（ms）", p.durationMs, 50.0..1500.0) { onChange(p.copy(durationMs = it)) }
        Text("最小滑动距离：${p.minDistance.toInt()}% 屏高", style = MaterialTheme.typography.labelMedium)
        Slider(
            value = p.minDistance.toFloat(), onValueChange = { onChange(p.copy(minDistance = it.toDouble())) },
            valueRange = 5f..90f,
        )
    }
}

@Composable
private fun RangeRow(label: String, value: DoubleRange, bounds: ClosedFloatingPointRange<Double>, onChange: (DoubleRange) -> Unit) {
    Text(
        String.format(Locale.US, "%s：%.0f ～ %.0f", label, value.min, value.max),
        style = MaterialTheme.typography.labelMedium,
    )
    RangeSlider(
        value = value.min.toFloat()..value.max.toFloat(),
        onValueChange = { onChange(DoubleRange(Math.round(it.start).toDouble(), Math.round(it.endInclusive).toDouble())) },
        valueRange = bounds.start.toFloat()..bounds.endInclusive.toFloat(),
    )
}
