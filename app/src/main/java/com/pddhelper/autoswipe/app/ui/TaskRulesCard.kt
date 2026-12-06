package com.pddhelper.autoswipe.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** 主界面"任务规则"的一行（第 9 轮）：会自动点击的规则，默认停用。 */
data class TaskRuleInfo(
    val id: String,
    val name: String,
    val packages: List<String>,
    /** 任务名 + 今日进度，如"看广告领奖励 3/10"。 */
    val tasks: List<String>,
)

/**
 * 任务规则开关：只有打开的规则才会在对应 App 里点击（看广告、签到、任务中心）；关闭时该 App 照常按 v1.1 上滑。
 * 运行中改动下一轮生效。
 */
@Composable
fun TaskRulesCard(rules: List<TaskRuleInfo>, enabled: Set<String>, current: String?, onToggle: (String, Boolean) -> Unit) {
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("任务规则（会自动点击）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "打开后，在对应 App 里按规则点击（看广告领奖励、签到、浏览任务）。所有点击都经过安全闸门：支付、下载、授权等永远不点。" +
                    "规则为草稿，请先真机观察再长时间运行。",
                style = MaterialTheme.typography.bodySmall,
            )
            current?.let { Text("当前：$it", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) }
            if (rules.isEmpty()) Text("没有可用的任务规则", style = MaterialTheme.typography.bodySmall)
            for (r in rules) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.name, style = MaterialTheme.typography.bodyLarge)
                        Text(r.packages.joinToString(), style = MaterialTheme.typography.bodySmall)
                        Text(r.tasks.joinToString(" → "), style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = r.id in enabled, onCheckedChange = { onToggle(r.id, it) })
                }
            }
        }
    }
}
