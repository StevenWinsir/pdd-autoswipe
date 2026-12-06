package com.pddhelper.autoswipe.app.ui

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pddhelper.autoswipe.automation.perception.SnapshotJson
import com.pddhelper.autoswipe.data.SceneSamples
import com.pddhelper.autoswipe.service.foreground.SchedulerController
import com.pddhelper.autoswipe.tools.SampleCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 场景采样管理（第 10 轮，交接书 2.9）：列表、改名（分组 = 规则 id，文件名 = `<场景>_<序号>`）、删除、批量导出。
 * 每份采样旁显示"引擎会把它认成哪个场景"——与夹具测试的判断相同，改名前就能知道它放进测试目录后能否通过。
 */
class SamplesActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { SamplesScreen(onBack = { finish() }) } }
    }
}

private data class SampleRow(val sample: SceneSamples.Sample, val check: String)

@Composable
private fun SamplesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<List<SampleRow>>(emptyList()) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var renaming by remember { mutableStateOf<SceneSamples.Sample?>(null) }
    var deleting by remember { mutableStateOf<List<SceneSamples.Sample>>(emptyList()) }
    var confirmExport by remember { mutableStateOf<List<SceneSamples.Sample>>(emptyList()) }
    val toast = { msg: String -> Toast.makeText(context, msg, Toast.LENGTH_LONG).show() }

    LaunchedEffect(version) {
        rows = withContext(Dispatchers.IO) {
            val set = SchedulerController.ruleSet().first
            SceneSamples.list(context).map { s ->
                val check = runCatching {
                    val snap = SnapshotJson.decode(s.file.readText(Charsets.UTF_8))
                    val rule = set?.byId(s.group)
                    SampleCheck.describe(rule, s.name, snap, rule?.let(SchedulerController::matchEnv))
                }.getOrElse { "读取失败：${it.message}" }
                SampleRow(s, check)
            }
        }
        selected = selected.filter { k -> rows.any { it.sample.file.path == k } }.toSet()
    }
    val refresh = { version++ }

    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ 返回") }
            Text("场景采样", style = MaterialTheme.typography.titleMedium)
        }
        Text(
            "在目标 App 里用工具条的“采样”保存当前页面。分组 = 规则 id、文件名 = 场景名_序号，与测试夹具目录 " +
                "src/test/resources/fixtures/<规则id>/<场景>_<序号>.json 一致（none = 应认不出）。导出到“下载/${SceneSamples.EXPORT_DIR}/”，整个目录拷进测试资源即可。" +
                "采样文件含页面文字，只存在本应用私有目录，导出后注意不要外传。" +
                "“采样+截图”（Android 11+）会同时保存同名 .png 截图并在 json 里写入 OCR 结果，截图可能包含个人信息。",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = rows.isNotEmpty(), onClick = {
                confirmExport = if (selected.isEmpty()) rows.map { it.sample } else rows.map { it.sample }.filter { it.file.path in selected }
            }) { Text(if (selected.isEmpty()) "导出全部" else "导出选中（${selected.size}）") }
            OutlinedButton(enabled = selected.isNotEmpty(), onClick = {
                deleting = rows.map { it.sample }.filter { it.file.path in selected }
            }) { Text("删除选中") }
        }
        if (rows.isEmpty()) Text("还没有采样。打开主界面“规则工具条”，切到目标 App 后点“采样”。", style = MaterialTheme.typography.bodySmall)
        for (r in rows) {
            val s = r.sample
            Card {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = s.file.path in selected, onCheckedChange = { on ->
                        selected = if (on) selected + s.file.path else selected - s.file.path
                    })
                    Column(Modifier.weight(1f)) {
                        Text("${s.group}/${s.name}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                        Text("${s.sizeKb} KB" + (if (s.hasShot) " · 含截图" else "") + " · ${r.check}", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { renaming = s }) { Text("改名") }
                }
            }
        }
    }

    renaming?.let { s ->
        var group by remember(s) { mutableStateOf(s.group) }
        var scene by remember(s) { mutableStateOf(s.scene) }
        val sceneIds = remember(s, group) { SchedulerController.ruleSet().first?.byId(group)?.scenes?.map { it.id }.orEmpty() }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("改名") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(group, { group = it }, label = { Text("分组（规则 id）") }, singleLine = true)
                    OutlinedTextField(scene, { scene = it }, label = { Text("场景名（none = 应认不出）") }, singleLine = true)
                    if (sceneIds.isNotEmpty()) Text("该规则的场景：${sceneIds.joinToString()}", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    renaming = null
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { SceneSamples.rename(context, s, group, scene) }
                        toast(r?.let { "已改为 ${it.group}/${it.name}" } ?: "改名失败")
                        refresh()
                    }
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("取消") } },
        )
    }
    if (deleting.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { deleting = emptyList() },
            title = { Text("删除 ${deleting.size} 份采样？") },
            text = { Text("删除后无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    val l = deleting
                    deleting = emptyList()
                    scope.launch { withContext(Dispatchers.IO) { l.forEach(SceneSamples::delete) }; refresh() }
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleting = emptyList() }) { Text("取消") } },
        )
    }
    if (confirmExport.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { confirmExport = emptyList() },
            title = { Text("导出 ${confirmExport.size} 份采样？") },
            text = {
                val shots = confirmExport.count { it.hasShot }
                Text(
                    "文件中含页面文字（可能有昵称、金币数等），导出到“下载”目录后其他应用也能读到，注意不要外传。" +
                        if (shots > 0) "\n\n其中 $shots 份附带截图：截图可能包含昵称、头像、余额、消息等个人信息，导出前请确认。" else "",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val l = confirmExport
                    confirmExport = emptyList()
                    scope.launch { toast(withContext(Dispatchers.IO) { SceneSamples.export(context, l) }.message) }
                }) { Text("导出") }
            },
            dismissButton = { TextButton(onClick = { confirmExport = emptyList() }) { Text("取消") } },
        )
    }
}
