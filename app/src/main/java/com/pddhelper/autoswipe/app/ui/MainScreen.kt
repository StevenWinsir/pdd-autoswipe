package com.pddhelper.autoswipe.app.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.pddhelper.autoswipe.state.RunState
import com.pddhelper.autoswipe.state.displayText

private val Green = Color(0xFF2E9E4F)
private val Grey = Color(0xFF9E9E9E)
private val Red = Color(0xFFD32F2F)

@Composable
fun MainScreen(
    permissions: PermissionSnapshot,
    runState: RunState,
    onOpenAccessibility: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenNotification: () -> Unit,
    onOpenBattery: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onOpenGestureTest: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("拼多多上滑助手", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        StatusCard(runState, permissions)

        Text("权限检查清单", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        PermissionItem(
            title = "无障碍服务",
            desc = if (permissions.accessibilityEnabled && runState is RunState.Error)
                "已在系统中开启，但服务尚未连接"
            else "用于执行滑动手势、判断前台页面（必需）",
            granted = permissions.accessibilityEnabled && runState !is RunState.Error,
            onClick = onOpenAccessibility,
        )
        PermissionItem(
            title = "悬浮窗权限",
            desc = "用于运行时的悬浮控制面板（必需）",
            granted = permissions.overlayGranted,
            onClick = onOpenOverlay,
        )
        PermissionItem(
            title = "通知权限",
            desc = "用于前台服务的常驻通知（必需）",
            granted = permissions.notificationGranted,
            onClick = onOpenNotification,
        )
        PermissionItem(
            title = "电池优化白名单",
            desc = "建议开启，降低后台被系统清理的概率（可选）",
            granted = permissions.batteryIgnored,
            onClick = onOpenBattery,
        )

        OutlinedButton(onClick = onOpenGestureTest, modifier = Modifier.fillMaxWidth()) { Text("手势测试页（第 2 轮）") }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            RestrictedSettingsGuide(onOpenAppDetails)
        }
    }
}

@Composable
private fun StatusCard(runState: RunState, permissions: PermissionSnapshot) {
    val color = when (runState) {
        is RunState.Error -> Red
        RunState.Idle -> Green
        else -> Grey
    }
    Card(colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.12f))) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Dot(color)
            Column {
                Text(runState.displayText(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (runState is RunState.Error && !permissions.accessibilityEnabled) {
                    Text("请先在下方开启无障碍服务", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun PermissionItem(title: String, desc: String, granted: Boolean, onClick: () -> Unit) {
    Card {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Dot(if (granted) Green else Grey)
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(desc, style = MaterialTheme.typography.bodySmall)
                Text(
                    if (granted) "已开启" else "未开启",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (granted) Green else Red,
                )
            }
            if (!granted) Button(onClick = onClick) { Text("去开启") }
            else OutlinedButton(onClick = onClick) { Text("查看") }
        }
    }
}

/** Android 13+ 侧载应用开启无障碍前，需先"允许受限设置"。 */
@Composable
private fun RestrictedSettingsGuide(onOpenAppDetails: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "无法开启无障碍？（Android 13 及以上）",
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
            )
            Text(
                "侧载安装的应用，系统会把无障碍选项置灰并提示“受限制的设置”。需要先放开限制：",
                style = MaterialTheme.typography.bodySmall,
            )
            GuideStep(1, "点下方按钮，打开本应用的“应用信息”页。")
            GuideStep(2, "点击右上角“⋮”菜单（部分系统在页面底部或“更多”里）。")
            GuideStep(3, "选择“允许受限设置”，按提示验证锁屏密码或指纹。")
            GuideStep(4, "返回本页，点上方无障碍的“去开启”，在列表里找到“拼多多上滑助手”并打开。")
            Text(
                "提示：若“⋮”菜单里没有该选项，请先回到无障碍设置点击一次本应用（会弹出受限提示），再回来重试。",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = onOpenAppDetails, modifier = Modifier.fillMaxWidth()) { Text("打开应用信息页") }
        }
    }
}

@Composable
private fun GuideStep(index: Int, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        Text(
            "$index",
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
                .padding(top = 2.dp),
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Dot(color: Color) {
    Spacer(Modifier.size(14.dp).clip(CircleShape).background(color))
}
