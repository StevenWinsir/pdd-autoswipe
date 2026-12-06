package com.pddhelper.autoswipe.monitor

import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunState
import java.util.Locale
import kotlin.math.max

/**
 * 第 13 轮：长稳与设备保护（纯逻辑，JVM 可测）。
 *
 * 运行期间每 [DeviceMonitor.SAMPLE_INTERVAL_MS] 采一次本进程的内存/线程/文件句柄与电池电量/温度/充电状态：
 * - [DeviceProtection]：过热自动暂停（降温后自动继续）、低电量（未充电）自动停止；
 * - [LongRunReport]：运行结束时汇总为一份长稳报告（内存趋势、每小时耗电、最高温度），写日志并保存最近 20 份。
 *
 * 只含数字，不含任何页面内容。
 */
data class DeviceSample(
    /** 自运行开始的单调时钟毫秒。 */
    val atMs: Long,
    /** Java 堆已用（KB）。 */
    val heapKb: Long,
    /** 原生堆已分配（KB；OCR 的位图与模型主要在这里）。 */
    val nativeKb: Long,
    /** 进程 PSS（KB）；取不到为 -1。 */
    val pssKb: Long = -1,
    val threads: Int = -1,
    val fds: Int = -1,
    /** 电量百分比；取不到为 -1。 */
    val batteryPct: Int = -1,
    val charging: Boolean = false,
    /** 电池温度（0.1 ℃）；取不到为 null。 */
    val tempDeciC: Int? = null,
) {
    /** 内存趋势用的"总内存"：有 PSS 用 PSS，否则 Java 堆 + 原生堆。 */
    val memKb: Long get() = if (pssKb > 0) pssKb else heapKb + nativeKb

    fun logLine(): String = buildString {
        append("HEALTH min=").append(atMs / 60_000)
        append(" heapMb=").append(heapKb / 1024)
        append(" nativeMb=").append(nativeKb / 1024)
        if (pssKb > 0) append(" pssMb=").append(pssKb / 1024)
        if (threads >= 0) append(" threads=").append(threads)
        if (fds >= 0) append(" fds=").append(fds)
        if (batteryPct >= 0) append(" batt=").append(batteryPct).append('%')
        append(" chg=").append(if (charging) 1 else 0)
        tempDeciC?.let { append(" temp=").append(String.format(Locale.US, "%.1f", it / 10.0)) }
    }
}

/**
 * 设备保护设置。0 = 关闭该项。
 * @param lowBatteryPct 未充电且电量 ≤ 该值时自动停止（默认 15%）。
 * @param overheatC 电池温度 ≥ 该值时自动暂停，降到 [overheatC] - [COOL_MARGIN_C] 以下且至少暂停 [MIN_COOL_MS] 后自动继续（默认 45 ℃）。
 */
data class DeviceGuardConfig(val lowBatteryPct: Int = 15, val overheatC: Int = 45) {
    companion object {
        const val COOL_MARGIN_C = 3
        const val MIN_COOL_MS = 3 * 60_000L
        val BATTERY_RANGE = 5..50
        val TEMP_RANGE = 38..55

        fun validate(c: DeviceGuardConfig): String? = when {
            c.lowBatteryPct != 0 && c.lowBatteryPct !in BATTERY_RANGE -> "低电量阈值应为 0（关闭）或 ${BATTERY_RANGE.first}～${BATTERY_RANGE.last}%"
            c.overheatC != 0 && c.overheatC !in TEMP_RANGE -> "过热阈值应为 0（关闭）或 ${TEMP_RANGE.first}～${TEMP_RANGE.last} ℃"
            else -> null
        }

        fun describe(c: DeviceGuardConfig): String = listOf(
            if (c.lowBatteryPct > 0) "电量 ≤ ${c.lowBatteryPct}%（未充电）自动停止" else "低电量保护已关闭",
            if (c.overheatC > 0) "电池 ≥ ${c.overheatC} ℃ 自动暂停，降到 ${c.overheatC - COOL_MARGIN_C} ℃ 以下自动继续" else "过热保护已关闭",
        ).joinToString("；")
    }
}

sealed interface DeviceAction {
    data object None : DeviceAction
    data class PauseOverheat(val tempDeciC: Int) : DeviceAction
    data class ResumeCooled(val tempDeciC: Int) : DeviceAction
    data class StopLowBattery(val pct: Int) : DeviceAction
}

/**
 * 设备保护判定。每次采样调用一次 [evaluate]，调用方按返回值发事件（暂停 = AutoPause(OVERHEAT)，继续 = AutoResume，停止 = 停止运行）。
 *
 * - 低电量要求**连续 2 次**采样都满足（电量读数偶有跳变），只在运行/暂停/休息中生效；充电中不停。
 * - 过热：运行中或非"只能由用户处理"的自动暂停中 → 暂停为 OVERHEAT（该原因守卫不会自动恢复，也不会被覆盖）；
 *   只有本判定能把 OVERHEAT 恢复：温度降到阈值 - 3 ℃ 以下且已暂停 ≥ 3 分钟。手动暂停/休息中不动它（恢复后下一次采样再判断）。
 * - 温度/电量读不到时不做任何动作（不因为读不到就停）。
 */
class DeviceProtection(private val config: () -> DeviceGuardConfig) {
    private var lowStreak = 0
    private var pausedAtMs: Long? = null

    fun evaluate(s: DeviceSample, state: RunState): DeviceAction {
        val c = config()
        val active = state == RunState.Running || state is RunState.AutoPaused || state == RunState.ManualPaused || state == RunState.Resting
        if (!active) { lowStreak = 0; return DeviceAction.None }

        // 低电量
        if (c.lowBatteryPct > 0 && s.batteryPct in 0..c.lowBatteryPct && !s.charging) {
            if (++lowStreak >= LOW_STREAK) return DeviceAction.StopLowBattery(s.batteryPct)
        } else {
            lowStreak = 0
        }

        val temp = s.tempDeciC
        val paused = state as? RunState.AutoPaused
        if (paused?.reason == AutoPauseReason.OVERHEAT) {
            if (pausedAtMs == null) pausedAtMs = s.atMs // 进程内第一次看到（例如设置改了阈值），从现在起算
            if (temp == null) return DeviceAction.None
            val cooled = c.overheatC <= 0 || temp <= (c.overheatC - DeviceGuardConfig.COOL_MARGIN_C) * 10
            return if (cooled && s.atMs - pausedAtMs!! >= DeviceGuardConfig.MIN_COOL_MS) {
                pausedAtMs = null
                DeviceAction.ResumeCooled(temp)
            } else DeviceAction.None
        }
        pausedAtMs = null
        if (c.overheatC <= 0 || temp == null || temp < c.overheatC * 10) return DeviceAction.None
        val canPause = state == RunState.Running || (paused != null && !paused.reason.sticky)
        if (!canPause) return DeviceAction.None
        pausedAtMs = s.atMs
        return DeviceAction.PauseOverheat(temp)
    }

    private companion object { const val LOW_STREAK = 2 }
}

/**
 * 一次运行的长稳报告。
 * @param memSlopeMbPerH 预热（前 10 分钟）之后内存的线性回归斜率；样本跨度不足 20 分钟为 null。
 * @param drainPctPerH 未充电时段的平均每小时耗电；未充电时长不足 15 分钟为 null。
 */
data class LongRunReport(
    val startedAtWall: Long,
    val durationMs: Long,
    val samples: Int,
    val memStartMb: Int,
    val memMaxMb: Int,
    val memEndMb: Int,
    val memSlopeMbPerH: Double?,
    val heapMaxMb: Int,
    val nativeMaxMb: Int,
    val threadsStart: Int,
    val threadsMax: Int,
    val fdsStart: Int,
    val fdsMax: Int,
    val batteryStart: Int,
    val batteryEnd: Int,
    val dischargeMs: Long,
    val drainPctPerH: Double?,
    val maxTempDeciC: Int?,
    val overheatPauses: Int,
    val lowBatteryStop: Boolean,
) {
    /** 结论（空 = 平稳）。 */
    val warnings: List<String>
        get() = buildList {
            if (memSlopeMbPerH != null && memSlopeMbPerH > MEM_SLOPE_WARN && memMaxMb - memStartMb > MEM_RISE_WARN) {
                add("内存持续上涨（约 ${fmt1(memSlopeMbPerH)} MB/小时）")
            }
            if (threadsStart >= 0 && threadsMax - threadsStart > THREAD_RISE_WARN) add("线程数上涨 ${threadsMax - threadsStart}")
            if (fdsStart >= 0 && fdsMax - fdsStart > FD_RISE_WARN) add("文件句柄上涨 ${fdsMax - fdsStart}")
            if (drainPctPerH != null && drainPctPerH > DRAIN_WARN) add("耗电偏高（${fmt1(drainPctPerH)}%/小时，含屏幕常亮与视频播放）")
            if (maxTempDeciC != null && maxTempDeciC >= HOT_WARN_DECI) add("最高温度 ${fmt1(maxTempDeciC / 10.0)} ℃")
            if (overheatPauses > 0) add("过热暂停 $overheatPauses 次")
            if (lowBatteryStop) add("低电量自动停止")
        }

    val stable: Boolean get() = warnings.isEmpty()

    fun logLine(): String = buildString {
        append("LONGRUN durMin=").append(durationMs / 60_000)
        append(" samples=").append(samples)
        append(" memMb=").append(memStartMb).append('/').append(memMaxMb).append('/').append(memEndMb)
        append(" memSlopeMbH=").append(memSlopeMbPerH?.let(::fmt1) ?: "-")
        append(" heapMaxMb=").append(heapMaxMb).append(" nativeMaxMb=").append(nativeMaxMb)
        if (threadsStart >= 0) append(" threads=").append(threadsStart).append('/').append(threadsMax)
        if (fdsStart >= 0) append(" fds=").append(fdsStart).append('/').append(fdsMax)
        if (batteryStart >= 0) append(" batt=").append(batteryStart).append("->").append(batteryEnd)
        append(" drainPctH=").append(drainPctPerH?.let(::fmt1) ?: "-")
        append(" dischargeMin=").append(dischargeMs / 60_000)
        append(" maxTemp=").append(maxTempDeciC?.let { fmt1(it / 10.0) } ?: "-")
        append(" overheatPauses=").append(overheatPauses)
        append(" lowBattStop=").append(if (lowBatteryStop) 1 else 0)
        append(" verdict=").append(if (stable) "STABLE" else "WARN")
    }

    companion object {
        const val WARMUP_MS = 10 * 60_000L
        const val MIN_TREND_SPAN_MS = 20 * 60_000L
        const val MIN_DISCHARGE_MS = 15 * 60_000L
        const val MEM_SLOPE_WARN = 20.0
        const val MEM_RISE_WARN = 15
        const val THREAD_RISE_WARN = 30
        const val FD_RISE_WARN = 100
        const val DRAIN_WARN = 20.0
        const val HOT_WARN_DECI = 43 * 10

        fun of(
            startedAtWall: Long,
            durationMs: Long,
            samples: List<DeviceSample>,
            overheatPauses: Int = 0,
            lowBatteryStop: Boolean = false,
        ): LongRunReport? {
            if (samples.isEmpty()) return null
            val mem = samples.map { (it.memKb / 1024).toInt() }
            val post = samples.filter { it.atMs >= WARMUP_MS }
            val slope = if (post.size >= 3 && post.last().atMs - post.first().atMs >= MIN_TREND_SPAN_MS) {
                slopePerHour(post.map { it.atMs.toDouble() }, post.map { it.memKb / 1024.0 })
            } else null
            var dischargeMs = 0L
            var drop = 0
            for (i in 1 until samples.size) {
                val a = samples[i - 1]; val b = samples[i]
                if (a.charging || b.charging || a.batteryPct < 0 || b.batteryPct < 0) continue
                dischargeMs += b.atMs - a.atMs
                drop += max(0, a.batteryPct - b.batteryPct)
            }
            val drain = if (dischargeMs >= MIN_DISCHARGE_MS) drop * 3_600_000.0 / dischargeMs else null
            val threads = samples.map { it.threads }.filter { it >= 0 }
            val fds = samples.map { it.fds }.filter { it >= 0 }
            val batt = samples.map { it.batteryPct }.filter { it >= 0 }
            return LongRunReport(
                startedAtWall = startedAtWall,
                durationMs = durationMs,
                samples = samples.size,
                memStartMb = mem.first(),
                memMaxMb = mem.max(),
                memEndMb = mem.last(),
                memSlopeMbPerH = slope,
                heapMaxMb = (samples.maxOf { it.heapKb } / 1024).toInt(),
                nativeMaxMb = (samples.maxOf { it.nativeKb } / 1024).toInt(),
                threadsStart = threads.firstOrNull() ?: -1,
                threadsMax = threads.maxOrNull() ?: -1,
                fdsStart = fds.firstOrNull() ?: -1,
                fdsMax = fds.maxOrNull() ?: -1,
                batteryStart = batt.firstOrNull() ?: -1,
                batteryEnd = batt.lastOrNull() ?: -1,
                dischargeMs = dischargeMs,
                drainPctPerH = drain,
                maxTempDeciC = samples.mapNotNull { it.tempDeciC }.maxOrNull(),
                overheatPauses = overheatPauses,
                lowBatteryStop = lowBatteryStop,
            )
        }

        /** 最小二乘斜率，x 为毫秒，返回"每小时"变化量。 */
        internal fun slopePerHour(xs: List<Double>, ys: List<Double>): Double {
            val n = xs.size
            val mx = xs.average(); val my = ys.average()
            var num = 0.0; var den = 0.0
            for (i in 0 until n) { val dx = xs[i] - mx; num += dx * (ys[i] - my); den += dx * dx }
            return if (den == 0.0) 0.0 else num / den * 3_600_000.0
        }

        internal fun fmt1(v: Double) = String.format(Locale.US, "%.1f", v)
    }
}

/** 长稳报告的持久化编码：一行一份，字段以 `|` 分隔；解析失败的行丢弃。 */
object LongRunCodec {
    private const val V = "r1"
    const val KEEP = 20

    fun encode(r: LongRunReport): String = listOf(
        V, r.startedAtWall, r.durationMs, r.samples, r.memStartMb, r.memMaxMb, r.memEndMb,
        r.memSlopeMbPerH?.let(LongRunReport::fmt1) ?: "", r.heapMaxMb, r.nativeMaxMb,
        r.threadsStart, r.threadsMax, r.fdsStart, r.fdsMax, r.batteryStart, r.batteryEnd,
        r.dischargeMs, r.drainPctPerH?.let(LongRunReport::fmt1) ?: "", r.maxTempDeciC ?: "", r.overheatPauses,
        if (r.lowBatteryStop) 1 else 0,
    ).joinToString("|")

    fun decode(line: String): LongRunReport? = runCatching {
        val f = line.split('|')
        if (f.size != 21 || f[0] != V) return null
        LongRunReport(
            startedAtWall = f[1].toLong(), durationMs = f[2].toLong(), samples = f[3].toInt(),
            memStartMb = f[4].toInt(), memMaxMb = f[5].toInt(), memEndMb = f[6].toInt(),
            memSlopeMbPerH = f[7].takeIf { it.isNotEmpty() }?.toDouble(),
            heapMaxMb = f[8].toInt(), nativeMaxMb = f[9].toInt(),
            threadsStart = f[10].toInt(), threadsMax = f[11].toInt(), fdsStart = f[12].toInt(), fdsMax = f[13].toInt(),
            batteryStart = f[14].toInt(), batteryEnd = f[15].toInt(), dischargeMs = f[16].toLong(),
            drainPctPerH = f[17].takeIf { it.isNotEmpty() }?.toDouble(),
            maxTempDeciC = f[18].takeIf { it.isNotEmpty() }?.toInt(),
            overheatPauses = f[19].toInt(), lowBatteryStop = f[20] == "1",
        )
    }.getOrNull()

    /** 新报告放最前，最多保留 [KEEP] 份。 */
    fun prepend(existing: String?, r: LongRunReport): String =
        (listOf(encode(r)) + existing.orEmpty().lineSequence().filter { decode(it) != null }).take(KEEP).joinToString("\n")

    fun decodeAll(text: String?): List<LongRunReport> = text.orEmpty().lineSequence().mapNotNull(::decode).toList()
}

/**
 * 运行中采样缓冲：最多保留 [MAX] 个样本（30 秒一次 = 12 小时），超出时两两合并（隔一个丢一个），
 * 趋势计算不受影响、内存有上限。
 */
class SampleBuffer {
    private val list = ArrayList<DeviceSample>()

    @Synchronized
    fun add(s: DeviceSample) {
        list += s
        if (list.size > MAX) {
            val kept = list.filterIndexed { i, _ -> i % 2 == 0 || i == list.lastIndex }
            list.clear(); list.addAll(kept)
        }
    }

    @Synchronized
    fun all(): List<DeviceSample> = list.toList()

    companion object { const val MAX = 1440 }
}
