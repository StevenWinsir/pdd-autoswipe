package com.pddhelper.autoswipe.data

import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime

/** 定时停止（R-14）：运行 X 分钟，或到某个时间点。与方案里的"总运行上限"相互独立，先到者生效。 */
sealed interface StopSchedule {
    data object Off : StopSchedule
    data class AfterMinutes(val minutes: Int) : StopSchedule
    /** 当天该时刻；若已过则指次日同一时刻。 */
    data class AtTime(val hour: Int, val minute: Int) : StopSchedule

    companion object {
        const val MAX_MINUTES = 24 * 60

        fun validate(s: StopSchedule): String? = when (s) {
            Off -> null
            is AfterMinutes -> if (s.minutes !in 1..MAX_MINUTES) "定时分钟数需在 1～$MAX_MINUTES 之间" else null
            is AtTime -> if (s.hour !in 0..23 || s.minute !in 0..59) "停止时间不合法" else null
        }

        /** 从开始时刻起多少毫秒后停止；Off 或非法返回 null。纯函数，便于测试。 */
        fun delayMs(s: StopSchedule, now: LocalDateTime): Long? {
            if (validate(s) != null) return null
            return when (s) {
                Off -> null
                is AfterMinutes -> s.minutes * 60_000L
                is AtTime -> {
                    var target = now.toLocalDate().atTime(LocalTime.of(s.hour, s.minute))
                    if (!target.isAfter(now)) target = target.plusDays(1)
                    Duration.between(now, target).toMillis()
                }
            }
        }

        fun describe(s: StopSchedule): String = when (s) {
            Off -> "不定时"
            is AfterMinutes -> "运行 ${s.minutes} 分钟后停止"
            is AtTime -> "到 %02d:%02d 停止".format(s.hour, s.minute)
        }

        fun encode(s: StopSchedule): String = when (s) {
            Off -> "off"
            is AfterMinutes -> "after:${s.minutes}"
            is AtTime -> "at:${s.hour}:${s.minute}"
        }

        fun decode(text: String?): StopSchedule {
            val p = text?.split(":") ?: return Off
            val r = when (p.firstOrNull()) {
                "after" -> p.getOrNull(1)?.toIntOrNull()?.let { AfterMinutes(it) }
                "at" -> {
                    val h = p.getOrNull(1)?.toIntOrNull()
                    val m = p.getOrNull(2)?.toIntOrNull()
                    if (h != null && m != null) AtTime(h, m) else null
                }
                else -> null
            }
            return if (r != null && validate(r) == null) r else Off
        }
    }
}

/** 应用级设置（不属于某个方案）。 */
data class AppSettings(
    val overlayEnabled: Boolean = true,
    /** 运行时隐藏悬浮球，只保留通知栏控制（2.5）。 */
    val hideOverlayWhenRunning: Boolean = false,
    val overlaySide: OverlaySide = OverlaySide.RIGHT,
    /** 悬浮球顶边位置，占屏高比例；默认靠上（边缘中上部，2.5）。 */
    val overlayYFraction: Float = 0.3f,
    val stopSchedule: StopSchedule = StopSchedule.Off,
    /** 已确认的使用说明/风险提示版本；0 = 从未确认（第 6 轮）。 */
    val acceptedDisclaimerVersion: Int = 0,
    /** 调试日志开关（第 6 轮），默认关闭。 */
    val debugLogEnabled: Boolean = false,
    /** 宽松模式：识别不出页面类型（“当前不是视频页”）时也继续滑；明确识别为支付/弹窗/搜索/商品/直播页时仍暂停。默认关闭。 */
    val ignorePageType: Boolean = false,
    /** 自定义上滑间隔（覆盖当前方案的停留最短/最长）。 */
    val dwellOverride: DwellOverride = DwellOverride(),
    /** 页面校准（视频页识别）：学到的本机规则与历史样本。 */
    val learnedRule: com.pddhelper.autoswipe.guard.LearnedRule? = null,
    val calibPositives: List<com.pddhelper.autoswipe.guard.PageFeatures> = emptyList(),
    val calibNegatives: List<com.pddhelper.autoswipe.guard.PageFeatures> = emptyList(),
    /** 第 9 轮：已启用的"会点击"的规则 id（默认全部停用；停用时该 App 仍按 v1.1 上滑）。 */
    val enabledRules: Set<String> = emptySet(),
    /** 第 13 轮：设备保护（低电量自动停止、过热自动暂停）。 */
    val deviceGuard: com.pddhelper.autoswipe.monitor.DeviceGuardConfig = com.pddhelper.autoswipe.monitor.DeviceGuardConfig(),
)

enum class OverlaySide { LEFT, RIGHT }
