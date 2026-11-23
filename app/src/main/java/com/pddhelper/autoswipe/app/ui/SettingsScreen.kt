package com.pddhelper.autoswipe.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pddhelper.autoswipe.data.ParamProfile
import com.pddhelper.autoswipe.engine.gesture.DoubleRange
import com.pddhelper.autoswipe.engine.gesture.Handedness
import com.pddhelper.autoswipe.engine.gesture.ParamError
import java.util.Locale

@Composable
fun SettingsScreen(vm: SettingsViewModel, onBack: () -> Unit) {
    val ui by vm.ui.collectAsState()
    val profiles by vm.profiles.collectAsState()
    val activeId by vm.activeId.collectAsState()
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val selected = profiles.find(ui.selectedId)
    val readOnly = selected?.builtIn != false

    Column(
        modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ 返回") }
            Text("参数设置与方案管理", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }

        // ---------------- 方案列表 ----------------
        Text("方案", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        profiles.all.forEach { p ->
            val tags = buildList {
                if (p.builtIn) add("内置只读")
                if (p.id == profiles.defaultId) add("默认")
                if (p.id == activeId) add("使用中")
            }.joinToString(" · ")
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (p.id == ui.selectedId) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                ),
            ) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontWeight = FontWeight.SemiBold)
                        if (tags.isNotEmpty()) Text(tags, style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedButton(onClick = { vm.select(p.id) }, enabled = p.id != ui.selectedId) {
                        Text(if (p.builtIn) "查看" else "编辑")
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = vm::copy) { Text("复制") }
            OutlinedButton(onClick = { renaming = true }, enabled = !readOnly) { Text("重命名") }
            OutlinedButton(onClick = { deleting = true }, enabled = !readOnly) { Text("删除") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = vm::setDefault, enabled = ui.selectedId != profiles.defaultId) { Text("设为默认") }
            OutlinedButton(onClick = vm::useNow, enabled = ui.selectedId != activeId) { Text("现在使用") }
        }
        if (readOnly) {
            Text("内置模板只读。想自定义参数：点下面按钮复制出一份可修改的副本，改完点“保存”，再点“现在使用”。", style = MaterialTheme.typography.bodySmall)
            Button(onClick = vm::copy, modifier = Modifier.fillMaxWidth()) { Text("复制为我的方案并自定义") }
        }

        ui.message?.let { m ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(m, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = vm::dismissMessage) { Text("知道了") }
                }
            }
        }

        // ---------------- 参数编辑 ----------------
        ParamEditor(ui.draft, ui.errors, readOnly, vm::edit)

        if (!readOnly) {
            Button(onClick = vm::saveOrExplain, modifier = Modifier.fillMaxWidth()) {
                Text(if (ui.errors.isEmpty()) "保存" else "保存（有 ${ui.errors.size} 项错误）")
            }
            if (ui.dirty) Text("有未保存的修改。运行中保存当前使用的方案，下一次滑动起生效。", style = MaterialTheme.typography.bodySmall)
        }
    }

    if (renaming) RenameDialog(ui.draft.name, onDismiss = { renaming = false }) { vm.rename(it); renaming = false }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text("删除方案？") },
        text = { Text("“${ui.draft.name}”将被永久删除，无法恢复。") },
        confirmButton = { TextButton(onClick = { vm.delete(); deleting = false }) { Text("删除") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("取消") } },
    )
}

@Composable
private fun RenameDialog(current: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var text by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名方案") },
        text = { OutlinedTextField(text, { text = it.replace("\n", "") }, singleLine = true, label = { Text("方案名称") }) },
        confirmButton = { TextButton(onClick = { onOk(text) }) { Text("确定") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

// ===================================================================== 参数编辑器

@Composable
private fun ParamEditor(p: ParamProfile, errors: List<ParamError>, readOnly: Boolean, onEdit: (ParamProfile) -> Unit) {
    val g = p.gesture
    val s = p.scheduler
    fun err(vararg fields: String) = errors.filter { it.field in fields }.joinToString("；") { it.message }.ifEmpty { null }
    fun g2(n: com.pddhelper.autoswipe.engine.gesture.GestureParams) = onEdit(p.copy(gesture = n))
    fun s2(n: com.pddhelper.autoswipe.engine.scheduler.SchedulerParams) = onEdit(p.copy(scheduler = n))
    val on = !readOnly

    err("name")?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

    Section("滑动位置与轨迹")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("左右手习惯", style = MaterialTheme.typography.labelLarge)
        FilterChip(g.handedness == Handedness.RIGHT, { g2(g.copy(handedness = Handedness.RIGHT)) }, { Text("右手") }, enabled = on)
        FilterChip(g.handedness == Handedness.LEFT, { g2(g.copy(handedness = Handedness.LEFT)) }, { Text("左手") }, enabled = on)
    }
    Hint("影响起点 X 偏向、横向偏移和曲线弯曲的方向。")
    RangeParam("起点 X", "屏宽 %", g.startX, 0.0..100.0, 0, err("startX", "startXCenter"), on) { g2(g.copy(startX = it)) }
    Hint("手指起点的横向范围，越集中于中部越自然。")
    RangeParam("起点 Y", "屏高 %", g.startY, 0.0..100.0, 0, err("startY"), on) { g2(g.copy(startY = it)) }
    RangeParam("终点 Y", "屏高 %", g.endY, 0.0..100.0, 0, err("endY"), on) { g2(g.copy(endY = it)) }
    ValueParam("最小滑动距离", "屏高 %", g.minDistance, 5.0..90.0, 0, err("minDistance"), on) { g2(g.copy(minDistance = it)) }
    Hint("起点与终点的垂直距离下限；太短的组合会被拒绝保存。")
    RangeParam("横向偏移", "屏宽 %", g.lateralOffset, -30.0..30.0, 0, err("lateralOffset"), on) { g2(g.copy(lateralOffset = it)) }
    Hint("终点相对起点的水平偏移，右手默认略偏右。")
    RangeParam("曲线弯曲度", "屏宽 %", g.curvature, 0.0..20.0, 0, err("curvature"), on) { g2(g.copy(curvature = it)) }
    RangeParam("滑动时长", "毫秒", g.durationMs, 50.0..1500.0, 0, err("durationMs"), on) { g2(g.copy(durationMs = it)) }
    Hint("一次滑动从按下到抬起的耗时。")

    Section("停留节奏")
    RangeParam("停留最短～最长", "秒", DoubleRange(s.dwellMinS, s.dwellMaxS), 0.3..60.0, 1, err("dwellMinS"), on) {
        s2(s.copy(dwellMinS = it.min, dwellMaxS = it.max))
    }
    ValueParam("停留平均值", "秒", s.dwellMeanS, 0.3..60.0, 1, err("dwellMeanS"), on) { s2(s.copy(dwellMeanS = it)) }
    Hint("每次上滑之间的间隔。按截断对数正态分布抽样；平均值必须落在最短和最长之间。滑块和输入框可互相调整；输入框可填任意精确值（如 1、2.5）。想要“每次间隔 1～3 秒”：最短 1、最长 3、平均 2，并把长停留概率设为 0。")

    Section("偶发行为（概率总和 ≤ 20%）")
    ValueParam("回看概率", "%", s.revisitProb, 0.0..20.0, 1, err("revisitProb", "totalProb"), on) { s2(s.copy(revisitProb = it)) }
    ValueParam("长停留概率", "%", s.longDwellProb, 0.0..20.0, 1, err("longDwellProb", "totalProb"), on) { s2(s.copy(longDwellProb = it)) }
    ValueParam("短滑补滑概率", "%", s.shortSwipeProb, 0.0..20.0, 1, err("shortSwipeProb", "totalProb"), on) { s2(s.copy(shortSwipeProb = it)) }
    Hint("回看：下滑后再上滑；长停留：停留放大；补滑：故意滑短被弹回再补滑。同一轮至多一种。")
    RangeParam("长停留时长", "秒", s.longDwellS, 10.0..300.0, 0, err("longDwellS"), on) { s2(s.copy(longDwellS = it)) }
    RangeParam("短滑距离", "屏高 %", s.shortSwipeDistance, 3.0..19.0, 0, err("shortSwipeDistance"), on) { s2(s.copy(shortSwipeDistance = it)) }
    Hint("必须低于拼多多的翻页阈值（约 15%～20%），需真机标定。")

    Section("会话节奏")
    RangeParam("会话时长", "分钟", s.sessionMin, 1.0..120.0, 0, err("sessionMin"), on) { s2(s.copy(sessionMin = it)) }
    RangeParam("休息时长", "分钟", s.restMin, 1.0..60.0, 0, err("restMin"), on) { s2(s.copy(restMin = it)) }
    ValueParam("总运行上限", "分钟", s.totalLimitMin, 10.0..600.0, 0, err("totalLimitMin"), on) { s2(s.copy(totalLimitMin = it)) }
    Hint("会话到点自动休息，休息后继续；总运行上限到点自动停止。")
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

private fun fmt(v: Double, decimals: Int) = String.format(Locale.US, "%.${decimals}f", v)

private fun round(v: Float, decimals: Int): Double {
    val k = Math.pow(10.0, decimals.toDouble())
    return Math.round(v * k) / k
}

/** 双端滑块：标题 + 当前数值 + 错误提示（错误时标题与数值变红）。 */
@Composable
private fun RangeParam(
    title: String, unit: String, value: DoubleRange, bounds: ClosedFloatingPointRange<Double>,
    decimals: Int, error: String?, enabled: Boolean, onChange: (DoubleRange) -> Unit,
) {
    val color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Text("$title：${fmt(value.min, decimals)} ～ ${fmt(value.max, decimals)} $unit", style = MaterialTheme.typography.labelLarge, color = color)
    RangeSlider(
        value = value.min.toFloat().coerceIn(bounds.start.toFloat(), bounds.endInclusive.toFloat())..
            value.max.toFloat().coerceIn(bounds.start.toFloat(), bounds.endInclusive.toFloat()),
        onValueChange = { onChange(DoubleRange(round(it.start, decimals), round(it.endInclusive, decimals))) },
        valueRange = bounds.start.toFloat()..bounds.endInclusive.toFloat(),
        enabled = enabled,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NumberField("最小", value.min, decimals.coerceAtLeast(1), enabled, Modifier.weight(1f)) { onChange(DoubleRange(it, value.max)) }
        NumberField("最大", value.max, decimals.coerceAtLeast(1), enabled, Modifier.weight(1f)) { onChange(DoubleRange(value.min, it)) }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun ValueParam(
    title: String, unit: String, value: Double, bounds: ClosedFloatingPointRange<Double>,
    decimals: Int, error: String?, enabled: Boolean, onChange: (Double) -> Unit,
) {
    val color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Text("$title：${fmt(value, decimals)} $unit", style = MaterialTheme.typography.labelLarge, color = color)
    Slider(
        value = value.toFloat().coerceIn(bounds.start.toFloat(), bounds.endInclusive.toFloat()),
        onValueChange = { onChange(round(it, decimals)) },
        valueRange = bounds.start.toFloat()..bounds.endInclusive.toFloat(),
        enabled = enabled,
    )
    NumberField("数值", value, decimals.coerceAtLeast(1), enabled, Modifier.fillMaxWidth()) { onChange(it) }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
}
