package com.pddhelper.autoswipe.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.UUID

private val Context.dataStore by preferencesDataStore(name = "autoswipe")

/**
 * 进程级数据中心（手动单例）：方案集合 + 应用设置，内存里是 StateFlow（界面、悬浮窗、通知共同订阅），
 * 每次变更异步落盘到 DataStore。由 Application 在进程启动时 [init]（无障碍服务拉起进程时也会走到）。
 *
 * 启动时同步读一次磁盘（小文件）以保证 StateFlow 初值就是真实数据，避免默认值覆盖已保存的配置。
 */
object AppData {
    private val K_PROFILES = stringPreferencesKey("profiles")
    private val K_DEFAULT = stringPreferencesKey("default_profile")
    private val K_OVERLAY_ON = booleanPreferencesKey("overlay_enabled")
    private val K_HIDE_RUN = booleanPreferencesKey("hide_overlay_running")
    private val K_SIDE = stringPreferencesKey("overlay_side")
    private val K_Y = floatPreferencesKey("overlay_y")
    private val K_STOP = stringPreferencesKey("stop_schedule")
    private val K_DISCLAIMER = intPreferencesKey("disclaimer_version")
    private val K_DEBUG_LOG = booleanPreferencesKey("debug_log")
    private val K_DW_ON = booleanPreferencesKey("dwell_override_on")
    private val K_DW_MIN = floatPreferencesKey("dwell_override_min")
    private val K_DW_MAX = floatPreferencesKey("dwell_override_max")
    private val K_LENIENT = booleanPreferencesKey("lenient_page_check")
    private val K_LEARNED = stringPreferencesKey("learned_rule")
    private val K_CAL_POS = stringPreferencesKey("calib_pos")
    private val K_CAL_NEG = stringPreferencesKey("calib_neg")
    private val K_ENABLED_RULES = androidx.datastore.preferences.core.stringSetPreferencesKey("enabled_rules")
    private val K_PLAN = stringPreferencesKey("day_plan")
    private val K_APP_VERSIONS = stringPreferencesKey("app_versions_ack")
    private val K_LOW_BATT = intPreferencesKey("guard_low_battery_pct")
    private val K_OVERHEAT = intPreferencesKey("guard_overheat_c")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var appContext: Context? = null

    private val _profiles = MutableStateFlow(ProfilesState())
    val profiles: StateFlow<ProfilesState> = _profiles.asStateFlow()

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    /** 当前使用的方案 id（运行中切换后下一次滑动生效）。进程内状态，启动时 = 默认方案。 */
    private val _activeId = MutableStateFlow(ProfileTemplates.DEFAULT_ID)
    val activeId: StateFlow<String> = _activeId.asStateFlow()

    val activeProfile: ParamProfile get() = _profiles.value.find(_activeId.value) ?: _profiles.value.default

    private val _plan = MutableStateFlow(com.pddhelper.autoswipe.automation.plan.DayPlan())

    /** 第 11 轮：每日计划。 */
    val plan: StateFlow<com.pddhelper.autoswipe.automation.plan.DayPlan> = _plan.asStateFlow()

    private val _appVersions = MutableStateFlow<Map<String, String>>(emptyMap())

    /** 第 11 轮：目标 App 已确认过的版本（包名 → versionName），版本变化提示用。 */
    val appVersions: StateFlow<Map<String, String>> = _appVersions.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        val prefs = runBlocking { context.applicationContext.dataStore.data.first() }
        val st = ProfilesState(
            custom = ProfileCodec.decode(prefs[K_PROFILES]),
            defaultId = prefs[K_DEFAULT] ?: ProfileTemplates.DEFAULT_ID,
        )
        _profiles.value = st
        _activeId.value = st.default.id
        _settings.value = AppSettings(
            overlayEnabled = prefs[K_OVERLAY_ON] ?: true,
            hideOverlayWhenRunning = prefs[K_HIDE_RUN] ?: false,
            overlaySide = runCatching { OverlaySide.valueOf(prefs[K_SIDE] ?: "") }.getOrDefault(OverlaySide.RIGHT),
            overlayYFraction = (prefs[K_Y] ?: 0.3f).coerceIn(0f, 1f),
            stopSchedule = StopSchedule.decode(prefs[K_STOP]),
            acceptedDisclaimerVersion = prefs[K_DISCLAIMER] ?: 0,
            debugLogEnabled = prefs[K_DEBUG_LOG] ?: false,
            ignorePageType = prefs[K_LENIENT] ?: false,
            dwellOverride = DwellOverride(prefs[K_DW_ON] ?: false, (prefs[K_DW_MIN] ?: 1f).toDouble(), (prefs[K_DW_MAX] ?: 3f).toDouble()),
            learnedRule = com.pddhelper.autoswipe.guard.LearnedRule.decode(prefs[K_LEARNED]),
            calibPositives = com.pddhelper.autoswipe.guard.PageFeatures.decodeList(prefs[K_CAL_POS]),
            calibNegatives = com.pddhelper.autoswipe.guard.PageFeatures.decodeList(prefs[K_CAL_NEG]),
            enabledRules = prefs[K_ENABLED_RULES].orEmpty(),
            deviceGuard = com.pddhelper.autoswipe.monitor.DeviceGuardConfig().let { d ->
                val c = com.pddhelper.autoswipe.monitor.DeviceGuardConfig(prefs[K_LOW_BATT] ?: d.lowBatteryPct, prefs[K_OVERHEAT] ?: d.overheatC)
                if (com.pddhelper.autoswipe.monitor.DeviceGuardConfig.validate(c) == null) c else d
            },
        )
        _plan.value = com.pddhelper.autoswipe.automation.plan.DayPlanCodec.decode(prefs[K_PLAN])
        _appVersions.value = prefs[K_APP_VERSIONS].orEmpty().lineSequence().mapNotNull { l ->
            l.split('=', limit = 2).takeIf { it.size == 2 && it[0].isNotBlank() }?.let { it[0] to it[1] }
        }.toMap()
        // 升级后用已保存的样本按最新学习规则重算一次，不必让用户重新校准
        _settings.value.let { st ->
            if (st.calibPositives.size >= com.pddhelper.autoswipe.guard.VideoRuleLearner.MIN_POSITIVES) {
                val r = com.pddhelper.autoswipe.guard.VideoRuleLearner.learn(st.calibPositives, st.calibNegatives)
                if (r is com.pddhelper.autoswipe.guard.LearnResult.Ok && r.rule != st.learnedRule) _settings.value = st.copy(learnedRule = r.rule)
            }
        }
        DebugLog.enabled = _settings.value.debugLogEnabled
    }

    fun newId(): String = "u_" + UUID.randomUUID().toString().take(8)

    /** 选择当前使用的方案（运行中也可调用，下一次滑动起生效）。 */
    fun selectActive(id: String): Boolean {
        if (_profiles.value.find(id) == null) return false
        _activeId.value = id
        return true
    }

    /** 应用一次方案操作；成功则持久化并返回新状态，失败返回原因。 */
    @Synchronized
    fun applyOp(op: (ProfilesState) -> ProfileOpResult): ProfileOpResult {
        val r = op(_profiles.value)
        if (r is ProfileOpResult.Ok) {
            _profiles.value = r.state
            if (_profiles.value.find(_activeId.value) == null) _activeId.value = r.state.default.id
            persist { it[K_PROFILES] = ProfileCodec.encode(r.state.custom); it[K_DEFAULT] = r.state.defaultId }
        }
        return r
    }

    /** 修改每日计划并持久化（第 11 轮）。 */
    @Synchronized
    fun updatePlan(transform: (com.pddhelper.autoswipe.automation.plan.DayPlan) -> com.pddhelper.autoswipe.automation.plan.DayPlan) {
        val p = transform(_plan.value)
        _plan.value = p
        persist { it[K_PLAN] = com.pddhelper.autoswipe.automation.plan.DayPlanCodec.encode(p) }
    }

    /** 记下（确认）目标 App 的版本（第 11 轮）。 */
    @Synchronized
    fun acknowledgeAppVersions(update: Map<String, String>) {
        val m = _appVersions.value + update
        if (m == _appVersions.value) return
        _appVersions.value = m
        persist { it[K_APP_VERSIONS] = m.entries.sortedBy { e -> e.key }.joinToString("\n") { e -> "${e.key}=${e.value}" } }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val s = transform(_settings.value)
        _settings.value = s
        DebugLog.enabled = s.debugLogEnabled
        persist {
            it[K_OVERLAY_ON] = s.overlayEnabled
            it[K_HIDE_RUN] = s.hideOverlayWhenRunning
            it[K_SIDE] = s.overlaySide.name
            it[K_Y] = s.overlayYFraction
            it[K_STOP] = StopSchedule.encode(s.stopSchedule)
            it[K_DISCLAIMER] = s.acceptedDisclaimerVersion
            it[K_DEBUG_LOG] = s.debugLogEnabled
            it[K_LENIENT] = s.ignorePageType
            it[K_DW_ON] = s.dwellOverride.enabled
            it[K_DW_MIN] = s.dwellOverride.minS.toFloat()
            it[K_DW_MAX] = s.dwellOverride.maxS.toFloat()
            s.learnedRule?.let { r -> it[K_LEARNED] = r.encode() } ?: it.remove(K_LEARNED)
            it[K_CAL_POS] = com.pddhelper.autoswipe.guard.PageFeatures.encodeList(s.calibPositives)
            it[K_CAL_NEG] = com.pddhelper.autoswipe.guard.PageFeatures.encodeList(s.calibNegatives)
            it[K_ENABLED_RULES] = s.enabledRules
            it[K_LOW_BATT] = s.deviceGuard.lowBatteryPct
            it[K_OVERHEAT] = s.deviceGuard.overheatC
        }
    }

    private fun persist(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        val ctx = appContext ?: return
        scope.launch { ctx.dataStore.edit { block(it) } }
    }
}
