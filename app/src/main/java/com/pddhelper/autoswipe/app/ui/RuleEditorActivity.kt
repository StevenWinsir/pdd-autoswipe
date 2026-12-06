package com.pddhelper.autoswipe.app.ui

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pddhelper.autoswipe.rules.RuleParseResult
import com.pddhelper.autoswipe.rules.RuleParser
import com.pddhelper.autoswipe.service.foreground.SchedulerController
import com.pddhelper.autoswipe.tools.RuleDrafts
import com.pddhelper.autoswipe.tools.RuleLibrary
import com.pddhelper.autoswipe.tools.ToolsOverlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 规则编辑页（第 10 轮，交接书第 5 节第 10 轮任务 5）：JSON 文本编辑 + 实时校验（错误一次全部列出、带字段路径）+
 * "用当前屏幕试匹配"（选一个场景，切到目标 App，3 秒后在悬浮卡片上告诉你命中与否、tap 命中了哪个控件、安全闸门会不会拦）。
 * 保存 = 存为导入规则（同 id 覆盖时先确认）。可视化编辑以后再说。
 *
 * 打开方式：新建（模板）/ 编辑已有规则（[EXTRA_RULE_ID]）/ 示教录制生成的草稿（[EXTRA_FILE] + [EXTRA_NOTES]）。
 */
class RuleEditorActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ruleId = intent.getStringExtra(EXTRA_RULE_ID)
        val file = intent.getStringExtra(EXTRA_FILE)
        val notes = intent.getStringExtra(EXTRA_NOTES)
        setContent { AppTheme { RuleEditorScreen(ruleId, file, notes, onBack = { finish() }) } }
    }

    companion object {
        const val EXTRA_RULE_ID = "rule_id"
        const val EXTRA_FILE = "draft_file"
        const val EXTRA_NOTES = "draft_notes"

        /** 新建规则的模板（能通过校验；包名与文字请按采样改）。 */
        val TEMPLATE = """
            {
              "schema": 1,
              "id": "user.example",
              "name": "示例 App",
              "version": "1.0.0",
              "packages": ["com.example.app"],
              "tasks": [
                { "id": "main", "name": "主任务", "budget": { "minutes": [20, 30] }, "scenes": ["home"] }
              ],
              "scenes": [
                {
                  "id": "home",
                  "priority": 10,
                  "match": { "exists": { "text": "首页" } },
                  "actions": [ { "swipeFeed": { "dwellS": [5, 10] } } ]
                }
              ]
            }
        """.trimIndent()
    }
}

@Composable
private fun RuleEditorScreen(ruleId: String?, draftFile: String?, notes: String?, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<RuleParseResult?>(null) }
    var scene by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<ImportOutcome.Confirm?>(null) }
    var errorsDialog by remember { mutableStateOf<ImportOutcome.Errors?>(null) }
    val tryResult by ToolsOverlay.tryMatchResult.collectAsState()
    val toast = { msg: String -> Toast.makeText(context, msg, Toast.LENGTH_LONG).show() }

    LaunchedEffect(Unit) {
        text = withContext(Dispatchers.IO) {
            when {
                draftFile != null -> RuleDrafts.read(context, draftFile)
                ruleId != null -> ruleSourceText(context, SchedulerController.ruleSet().first, ruleId)
                else -> null
            } ?: RuleEditorActivity.TEMPLATE
        }
    }
    // 实时校验：停止输入 400 ms 后解析一次
    LaunchedEffect(text) {
        val t = text ?: return@LaunchedEffect
        delay(400)
        result = withContext(Dispatchers.Default) { RuleParser.parse(t, SchedulerController.ruleContext()) }
    }

    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ 返回") }
            Text(if (draftFile != null) "规则草稿（示教生成）" else "编辑规则", style = MaterialTheme.typography.titleMedium)
        }
        if (!notes.isNullOrBlank()) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Column(Modifier.padding(12.dp)) {
                    Text("草稿说明", fontWeight = FontWeight.SemiBold)
                    Text(notes, style = MaterialTheme.typography.bodySmall)
                    Text("带 _todo 的地方需要手动补；保存前用“试匹配”在目标 App 上逐个场景核对。", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // 校验结果
        when (val r = result) {
            is RuleParseResult.Ok -> Text(
                "✓ 校验通过：${r.rule.scenes.size} 个场景、${r.rule.tasks.size} 个任务" +
                    if (r.warnings.isNotEmpty()) "\n提醒：\n" + RuleLibrary.formatIssues(r.warnings) else "",
                color = Color(0xFF2E9E4F), style = MaterialTheme.typography.bodySmall,
            )
            is RuleParseResult.Failed -> Text(
                "✗ ${r.errors.size} 处错误：\n" + RuleLibrary.formatIssues(r.errors),
                color = Color(0xFFD32F2F), style = MaterialTheme.typography.bodySmall,
            )
            null -> Text("校验中…", style = MaterialTheme.typography.bodySmall)
        }

        val rule = (result as? RuleParseResult.Ok)?.rule
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(enabled = rule != null, onClick = {
                val t = text ?: return@Button
                scope.launch {
                    when (val r = withContext(Dispatchers.IO) { checkAndMaybeSave(context, t, "规则") }) {
                        is ImportOutcome.Saved -> toast("已保存 ${r.rule.name}。到“规则管理”打开启用开关后生效（下次开始运行时）")
                        is ImportOutcome.Confirm -> confirm = r
                        is ImportOutcome.Errors -> errorsDialog = r
                    }
                }
            }) { Text("保存") }
            Box {
                OutlinedButton(enabled = rule != null, onClick = { menu = true }) { Text("场景：${scene ?: "选择"}") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    rule?.scenes?.forEach { s -> DropdownMenuItem(text = { Text(s.id) }, onClick = { scene = s.id; menu = false }) }
                }
            }
            OutlinedButton(enabled = rule != null && scene != null && rule.scene(scene!!) != null, onClick = {
                val r = rule ?: return@OutlinedButton
                ToolsOverlay.tryMatch(r, scene!!)?.let(toast) ?: toast("3 秒后采集：现在切到目标 App（结果显示在悬浮卡片上）")
            }) { Text("试匹配") }
        }
        tryResult?.let {
            Card { Column(Modifier.padding(12.dp)) { Text("最近一次试匹配", fontWeight = FontWeight.SemiBold); Text(it, style = MaterialTheme.typography.bodySmall) } }
        }

        val t = text
        if (t == null) Text("读取中…")
        else OutlinedTextField(
            value = t,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth().heightIn(min = 360.dp),
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
            label = { Text("规则 JSON") },
        )
    }

    confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("覆盖规则 ${c.ok.rule.id}？") },
            text = { Text(c.ok.existing!!.describe(c.ok.rule.version)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    scope.launch { withContext(Dispatchers.IO) { save(context, c.ok.rule, c.text) }; toast("已保存并覆盖") }
                }) { Text("覆盖") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } },
        )
    }
    errorsDialog?.let { e ->
        AlertDialog(
            onDismissRequest = { errorsDialog = null },
            title = { Text("校验失败（${e.errors.size} 处）") },
            text = { Text(RuleLibrary.formatIssues(e.errors), style = MaterialTheme.typography.bodySmall) },
            confirmButton = { TextButton(onClick = { errorsDialog = null }) { Text("知道了") } },
        )
    }
}
