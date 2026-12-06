package com.pddhelper.autoswipe.app.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pddhelper.autoswipe.data.AppData
import com.pddhelper.autoswipe.data.LogExporter
import com.pddhelper.autoswipe.rules.Rule
import com.pddhelper.autoswipe.rules.RuleIssue
import com.pddhelper.autoswipe.rules.RuleRepository
import com.pddhelper.autoswipe.rules.RuleSet
import com.pddhelper.autoswipe.rules.UserRuleStore
import com.pddhelper.autoswipe.rules.usesVision
import com.pddhelper.autoswipe.service.foreground.SchedulerController
import com.pddhelper.autoswipe.tools.RuleLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 规则管理页（第 10 轮，交接书第 5 节第 10 轮任务 4）：列表（名称、版本、包名、启用开关、健康度（第 11 轮）与 App 版本变化提示）、
 * 导入（文件选择器 / 剪贴板，先校验并一次列出全部错误）、导出、编辑、删除。
 * 导入的规则存在应用私有目录；同 id 的导入规则遮住内置规则，删除后内置规则恢复。
 */
class RuleManagerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { RuleManagerScreen(onBack = { finish() }) } }
    }
}

/** 规则的源文本：导入的取私有目录里的文件，内置的取 assets（文件名即 `<id>.json`）。 */
internal fun ruleSourceText(context: Context, set: RuleSet?, id: String): String? =
    if (set?.userIds?.contains(id) == true) UserRuleStore.read(context, id)
    else runCatching { RuleRepository.builtinSources(context)["$id.json"] }.getOrNull()

/** 导入/保存一段规则文本的结果。 */
internal sealed interface ImportOutcome {
    data class Saved(val rule: Rule) : ImportOutcome
    /** 校验失败：错误一次全部列出（带字段路径）。 */
    data class Errors(val source: String, val errors: List<RuleIssue>) : ImportOutcome
    /** 会覆盖同 id 的规则：等用户确认。 */
    data class Confirm(val text: String, val ok: RuleLibrary.ImportCheck.Ok) : ImportOutcome
}

/** 校验一段规则文本；通过且没有同 id 冲突时直接保存。在后台线程调用。 */
internal fun checkAndMaybeSave(context: Context, text: String, source: String): ImportOutcome {
    val set = SchedulerController.ruleSet().first
    val builtin = set?.rules?.filter { !set.isUser(it) }?.associate { it.id to it.version }.orEmpty() + set?.shadowed.orEmpty()
    val user = set?.rules?.filter { set.isUser(it) }?.associate { it.id to it.version }.orEmpty()
    return when (val r = RuleLibrary.check(text, SchedulerController.ruleContext(), builtin, user)) {
        is RuleLibrary.ImportCheck.Invalid -> ImportOutcome.Errors(source, r.errors)
        is RuleLibrary.ImportCheck.Ok ->
            if (r.existing != null) ImportOutcome.Confirm(text, r) else { save(context, r.rule, text); ImportOutcome.Saved(r.rule) }
    }
}

internal fun save(context: Context, rule: Rule, text: String) {
    UserRuleStore.save(context, rule.id, text)
    SchedulerController.reloadRules()
}

@Composable
private fun RuleManagerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf<Pair<RuleSet?, String?>>(null to null) }
    var pending by remember { mutableStateOf<ImportOutcome?>(null) }
    var confirmDelete by remember { mutableStateOf<Rule?>(null) }
    val settings by AppData.settings.collectAsState()

    LaunchedEffect(version) {
        loaded = withContext(Dispatchers.IO) { SchedulerController.reloadRules(); SchedulerController.ruleSet() }
    }
    val refresh = { version++ }
    val toast = { msg: String -> Toast.makeText(context, msg, Toast.LENGTH_LONG).show() }

    fun importText(text: String?, source: String) {
        if (text.isNullOrBlank()) { toast("$source 是空的"); return }
        scope.launch {
            val r = withContext(Dispatchers.IO) { checkAndMaybeSave(context, text, source) }
            if (r is ImportOutcome.Saved) { toast("已导入 ${r.rule.name}。导入的规则需要在下方打开启用开关"); refresh() } else pending = r
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
            }
            importText(text, "所选文件")
        }
    }

    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ 返回") }
            Text("规则管理", style = MaterialTheme.typography.titleMedium)
        }
        Text(
            "规则只能从本机导入（文件或剪贴板），不联网。导入前会先校验，错误一次全部列出。同 id 的导入规则会代替内置规则，删除后内置规则恢复。" +
                "导入的规则与会点击的规则默认停用，需要打开开关。",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { picker.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }) { Text("从文件导入") }
            OutlinedButton(onClick = {
                val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                importText(clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString(), "剪贴板")
            }) { Text("从剪贴板导入") }
        }
        OutlinedButton(onClick = { context.startActivity(Intent(context, RuleEditorActivity::class.java)) }, modifier = Modifier.fillMaxWidth()) {
            Text("新建规则（从模板）")
        }

        val (set, error) = loaded
        if (error != null) Text(error, color = Color(0xFFD32F2F))
        set?.failures?.filterKeys { it.startsWith("user/") }?.forEach { (file, errs) ->
            Card {
                Column(Modifier.padding(12.dp)) {
                    Text("导入的规则 ${file.removePrefix("user/")} 校验失败，已跳过", fontWeight = FontWeight.SemiBold, color = Color(0xFFD32F2F))
                    Text(RuleLibrary.formatIssues(errs), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        for (rule in set?.rules.orEmpty()) {
            val user = set?.isUser(rule) == true
            val optIn = rule.canClick || user
            Card {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(rule.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text("${rule.id} · 版本 ${rule.version}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (optIn) Switch(checked = rule.id in settings.enabledRules, onCheckedChange = { on ->
                            AppData.updateSettings { s -> s.copy(enabledRules = if (on) s.enabledRules + rule.id else s.enabledRules - rule.id) }
                        }) else Text("始终启用", style = MaterialTheme.typography.labelMedium)
                    }
                    Text("包名：${rule.packages.joinToString()}", style = MaterialTheme.typography.bodySmall)
                    val src = when {
                        user && set?.shadowed?.containsKey(rule.id) == true -> "导入（代替内置 ${set.shadowed[rule.id]}）"
                        user -> "导入"
                        else -> "内置"
                    }
                    Text("来源：$src · ${if (rule.canClick) "会点击" else "只上滑"} · 任务：${rule.tasks.joinToString(" → ") { it.name }}", style = MaterialTheme.typography.bodySmall)
                    // 第 12 轮：用到视觉兜底的规则在 Android 8～10 上给出降级提示
                    if (rule.usesVision) Text(
                        if (com.pddhelper.autoswipe.vision.VisionSupport.sdkSupported) "用到视觉兜底（截图 + OCR）"
                        else "⚠ 用到视觉兜底（截图 + OCR），本机 Android 版本低于 11：ocr: 部分不会命中",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (com.pddhelper.autoswipe.vision.VisionSupport.sdkSupported) Color.Unspecified else Color(0xFFB8860B),
                    )
                    // 第 11 轮：规则健康度（近 7 天）与目标 App 版本变化
                    val health = remember(rule.id, set) { com.pddhelper.autoswipe.service.foreground.SchedulerController.health(rule) }
                    Text(
                        "健康度：" + health.summary().removePrefix("近 7 天："),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (health.healthy) Color(0xFF9E9E9E) else Color(0xFFB8860B),
                    )
                    health.warnings.forEach { Text("⚠ $it（按计划运行时默认跳过）", style = MaterialTheme.typography.bodySmall, color = Color(0xFFB8860B)) }
                    if (!rule.isWildcard) {
                        val notices = remember(rule.id, set) { com.pddhelper.autoswipe.service.foreground.SchedulerController.versionNotices(listOf(rule)) }
                        notices.forEach { (pkg, msg) ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("⚠ $msg", style = MaterialTheme.typography.bodySmall, color = Color(0xFFB8860B), modifier = Modifier.weight(1f))
                                androidx.compose.material3.TextButton(onClick = {
                                    com.pddhelper.autoswipe.service.foreground.SchedulerController.acknowledgeVersion(pkg)
                                    refresh()
                                }) { Text("知道了") }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            context.startActivity(Intent(context, RuleEditorActivity::class.java).putExtra(RuleEditorActivity.EXTRA_RULE_ID, rule.id))
                        }) { Text("编辑") }
                        OutlinedButton(onClick = {
                            scope.launch {
                                val r = withContext(Dispatchers.IO) {
                                    ruleSourceText(context, set, rule.id)?.let { LogExporter.exportFile(context, "${rule.id}.json", "application/json", it) }
                                        ?: LogExporter.Result(false, "读取规则失败")
                                }
                                toast(r.message)
                            }
                        }) { Text("导出") }
                        if (user) OutlinedButton(onClick = { confirmDelete = rule }) { Text("删除") }
                    }
                }
            }
        }
    }

    when (val p = pending) {
        is ImportOutcome.Errors -> AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("${p.source}校验失败（${p.errors.size} 处）") },
            text = { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) { Text(RuleLibrary.formatIssues(p.errors), style = MaterialTheme.typography.bodySmall) } },
            confirmButton = { TextButton(onClick = { pending = null }) { Text("知道了") } },
        )
        is ImportOutcome.Saved, null -> Unit
        is ImportOutcome.Confirm -> AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("覆盖规则 ${p.ok.rule.id}？") },
            text = { Text(p.ok.existing!!.describe(p.ok.rule.version)) },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    scope.launch { withContext(Dispatchers.IO) { save(context, p.ok.rule, p.text) }; toast("已导入并覆盖"); refresh() }
                }) { Text("覆盖") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } },
        )
    }
    confirmDelete?.let { rule ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("删除导入的规则？") },
            text = { Text("${rule.name}（${rule.id}）将从本机删除，无法撤销。若它代替了同 id 的内置规则，内置规则会恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    scope.launch { withContext(Dispatchers.IO) { UserRuleStore.delete(context, rule.id); SchedulerController.reloadRules() }; refresh() }
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } },
        )
    }
}
