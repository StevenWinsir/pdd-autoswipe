package com.pddhelper.autoswipe.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pddhelper.autoswipe.data.Disclaimer

/**
 * 使用说明与风险提示。
 * [onAccept] 非空 = 首次确认模式（必须勾选才能继续，且没有"跳过"出口）；为空 = 只读回看，只有"返回"。
 */
@Composable
fun DisclaimerScreen(onAccept: (() -> Unit)?, onClose: () -> Unit) {
    SubScreen(title = "使用说明与风险提示", onBack = onClose, showBack = onAccept == null) {
        Text("使用说明", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Disclaimer.USAGE_STEPS.forEachIndexed { i, t ->
            Text("${i + 1}. $t", style = MaterialTheme.typography.bodyMedium)
        }
        Text("隐私与边界", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Disclaimer.PRIVACY_POINTS.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(Disclaimer.RISK_TITLE, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onErrorContainer)
                Text(Disclaimer.RISK_TEXT, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
        if (onAccept != null) {
            var checked by rememberSaveable { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = checked, onCheckedChange = { checked = it })
                Text("我已阅读并理解上述内容与风险，自愿使用", style = MaterialTheme.typography.bodyMedium)
            }
            Button(onClick = onAccept, enabled = checked, modifier = Modifier.fillMaxWidth()) { Text("同意并继续") }
            Text("未确认前无法开始运行。", style = MaterialTheme.typography.bodySmall)
        }
    }
}
