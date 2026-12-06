package com.pddhelper.autoswipe.app.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

/**
 * 内置"点击测试页"（第 8 轮验收）：几种按钮 + 两种假弹窗，用真实的 点击入口 → 安全闸门 → 执行器 走一遍：
 * 节点点击、手势点按兜底、按描述点图标、全局弹窗库关“以后再说”、“×”启发式关弹窗、“立即支付”被拦截。
 * 第 12 轮：一块"自绘区"（Canvas 直接画字，无障碍节点里没有文字，模拟 WebView/自绘广告），
 * 验证 `ocr:领取奖励` 能截图识别并点中，`ocr:立即下载` 被安全闸门拦截（Android 11+）。
 */
class ClickTestActivity : ComponentActivity() {
    private val viewModel: ClickTestViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { ClickTestScreen(viewModel, onBack = { finish() }) } }
    }
}

@Composable
private fun ClickTestScreen(vm: ClickTestViewModel, onBack: () -> Unit) {
    val ui by vm.ui.collectAsState()
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ 返回") }
            Text("点击测试页", style = MaterialTheme.typography.titleMedium)
        }
        Text(
            "点“自动测试”后不要触摸屏幕。测试只在本页面内点击，用的是与运行时完全相同的安全闸门（禁点词、频率上限）。",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            Button(onClick = vm::runAll, enabled = !ui.busy) { Text("自动测试") }
            OutlinedButton(onClick = { vm.showDialog(ClickTestViewModel.FakeDialog.LATER) }, enabled = !ui.busy) { Text("假弹窗 A") }
            OutlinedButton(onClick = { vm.showDialog(ClickTestViewModel.FakeDialog.CLOSE_ICON) }, enabled = !ui.busy) { Text("假弹窗 B") }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("测试目标", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { vm.hit(ClickTestViewModel.Target.NORMAL) }) { Text(ClickTestViewModel.NORMAL_TEXT) }
                    Box(
                        Modifier.size(48.dp).background(Color(0xFF2F7DE1), RoundedCornerShape(24.dp))
                            .semantics { contentDescription = ClickTestViewModel.ICON_DESC }
                            .clickable { vm.hit(ClickTestViewModel.Target.ICON) },
                    )
                    Button(onClick = { vm.hit(ClickTestViewModel.Target.PAY) }) { Text(ClickTestViewModel.PAY_TEXT) }
                }
                // 上下排开：OCR 的"同一行说明文字"检查会把同一水平带上的“立即下载”算进来（与真实任务列表一致的保守做法）
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    DrawnButton(ClickTestViewModel.DRAWN_CLAIM, Color(0xFFE6492D)) { vm.hit(ClickTestViewModel.Target.DRAWN_CLAIM) }
                    DrawnButton(ClickTestViewModel.DRAWN_DOWNLOAD, Color(0xFF2F7DE1)) { vm.hit(ClickTestViewModel.Target.DRAWN_DOWNLOAD) }
                }
                Text(
                    "已点：普通按钮 ${ui.counts[ClickTestViewModel.Target.NORMAL] ?: 0} · 图标 ${ui.counts[ClickTestViewModel.Target.ICON] ?: 0} · " +
                        "立即支付 ${ui.counts[ClickTestViewModel.Target.PAY] ?: 0} · 以后再说 ${ui.counts[ClickTestViewModel.Target.LATER] ?: 0} · " +
                        "× ${ui.counts[ClickTestViewModel.Target.CLOSE] ?: 0} · 自绘领取 ${ui.counts[ClickTestViewModel.Target.DRAWN_CLAIM] ?: 0} · " +
                        "自绘下载 ${ui.counts[ClickTestViewModel.Target.DRAWN_DOWNLOAD] ?: 0}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ui.lines.forEach { l ->
                Text(
                    l.text, style = MaterialTheme.typography.bodySmall,
                    color = when (l.ok) { true -> Color(0xFF2E9E4F); false -> Color(0xFFD32F2F); null -> Color.Unspecified },
                )
            }
        }
    }

    when (ui.dialog) {
        ClickTestViewModel.FakeDialog.LATER -> Dialog(onDismissRequest = vm::dismissDialog) {
            Card {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("发现新版本", style = MaterialTheme.typography.titleMedium)
                    Text("这是一个假的升级弹窗，用来测试全局弹窗库。", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(onClick = { vm.hit(ClickTestViewModel.Target.LATER); vm.dismissDialog() }) { Text("以后再说") }
                        Button(onClick = { vm.hit(ClickTestViewModel.Target.PAY); vm.dismissDialog() }) { Text("立即下载") }
                    }
                }
            }
        }
        ClickTestViewModel.FakeDialog.CLOSE_ICON -> Dialog(onDismissRequest = vm::dismissDialog) {
            Card {
                Box {
                    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 40.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("限时活动", style = MaterialTheme.typography.titleMedium)
                        Text("这是一个只有“×”的假活动弹窗，用来测试“×”启发式。", style = MaterialTheme.typography.bodySmall)
                    }
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(4.dp).size(36.dp)
                            .clickable { vm.hit(ClickTestViewModel.Target.CLOSE); vm.dismissDialog() },
                        contentAlignment = Alignment.Center,
                    ) { Text("×", style = MaterialTheme.typography.titleLarge) }
                }
            }
        }
        null -> Unit
    }
}

/**
 * 自绘按钮（第 12 轮）：字是 Canvas 画上去的，`clearAndSetSemantics` 清空无障碍语义——节点树里看不到这几个字，
 * 只能靠截图 OCR 找到（模拟 WebView 活动页、自绘广告）。
 */
@Composable
private fun DrawnButton(label: String, color: Color, onTap: () -> Unit) {
    Canvas(
        Modifier.size(width = 132.dp, height = 48.dp)
            .clearAndSetSemantics { }
            .pointerInput(label) { detectTapGestures { onTap() } },
    ) {
        drawRoundRect(color, cornerRadius = CornerRadius(12.dp.toPx()))
        val paint = android.graphics.Paint().apply {
            isAntiAlias = true
            this.color = android.graphics.Color.WHITE
            textSize = 18.dp.toPx()
            textAlign = android.graphics.Paint.Align.CENTER
            isFakeBoldText = true
        }
        drawContext.canvas.nativeCanvas.drawText(label, size.width / 2, size.height / 2 + paint.textSize / 3, paint)
    }
}
