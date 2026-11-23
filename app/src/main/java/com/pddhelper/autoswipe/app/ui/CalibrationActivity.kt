package com.pddhelper.autoswipe.app.ui

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pddhelper.autoswipe.data.AppData
import com.pddhelper.autoswipe.service.accessibility.PageCalibrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 页面校准：让本应用自己学会“你手机上的拼多多视频页长什么样”（视频页被误判为“当前不是视频页”时用）。 */
class CalibrationActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { CalibrationScreen(onBack = { finish() }) } }
    }
}

@Composable
private fun CalibrationScreen(onBack: () -> Unit) {
    val cal by PageCalibrator.state.collectAsState()
    val settings by AppData.settings.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val busy = cal.running

    SubScreen("页面校准", onBack) {
        Text(
            "如果你明明在拼多多视频页，应用却提示“自动暂停：当前不是视频页”，说明内置的识别规则不适合你的手机/拼多多版本。" +
                "用下面的方法让应用自己学一次：",
            style = MaterialTheme.typography.bodyMedium,
        )
        Card {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("步骤", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("1. 先停止运行（运行中不能校准）。", style = MaterialTheme.typography.bodyMedium)
                Text("2. 点下面“采集：当前是视频页”，${PageCalibrator.COUNTDOWN_S} 秒倒计时内切换到拼多多的视频页，手别动。倒计时结束时手机会震动，之后应用最多再等 20 秒让拼多多出现在前台，采集完会弹出结果。", style = MaterialTheme.typography.bodyMedium)
                Text("3. 建议换一个不同的视频再采一次；再到“首页/商品页/搜索页”等非视频页采集一次（用来检验，更准确）。", style = MaterialTheme.typography.bodyMedium)
                Text("4. 回到本应用看结果，成功后点“开始”再试。", style = MaterialTheme.typography.bodyMedium)
            }
        }
        Card {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("当前状态", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    settings.learnedRule?.let { "已校准：${it.describe()}（只认校准规则）" } ?: "未校准：使用内置规则（未经真机标定）",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text("样本：视频页 ${settings.calibPositives.size} 份 · 非视频页 ${settings.calibNegatives.size} 份", style = MaterialTheme.typography.bodySmall)
                if (cal.message.isNotBlank()) Text(cal.message, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            }
        }
        Button(onClick = { PageCalibrator.start(true) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "采集中…" else "采集：当前是视频页")
        }
        OutlinedButton(onClick = { PageCalibrator.start(false) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("采集：当前不是视频页（可选，更准确）")
        }
        OutlinedButton(onClick = { PageCalibrator.reset() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("清除校准（恢复内置规则）")
        }
        Card {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("页面结构诊断文件", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "每次采集都会在本机记下页面的控件结构（类名、控件资源名、位置比例、是否可点击/滚动，以及文字的长度）。" +
                        "不含任何文字内容，不联网。校准失败时可导出发给开发者分析。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = {
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { PageCalibrator.exportDump() }
                        Toast.makeText(context, r.message, Toast.LENGTH_LONG).show()
                    }
                }) { Text("导出诊断文件到下载目录") }
                OutlinedButton(onClick = { PageCalibrator.clearDump(); Toast.makeText(context, "已清除诊断数据", Toast.LENGTH_SHORT).show() }) { Text("清除诊断数据") }
            }
        }
    }
}
