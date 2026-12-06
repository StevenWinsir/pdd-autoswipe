package com.pddhelper.autoswipe.vision

import android.accessibilityservice.AccessibilityService
import android.os.Build

/**
 * 一次运行的视觉通道（第 12 轮）：按无障碍服务实例创建截图来源（服务重连后换新实例），整次运行共用一个频率控制与统计。
 * Android 8～10 上永远是 [VisionSource.NONE]（相关选择器视为不命中）。运行结束调用 [close]：回收位图、释放 OCR 模型。
 */
class RunVision(private val log: (String) -> Unit = {}) {
    val stats = VisionStats()
    private val throttle = VisionThrottle()
    private var service: AccessibilityService? = null
    private var source: VisionSource = VisionSource.NONE

    @Synchronized
    fun sourceFor(svc: AccessibilityService): VisionSource {
        if (!VisionSupport.sdkSupported) return VisionSource.NONE
        if (service !== svc) {
            (source as? ScreenshotVisionSource)?.close()
            service = svc
            source = ScreenshotVisionSource(svc, throttle, stats, log)
        }
        return source
    }

    @Synchronized
    fun close() {
        (source as? ScreenshotVisionSource)?.close()
        source = VisionSource.NONE
        service = null
    }
}

/** 视觉能力是否可用、为什么不可用（主界面/规则管理页的提示，第 12 轮任务 5"Android 8～10 降级提示"）。 */
object VisionSupport {
    val sdkSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /** 一句话状态；null = 可用（或还没用过，没有发现问题）。 */
    fun problem(): String? = when {
        !sdkSupported -> "本机 Android ${Build.VERSION.RELEASE}：视觉兜底（截图 + OCR）需要 Android 11 及以上，规则里的 ocr: 选择器一律视为不命中"
        !MlKitOcr.available -> "离线 OCR 不可用（${MlKitOcr.failure}）"
        else -> Screenshots.lastError?.let { "截图失败：$it" }
    }
}
