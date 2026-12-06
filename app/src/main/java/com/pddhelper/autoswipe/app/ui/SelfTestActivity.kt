package com.pddhelper.autoswipe.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pddhelper.autoswipe.data.DebugLog
import com.pddhelper.autoswipe.monitor.CheckResult
import com.pddhelper.autoswipe.monitor.SelfTest
import com.pddhelper.autoswipe.rules.RuleRepository
import com.pddhelper.autoswipe.vision.MlKitOcr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 第 13 轮：本机自检。纯逻辑检查（[SelfTest.runAll]）+ 离线 OCR（Android 11+ 才在运行中用到，但模型在所有版本上都能自检）。
 * 结果同时写 logcat（标签 PddSelfTest）与调试日志，便于在混淆版上回归。
 */
class SelfTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { SelfTestScreen(onBack = { finish() }) } }
    }
}

/** 运行全部检查（后台线程调用）。 */
internal fun runSelfTest(context: android.content.Context): List<CheckResult> {
    val sources = runCatching { RuleRepository.builtinSources(context) }.getOrDefault(emptyMap())
    val results = SelfTest.runAll(sources) + SelfTest.check("离线 OCR（ML Kit 内置模型）") { ocrCheck() }
    val passed = results.count { it.ok }
    val head = "SELFTEST v${runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()} sdk=${Build.VERSION.SDK_INT} pass=$passed/${results.size}"
    Log.i("PddSelfTest", head)
    DebugLog.write(head)
    for (r in results) {
        val line = "SELFTEST ${if (r.ok) "OK  " else "FAIL"} ${r.name} (${r.ms}ms) ${r.detail}"
        Log.i("PddSelfTest", line)
        if (!r.ok) DebugLog.write(line) // 失败说明只含异常类型与自检用的固定文字
    }
    return results
}

private fun ocrCheck(): String {
    val bmp = Bitmap.createBitmap(1080, 360, Bitmap.Config.ARGB_8888)
    try {
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 96f }
        c.drawText("领取奖励", 80f, 150f, p)
        c.drawText("立即下载", 80f, 300f, p)
        val r = MlKitOcr.recognize(bmp) ?: throw IllegalStateException("OCR 不可用：${MlKitOcr.failure}")
        val all = r.lines.joinToString("") { it.text }.filterNot { it.isWhitespace() }
        check("领取" in all && "下载" in all) { "识别结果不对（${r.lines.size} 行）" }
        check(com.pddhelper.autoswipe.automation.safety.ClickSafety.findForbidden(all) != null) { "OCR 文字没有经过禁点词表" }
        return "识别 ${r.lines.size} 行，用时 ${r.ms} ms；“立即下载”命中禁点词"
    } finally {
        bmp.recycle()
        MlKitOcr.release()
    }
}

@Composable
private fun SelfTestScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<CheckResult>>(emptyList()) }
    fun run() {
        if (running) return
        running = true
        scope.launch {
            results = withContext(Dispatchers.Default) { runSelfTest(context.applicationContext) }
            running = false
        }
    }
    LaunchedEffect(Unit) { run() }

    SubScreen("本机自检", onBack) {
        val passed = results.count { it.ok }
        Card {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    when {
                        running -> "正在检查…"
                        results.isEmpty() -> "尚未运行"
                        passed == results.size -> "全部通过（$passed/${results.size}）"
                        else -> "有 ${results.size - passed} 项未通过（$passed/${results.size}）"
                    },
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    color = if (!running && results.isNotEmpty() && passed < results.size) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    "检查内置规则、选择器/场景匹配、安全闸门、快照与存档格式、倒计时解析、“×”模板和离线 OCR。只用自检内置的假页面，不读取任何 App 的内容，不会点击。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !running, onClick = { run() }) { Text("重新检查") }
                    OutlinedButton(enabled = results.isNotEmpty(), onClick = {
                        val text = results.joinToString("\n") { "${if (it.ok) "✓" else "✗"} ${it.name}：${it.detail}" }
                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("自检结果", text))
                        Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                    }) { Text("复制结果") }
                }
            }
        }
        results.forEach { r -> ResultRow(r) }
    }
}

@Composable
private fun ResultRow(r: CheckResult) {
    Card {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                (if (r.ok) "✓ " else "✗ ") + r.name,
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                color = if (r.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
            Text("${r.detail}（${r.ms} ms）", style = MaterialTheme.typography.bodySmall)
        }
    }
}
