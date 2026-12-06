package com.pddhelper.autoswipe.app.ui

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pddhelper.autoswipe.automation.plan.DayPlan
import com.pddhelper.autoswipe.automation.plan.PlanCheck
import com.pddhelper.autoswipe.automation.plan.PlanItem
import com.pddhelper.autoswipe.data.AppData
import com.pddhelper.autoswipe.data.CounterPrefs
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleSet
import com.pddhelper.autoswipe.service.foreground.SchedulerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 每日计划编辑页（第 11 轮，交接书 2.11）：添加、排序（上移/下移）、启用/停用、每项预算（时长区间或次数上限）、
 * 项间等待、"跳过健康度低的规则"、重新开始今天的计划。修改即保存；运行中修改下次"按计划运行"时生效。
 */
class PlanEditorActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { PlanEditorScreen(onBack = { finish() }) } }
    }
}

private val Amber = Color(0xFFB8860B)
private val RedText = Color(0xFFD32F2F)

@Composable
private fun PlanEditorScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val plan by AppData.plan.collectAsState()
    val settings by AppData.settings.collectAsState()
    var rules by remember { mutableStateOf<RuleSet?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<PlanItem?>(null) }
    var adding by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { rules = withContext(Dispatchers.IO) { SchedulerController.ruleSet().first } }
    val progress = remember(tick) { CounterPrefs.planProgress(context) }
    val counters = remember { CounterPrefs.counters(context) }
    val rows = remember(plan, rules, settings.enabledRules, tick) {
        PlanRows.of(plan, rules, { progress.get(it) }, counters::get, SchedulerController::isRuleEnabled, SchedulerController::health)
    }

    SubScreen("每日计划", onBack) {
        Text(
            "按计划运行时，从上到下依次执行启用的项：每项打开对应 App、跑完它的预算（时长或今日次数），回桌面等几秒再打开下一项。" +
                "某项连续多次恢复失败（规则可能失效）会自动跳过；今天已完成的项不会重跑。v1 的总运行上限、定时停止、会话休息仍作用于整个计划。",
            style = MaterialTheme.typography.bodySmall,
        )
        if (rows.isEmpty()) Text("还没有计划项。点下方“添加一项”。", style = MaterialTheme.typography.bodyMedium)
        rows.forEachIndexed { i, row ->
            Card {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${i + 1}. ${row.title}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(row.budget, style = MaterialTheme.typography.bodySmall)
                            Text("今日：${row.status}" + (row.today?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = row.item.enabled, onCheckedChange = { on -> AppData.updatePlan { it.update(row.item.copy(enabled = on)) } })
                    }
                    row.issues.forEach { Text("✕ $it", style = MaterialTheme.typography.bodySmall, color = RedText) }
                    row.healthWarnings.forEach {
                        Text("⚠ $it" + if (plan.skipUnhealthy) "（会被跳过）" else "", style = MaterialTheme.typography.bodySmall, color = Amber)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(enabled = i > 0, onClick = { AppData.updatePlan { it.move(row.item.id, -1) } }) { Text("上移") }
                        TextButton(enabled = i < rows.lastIndex, onClick = { AppData.updatePlan { it.move(row.item.id, 1) } }) { Text("下移") }
                        TextButton(onClick = { editing = row.item }) { Text("编辑") }
                        TextButton(onClick = { AppData.updatePlan { it.remove(row.item.id) } }) { Text("删除", color = RedText) }
                    }
                }
            }
        }
        Button(onClick = { adding = true }, enabled = rules != null, modifier = Modifier.fillMaxWidth()) { Text("添加一项") }

        Card {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("计划设置", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("项与项之间：回桌面后随机等待（秒）", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("最短", plan.gapS.start, 0, true, Modifier.weight(1f)) { v ->
                        AppData.updatePlan { p -> p.copy(gapS = v..maxOf(v, p.gapS.endInclusive)) }
                    }
                    NumberField("最长", plan.gapS.endInclusive, 0, true, Modifier.weight(1f)) { v ->
                        AppData.updatePlan { p -> p.copy(gapS = minOf(v, p.gapS.start)..v) }
                    }
                }
                PlanCheck.planIssues(plan).forEach { Text(it, color = RedText, style = MaterialTheme.typography.bodySmall) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(plan.skipUnhealthy, { on -> AppData.updatePlan { it.copy(skipUnhealthy = on) } })
                    Text("  跳过健康度低的规则（近 7 天经常认不出页面、点了没反应、多次放弃任务）", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(onClick = { confirmReset = true }) { Text("重新开始今天的计划") }
                Text("今天已完成/失败的项会重新跑；按天计数器（如今日已领次数）不受影响，次数已满的项仍会直接算完成。", style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    val set = rules
    if (set != null && (adding || editing != null)) {
        ItemDialog(
            rules = set,
            initial = editing,
            plan = plan,
            onDismiss = { adding = false; editing = null },
            onSave = { item ->
                AppData.updatePlan { p -> if (p.item(item.id) != null) p.update(item) else p.add(item) }
                adding = false
                editing = null
            },
        )
    }
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("重新开始今天的计划？") },
            text = { Text("清除今天每一项的完成状态和已用时长。") },
            confirmButton = {
                TextButton(onClick = {
                    CounterPrefs.planProgress(context).resetToday()
                    tick++
                    confirmReset = false
                    Toast.makeText(context, "已重置今天的计划进度", Toast.LENGTH_SHORT).show()
                }) { Text("重置") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("取消") } },
        )
    }
}

/** 添加/编辑一项：选 App（规则）→ 选任务 → 预算（可选的时长区间、可选的次数上限）。保存前用 [PlanCheck] 检查。 */
@Composable
private fun ItemDialog(rules: RuleSet, initial: PlanItem?, plan: DayPlan, onDismiss: () -> Unit, onSave: (PlanItem) -> Unit) {
    val candidates = remember(rules) { rules.rules.filter { !it.isWildcard } }
    var ruleId by remember { mutableStateOf(initial?.ruleId ?: candidates.firstOrNull()?.id) }
    val rule: Rule? = candidates.firstOrNull { it.id == ruleId }
    var taskId by remember { mutableStateOf(initial?.taskId ?: rule?.tasks?.firstOrNull()?.id) }
    if (rule != null && rule.tasks.none { it.id == taskId }) taskId = rule.tasks.first().id
    var useMinutes by remember { mutableStateOf(initial?.minutes != null) }
    var minMin by remember { mutableStateOf(initial?.minutes?.start ?: 20.0) }
    var minMax by remember { mutableStateOf(initial?.minutes?.endInclusive ?: 30.0) }
    var useCount by remember { mutableStateOf(initial?.maxCount != null) }
    var countText by remember { mutableStateOf(initial?.maxCount?.toString() ?: "") }

    val item = rule?.let {
        PlanItem(
            id = initial?.id ?: plan.newItemId(),
            ruleId = it.id,
            taskId = taskId ?: it.tasks.first().id,
            enabled = initial?.enabled ?: true,
            minutes = if (useMinutes) minMin..maxOf(minMin, minMax) else null,
            maxCount = if (useCount) countText.trim().toIntOrNull() ?: -1 else null,
        )
    }
    val issues = item?.let { PlanCheck.issues(it, rule, SchedulerController::isRuleEnabled) }.orEmpty()
    // 未启用的规则可以先加进计划（提示一下），其余问题必须先改
    val blocking = issues.filterNot { "未启用" in it }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "添加计划项" else "编辑计划项") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("App（规则）", fontWeight = FontWeight.SemiBold)
                if (candidates.isEmpty()) Text("没有可用的规则")
                candidates.forEach { r ->
                    Row(Modifier.fillMaxWidth().selectable(selected = r.id == ruleId, onClick = { ruleId = r.id }), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = r.id == ruleId, onClick = { ruleId = r.id })
                        Text("${r.name}（${r.packages.joinToString()}）", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (rule != null) {
                    Text("任务", fontWeight = FontWeight.SemiBold)
                    rule.tasks.forEach { t ->
                        val b = t.budget
                        val own = listOfNotNull(
                            b?.minutes?.let { "${it.start.toInt()}～${it.endInclusive.toInt()} 分钟" },
                            if (b?.counter != null && b.dailyMax != null) "每天 ${b.dailyMax} 次" else null,
                        ).joinToString("，").ifEmpty { "无预算" }
                        Row(Modifier.fillMaxWidth().selectable(selected = t.id == taskId, onClick = { taskId = t.id }), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = t.id == taskId, onClick = { taskId = t.id })
                            Text("${t.name}（规则自带：$own）", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(useMinutes, { useMinutes = it })
                    Text("本项时长（分钟，覆盖规则自带的）", style = MaterialTheme.typography.bodySmall)
                }
                if (useMinutes) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("最短", minMin, 1, true, Modifier.weight(1f)) { minMin = it }
                    NumberField("最长", minMax, 1, true, Modifier.weight(1f)) { minMax = it }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(useCount, { useCount = it })
                    Text("今日次数上限（覆盖规则自带的）", style = MaterialTheme.typography.bodySmall)
                }
                if (useCount) OutlinedTextField(
                    value = countText, onValueChange = { countText = it.filter(Char::isDigit).take(4) },
                    label = { Text("次数") }, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                )
                issues.forEach { Text("• $it", color = if ("未启用" in it) Amber else RedText, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(enabled = item != null && blocking.isEmpty(), onClick = { item?.let(onSave) }) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
