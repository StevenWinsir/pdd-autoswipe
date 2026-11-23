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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pddhelper.autoswipe.compat.StepKind
import com.pddhelper.autoswipe.compat.Vendor
import com.pddhelper.autoswipe.compat.VendorGuides
import com.pddhelper.autoswipe.compat.VendorNavigator

/** 后台保活引导（2.6）：识别品牌，列出该品牌的设置路径，并尽量直达对应设置页。 */
class KeepAliveActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { KeepAliveScreen(onBack = { finish() }) } }
    }
}

@Composable
private fun KeepAliveScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val detected = remember { VendorNavigator.detect() }
    var selected by remember { mutableStateOf(detected) }
    val guide = remember(selected) { VendorGuides.forVendor(selected) }

    SubScreen("后台保活引导", onBack) {
        Text(
            "国产系统会清理后台应用，可能让自动上滑中断。下面三步能显著降低被清理的概率（不能保证 100%）。" +
                "被清理时本应用会发通知提醒你，但不会自动恢复运行。",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            if (detected == Vendor.OTHER) "未能识别品牌，显示通用引导；也可在下方手动选择。" else "检测到：${detected.displayName}",
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Vendor.entries.forEach { v ->
                FilterChip(selected = v == selected, onClick = { selected = v }, label = { Text(v.displayName) })
            }
        }
        guide.steps.forEachIndexed { i, step ->
            Card {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${i + 1}. ${step.title}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(step.path, style = MaterialTheme.typography.bodyMedium)
                    if (step.kind != StepKind.LOCK_TASK) {
                        Button(onClick = {
                            val r = VendorNavigator.open(context, step)
                            if (r == VendorNavigator.Result.GENERIC) {
                                Toast.makeText(context, "无法直达，已打开通用设置页，请按上面的路径操作", Toast.LENGTH_LONG).show()
                            }
                        }) { Text("打开设置页") }
                    }
                }
            }
        }
        Card {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("系统电池优化白名单（通用）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("在列表里把“拼多多上滑助手”设为“不优化/无限制”。", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = { SettingsNavigator.openBattery(context) }) { Text("打开电池优化列表") }
            }
        }
    }
}
