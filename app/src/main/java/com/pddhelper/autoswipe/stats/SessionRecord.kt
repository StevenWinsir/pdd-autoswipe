package com.pddhelper.autoswipe.stats

import com.pddhelper.autoswipe.engine.scheduler.SchedulerStats
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunState
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 一次运行（从"开始"到"停止/中断"）为什么结束。 */
enum class EndCause(val label: String) {
    USER("手动停止"),
    TIMER("到达定时"),
    LIMIT("达到总运行上限"),
    /** 第 9 轮：规则的任务全部完成（预算/今日次数用完）。 */
    TASKS_DONE("任务全部完成"),
    /** 第 11 轮：每日计划全部执行完（含失败/跳过的项）。 */
    PLAN_DONE("计划全部完成"),
    /** 第 13 轮：未充电且电量低于设定值，自动停止。 */
    LOW_BATTERY("电量过低自动停止"),
    FAULT("异常中断（如无障碍断开）"),
    /** 进程被系统终止：下次启动时由仓库补记。 */
    INTERRUPTED("被系统终止"),
    /** 记录写入时尚未结束；重启后仍是此值则转为 [INTERRUPTED]。 */
    RUNNING("进行中"),
}

/**
 * 一次运行的统计（2.8）：开始/结束时间、滑动次数、各偶发行为次数、自动暂停次数和原因、手势取消次数。
 * 只含计数和时间，不含任何页面内容。
 */
data class SessionRecord(
    val startedAtMs: Long,
    val endedAtMs: Long,
    val profileName: String,
    val swipes: Int = 0,
    val revisits: Int = 0,
    val longDwells: Int = 0,
    val shortSwipes: Int = 0,
    /** 节奏会话数（调度器的"会话"，与本记录所指的"一次运行"不同）。 */
    val rhythmSessions: Int = 0,
    val rests: Int = 0,
    val manualPauses: Int = 0,
    val pauseReasons: Map<AutoPauseReason, Int> = emptyMap(),
    val cause: EndCause = EndCause.RUNNING,
    /** 第 11 轮：按 App / 按任务的明细；v1 记录为空。 */
    val apps: List<AppStat> = emptyList(),
    /** 第 11 轮：是否"按计划运行"。 */
    val planned: Boolean = false,
) {
    val autoPauses: Int get() = pauseReasons.values.sum()
    val gestureCancels: Int get() = pauseReasons[AutoPauseReason.GESTURE_CANCELLED] ?: 0
    val durationMs: Long get() = (endedAtMs - startedAtMs).coerceAtLeast(0)

    /** 同时写进调试日志的运行标签，统计页与日志靠它对照。 */
    fun tag(zone: ZoneId = ZoneId.systemDefault()): String = tagOf(startedAtMs, zone)

    companion object {
        private val TAG_FMT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
        fun tagOf(startedAtMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
            TAG_FMT.format(Instant.ofEpochMilli(startedAtMs).atZone(zone))
    }
}

/**
 * 边运行边累计：状态变化（自动暂停/手动暂停次数与原因）+ 调度器计数，随时可生成快照。
 * 自动暂停按"次"计：从非自动暂停状态进入自动暂停算一次，记首个原因（暂停中原因变化不重复计）。
 */
class SessionTracker(
    private val startedAtMs: Long,
    private val profileName: String,
    /** 第 11 轮：按 App / 按任务的明细（新开的自动暂停也记到当前 App 名下）。 */
    val apps: AppStatsTracker = AppStatsTracker(),
    private val planned: Boolean = false,
) {
    private var prev: RunState = RunState.Running
    private var manualPauses = 0
    private val reasons = linkedMapOf<AutoPauseReason, Int>()

    /** 返回本次状态变化是否新开了一次自动暂停（供日志标注）。 */
    fun onState(s: RunState): Boolean {
        var newAuto = false
        if (s is RunState.AutoPaused && prev !is RunState.AutoPaused) {
            reasons.merge(s.reason, 1, Int::plus)
            apps.onAutoPause(s.reason)
            newAuto = true
        }
        if (s == RunState.ManualPaused && prev != RunState.ManualPaused) manualPauses++
        prev = s
        return newAuto
    }

    fun snapshot(stats: SchedulerStats, nowWallMs: Long, cause: EndCause) = SessionRecord(
        startedAtMs = startedAtMs, endedAtMs = nowWallMs, profileName = profileName,
        swipes = stats.swipes, revisits = stats.revisits, longDwells = stats.longDwells, shortSwipes = stats.shortSwipes,
        rhythmSessions = stats.sessions, rests = stats.rests,
        manualPauses = manualPauses, pauseReasons = reasons.toMap(), cause = cause,
        apps = apps.snapshot(), planned = planned,
    )
}

/**
 * 文本编码：一行一条记录，字段用 `|` 分隔、方案名 URL 编码；损坏的行直接丢弃，不影响其他记录。
 * v1 = 13 个字段；v2（第 11 轮）= v1 + 第 14 个字段"是否按计划 + 按 App 明细"。没有明细的记录仍写成 v1（旧版本也能读）。
 */
object SessionCodec {
    private const val VERSION = "v1"
    private const val VERSION2 = "v2"

    fun encode(r: SessionRecord): String {
        val v2 = r.apps.isNotEmpty() || r.planned
        return (
            listOf(
                if (v2) VERSION2 else VERSION, r.startedAtMs, r.endedAtMs, URLEncoder.encode(r.profileName, "UTF-8"),
                r.swipes, r.revisits, r.longDwells, r.shortSwipes, r.rhythmSessions, r.rests, r.manualPauses,
                r.cause.name,
                r.pauseReasons.entries.joinToString(",") { "${it.key.name}:${it.value}" },
            ) + if (v2) listOf((if (r.planned) "P" else "-") + AppStatCodec.encode(r.apps)) else emptyList()
            ).joinToString("|")
    }

    fun decode(line: String): SessionRecord? {
        val p = line.split("|")
        val v2 = p.size == 14 && p[0] == VERSION2
        if (!v2 && (p.size != 13 || p[0] != VERSION)) return null
        return try {
            val reasons = if (p[12].isBlank()) emptyMap() else p[12].split(",").associate {
                val (k, v) = it.split(":")
                AutoPauseReason.valueOf(k) to v.toInt().also { n -> require(n >= 0) }
            }
            SessionRecord(
                startedAtMs = p[1].toLong(), endedAtMs = p[2].toLong(),
                profileName = URLDecoder.decode(p[3], "UTF-8"),
                swipes = p[4].toInt(), revisits = p[5].toInt(), longDwells = p[6].toInt(), shortSwipes = p[7].toInt(),
                rhythmSessions = p[8].toInt(), rests = p[9].toInt(), manualPauses = p[10].toInt(),
                cause = EndCause.valueOf(p[11]), pauseReasons = reasons,
                apps = if (v2) AppStatCodec.decode(p[13].drop(1)) else emptyList(),
                planned = v2 && p[13].startsWith("P"),
            )
        } catch (_: Exception) {
            null
        }
    }

    fun decodeAll(text: String?): List<SessionRecord> =
        text.orEmpty().lineSequence().filter { it.isNotBlank() }.mapNotNull(::decode).toList()

    fun encodeAll(records: List<SessionRecord>): String = records.joinToString("\n") { encode(it) }

    /** 保留最近 [max] 条（按开始时间新→旧）；同一开始时间只留最新写入的一条（运行中会反复更新同一条）。 */
    fun merge(existing: List<SessionRecord>, incoming: SessionRecord, max: Int = MAX_RECORDS): List<SessionRecord> =
        (existing.filterNot { it.startedAtMs == incoming.startedAtMs } + incoming)
            .sortedByDescending { it.startedAtMs }.take(max)

    /** 进程被杀后遗留的"进行中"记录，统一转为 [EndCause.INTERRUPTED]。 */
    fun markInterrupted(records: List<SessionRecord>): List<SessionRecord> =
        records.map { if (it.cause == EndCause.RUNNING) it.copy(cause = EndCause.INTERRUPTED) else it }

    const val MAX_RECORDS = 200
}
