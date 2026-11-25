package com.pddhelper.autoswipe.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pddhelper.autoswipe.data.AppSettings
import com.pddhelper.autoswipe.data.DwellOverride
import com.pddhelper.autoswipe.data.ProfilesState
import com.pddhelper.autoswipe.data.StopSchedule
import com.pddhelper.autoswipe.state.RunState

/** 方案选择、悬浮球选项、定时停止（5.3 / 5.6 / 5.7）。 */
@Composable
fun RunOptionsCard(
    profiles: ProfilesState,
    activeId: String,
    settings: AppSettings,
    runState: RunState,
    onSelectProfile: (String) -> Unit,
    onOverlayEnabled: (Boolean) -> Unit,
    onHideOverlayWhenRunning: (Boolean) -> Unit,
    onIgnorePageType: (Boolean) -> Unit,
    onDwellOverride: (DwellOverride) -> Unit,
    onStopSchedule: (StopSchedule) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val active = runState == RunState.Running || runState is RunState.AutoPaused ||
        runState == RunState.ManualPaused || runState == RunState.Resting
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("方案与选项", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

            // 方案：运行中也可切换，下一次滑动起生效
            var menu by remember { mutableStateOf(false) }
            val current = profiles.find(activeId) ?: profiles.default
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("当前方案：", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = { menu = true }) { Text(current.name + if (current.builtIn) "（内置）" else "") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    profiles.all.forEach { p ->
                        DropdownMenuItem(
                            text = { Text(p.name + if (p.id == profiles.defaultId) "（默认）" else "") },
                            onClick = { menu = false; onSelectProfile(p.id) },
                        )
                    }
                }
            }
            if (active) Text("运行中切换方案，下一次滑动起生效。", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) { Text("参数设置与方案管理") }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(settings.overlayEnabled, onOverlayEnabled)
                Text("  显示悬浮球", style = MaterialTheme.typography.bodyMedium)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(settings.hideOverlayWhenRunning, onHideOverlayWhenRunning, enabled = settings.overlayEnabled)
                Text("  运行时隐藏悬浮球（只保留通知栏控制）", style = MaterialTheme.typography.bodySmall)
            }
            // 快捷：自定义上滑间隔（运行中改也行，下一轮起生效）
            val dw = settings.dwellOverride
            val dwErr = if (dw.enabled) DwellOverride.validate(dw) else null
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(dw.enabled, { onDwellOverride(dw.copy(enabled = it)) })
                Text("  自定义上滑间隔（秒）", style = MaterialTheme.typography.bodyMedium)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("最短", dw.minS, 1, true, Modifier.weight(1f)) { onDwellOverride(dw.copy(minS = it)) }
                NumberField("最长", dw.maxS, 1, true, Modifier.weight(1f)) { onDwellOverride(dw.copy(maxS = it)) }
            }
            Text(
                dwErr?.let { "间隔无效：$it（未生效）" }
                    ?: if (dw.enabled) "已生效：每次上滑之间间隔 ${dw.minS}～${dw.maxS} 秒（覆盖当前方案的停留设置；方案里的长停留/回看/补滑概率仍然有效，想完全匀速请在方案里把长停留概率设为 0）。"
                    else "开启后，用这里的最短/最长间隔覆盖当前方案的停留设置。",
                style = MaterialTheme.typography.bodySmall,
                color = if (dwErr != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(settings.ignorePageType, onIgnorePageType)
                Text("  忽略页面类型：一律上滑", style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                "开启后不再判断拼多多的页面类型（其他 App 本来就不判断）：视频页、直播间、商品页、搜索页、支付页、弹窗等，一律照常上滑，不会因“直播间/不是视频页/弹窗”等暂停。仍会暂停的只有：回到桌面/本应用、灭屏/锁屏、横屏、你自己动手操作、手势发不出去。注意：在支付页等页面也会继续上滑（只滑动、不点击任何控件）。",
                style = MaterialTheme.typography.bodySmall,
            )
            if (!settings.overlayEnabled) {
                Text(
                    "悬浮窗已关闭：运行期间屏幕可能熄灭（屏幕熄灭后会自动暂停）。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
            }

            StopScheduleEditor(settings.stopSchedule, enabled = !active, onChange = onStopSchedule)
        }
    }
}

@Composable
private fun StopScheduleEditor(current: StopSchedule, enabled: Boolean, onChange: (StopSchedule) -> Unit) {
    Text("定时停止：${StopSchedule.describe(current)}", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(current is StopSchedule.Off, { onChange(StopSchedule.Off) }, { Text("不定时") }, enabled = enabled)
        FilterChip(
            current is StopSchedule.AfterMinutes,
            { onChange(StopSchedule.AfterMinutes((current as? StopSchedule.AfterMinutes)?.minutes ?: 30)) },
            { Text("运行 X 分钟") }, enabled = enabled,
        )
        FilterChip(
            current is StopSchedule.AtTime,
            { onChange((current as? StopSchedule.AtTime) ?: StopSchedule.AtTime(23, 0)) },
            { Text("到时间点") }, enabled = enabled,
        )
    }
    when (current) {
        is StopSchedule.AfterMinutes -> {
            var text by remember(current.minutes) { mutableStateOf(current.minutes.toString()) }
            val parsed = text.toIntOrNull()
            val err = parsed == null || StopSchedule.validate(StopSchedule.AfterMinutes(parsed)) != null
            OutlinedTextField(
                value = text,
                onValueChange = { v ->
                    text = v.filter(Char::isDigit).take(4)
                    text.toIntOrNull()?.let { m -> if (StopSchedule.validate(StopSchedule.AfterMinutes(m)) == null) onChange(StopSchedule.AfterMinutes(m)) }
                },
                label = { Text("分钟（1～${StopSchedule.MAX_MINUTES}）") },
                isError = err, enabled = enabled, singleLine = true,
                modifier = Modifier.width(220.dp),
            )
            if (err) Text("请输入 1～${StopSchedule.MAX_MINUTES} 之间的分钟数", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        is StopSchedule.AtTime -> {
            var h by remember(current.hour) { mutableStateOf(current.hour.toString()) }
            var m by remember(current.minute) { mutableStateOf(current.minute.toString()) }
            fun push() {
                val hh = h.toIntOrNull(); val mm = m.toIntOrNull()
                if (hh != null && mm != null && StopSchedule.validate(StopSchedule.AtTime(hh, mm)) == null) onChange(StopSchedule.AtTime(hh, mm))
            }
            val bad = h.toIntOrNull() == null || m.toIntOrNull() == null ||
                StopSchedule.validate(StopSchedule.AtTime(h.toIntOrNull() ?: -1, m.toIntOrNull() ?: -1)) != null
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(h, { h = it.filter(Char::isDigit).take(2); push() }, label = { Text("时") },
                    isError = bad, enabled = enabled, singleLine = true, modifier = Modifier.width(90.dp))
                Text(":")
                OutlinedTextField(m, { m = it.filter(Char::isDigit).take(2); push() }, label = { Text("分") },
                    isError = bad, enabled = enabled, singleLine = true, modifier = Modifier.width(90.dp))
            }
            Text(
                if (bad) "时间不合法（时 0～23，分 0～59）" else "若该时刻今天已过，则指明天同一时刻。",
                style = MaterialTheme.typography.bodySmall,
                color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
        }
        StopSchedule.Off -> Unit
    }
    if (!enabled) Text("运行中不能修改定时，停止后再设置。", style = MaterialTheme.typography.bodySmall)
}
