package com.pddhelper.autoswipe.app.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.pddhelper.autoswipe.data.StartGate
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
            AppTheme {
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
    val gestureIssue by viewModel.gestureIssue.collectAsState()
    val taskRules by viewModel.taskRules.collectAsState()
    val todayRows by viewModel.todayRows.collectAsState()
    val versionNotices by viewModel.versionNotices.collectAsState()
    val runMode by viewModel.runMode.collectAsState()
    val runCtx by viewModel.runContext.collectAsState()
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

    // 首次启动：必须先确认使用说明与风险提示，才能进入主界面（未确认也无法开始运行，见 StartGate）
    var showDisclaimer by rememberSaveable { mutableStateOf(false) }
    if (!StartGate.isAccepted(settings.acceptedDisclaimerVersion)) {
        DisclaimerScreen(onAccept = viewModel::acceptDisclaimer, onClose = {})
        return
    }
    if (showDisclaimer) {
        BackHandler { showDisclaimer = false }
        DisclaimerScreen(onAccept = null, onClose = { showDisclaimer = false })
        return
    }

    MainScreen(
        permissions = permissions,
        runState = runState,
        stats = stats,
        gestureIssue = gestureIssue,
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
        onIgnorePageType = viewModel::setIgnorePageType,
        onDwellOverride = viewModel::setDwellOverride,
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
        onOpenStats = { context.startActivity(android.content.Intent(context, StatsActivity::class.java)) },
        onOpenCalibration = { context.startActivity(android.content.Intent(context, CalibrationActivity::class.java)) },
        onOpenKeepAlive = { context.startActivity(android.content.Intent(context, KeepAliveActivity::class.java)) },
        onShowDisclaimer = { showDisclaimer = true },
        versionName = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "" },
        taskRules = taskRules,
        runContext = runCtx.describe(null),
        onToggleRule = viewModel::setRuleEnabled,
        onOpenGestureTest = { context.startActivity(android.content.Intent(context, GestureTestActivity::class.java)) },
        onOpenClickTest = { context.startActivity(android.content.Intent(context, ClickTestActivity::class.java)) },
        onOpenTools = {
            val err = com.pddhelper.autoswipe.tools.ToolsOverlay.open()
            android.widget.Toast.makeText(context, err ?: "工具条已打开：切到目标 App 后使用", android.widget.Toast.LENGTH_LONG).show()
        },
        onOpenRuleManager = { context.startActivity(android.content.Intent(context, RuleManagerActivity::class.java)) },
        onOpenSamples = { context.startActivity(android.content.Intent(context, SamplesActivity::class.java)) },
        todayRows = todayRows,
        versionNotices = versionNotices,
        runMode = runMode,
        onStartPlan = viewModel::startPlan,
        onOpenPlan = { context.startActivity(android.content.Intent(context, PlanEditorActivity::class.java)) },
        onAckVersion = viewModel::acknowledgeVersion,
    )
}
