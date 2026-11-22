package com.pddhelper.autoswipe.app.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFFE02E24))) {
                MainRoute(viewModel)
            }
        }
    }
}

@Composable
private fun MainRoute(viewModel: MainViewModel) {
    val context = LocalContext.current
    val permissions by viewModel.permissions.collectAsState()
    val runState by viewModel.runState.collectAsState()
    val stats by viewModel.schedulerStats.collectAsState()
    val quickTest by viewModel.quickTest.collectAsState()
    val fixedSeed by viewModel.fixedSeed.collectAsState()
    val runMessage by viewModel.runMessage.collectAsState()
    val profiles by viewModel.profiles.collectAsState()
    val activeId by viewModel.activeId.collectAsState()
    val settings by viewModel.settings.collectAsState()

    // 从系统设置返回后立即刷新；停留在本页时每秒轮询一次，保证 2 秒内反映最新状态
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.ensureServiceIfNeeded()
            while (true) {
                viewModel.refresh()
                delay(1000)
            }
        }
    }

    // Android 13+ 通知权限：先弹系统授权框；被拒后（多半已永久拒绝）再跳通知设置页
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.refresh()
        if (!granted) SettingsNavigator.openNotification(context)
    }

    MainScreen(
        permissions = permissions,
        runState = runState,
        stats = stats,
        quickTest = quickTest,
        fixedSeed = fixedSeed,
        runMessage = runMessage,
        profiles = profiles,
        activeId = activeId,
        settings = settings,
        onSelectProfile = viewModel::selectProfile,
        onOverlayEnabled = { on ->
            viewModel.setOverlayEnabled(on)
            // 没有悬浮窗权限时，开关只是记下意图，同时引导去授权
            if (on && !permissions.overlayGranted) SettingsNavigator.openOverlay(context)
        },
        onHideOverlayWhenRunning = viewModel::setHideOverlayWhenRunning,
        onStopSchedule = viewModel::setStopSchedule,
        onOpenSettings = { context.startActivity(android.content.Intent(context, SettingsActivity::class.java)) },
        onStart = viewModel::startRun,
        onStop = viewModel::stopRun,
        onPause = viewModel::pauseRun,
        onResume = viewModel::resumeRun,
        onQuickTest = viewModel::setQuickTest,
        onFixedSeed = viewModel::setFixedSeed,
        onOpenAccessibility = { SettingsNavigator.openAccessibility(context) },
        onOpenOverlay = { SettingsNavigator.openOverlay(context) },
        onOpenNotification = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                SettingsNavigator.openNotification(context)
            }
        },
        onOpenBattery = { SettingsNavigator.openBattery(context) },
        onOpenAppDetails = { SettingsNavigator.openAppDetails(context) },
        onOpenGestureTest = { context.startActivity(android.content.Intent(context, GestureTestActivity::class.java)) },
    )
}
