package com.pddhelper.autoswipe.vision

import com.pddhelper.autoswipe.automation.popup.Bounds

/**
 * 视觉兜底（第 12 轮，交接书 2.12）的纯数据模型。坐标一律是**屏幕像素**（与节点边界同一坐标系，原点左上角）。
 * OCR 文字与节点文字一样只在内存中用于匹配；只有用户主动"采样"时才会写进采样文件。
 */

/**
 * 一行 OCR 结果。[elements] 是这一行里的词/字块（ML Kit 的 Element），用来把"包含匹配"的点击位置收窄到命中的那几个字上；
 * 没有时按字符宽度比例估算。
 */
data class OcrLine(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val elements: List<OcrLine> = emptyList(),
) {
    val bounds: Bounds get() = Bounds(left, top, right, bottom)
    val centerX: Double get() = (left + right) / 2.0
    val centerY: Double get() = (top + bottom) / 2.0
}

/** 一次 OCR 的结果与耗时。 */
data class OcrResult(val lines: List<OcrLine>, val ms: Long = 0) {
    companion object {
        val EMPTY = OcrResult(emptyList())
    }
}

/**
 * 缩小后的灰度图（模板比对用，0～255）。[scale] = 屏幕像素 / 图像像素（如屏宽 1080、图宽 360 → 3.0）。
 */
class GrayImage(val width: Int, val height: Int, val pixels: IntArray, val scale: Double = 1.0) {
    init {
        require(width > 0 && height > 0 && pixels.size == width * height) { "灰度图尺寸不符：${width}x$height / ${pixels.size}" }
    }

    operator fun get(x: Int, y: Int): Int = pixels[y * width + x]
}

/**
 * 一帧截图：[gray] 在截图时就算好（便宜），OCR 按需执行（只有用到 `ocr:` 选择器或安全闸门要核对时才跑），并在本帧内缓存。
 */
class VisionFrame(
    val screenWidth: Int,
    val screenHeight: Int,
    val capturedAtMs: Long = 0,
    val gray: GrayImage? = null,
    /** "×"模板比对做完时回调（命中与否），计入运行统计。 */
    private val onTemplate: (Boolean) -> Unit = {},
    private val recognizer: () -> OcrResult? = { null },
) {
    /** 记一次模板比对结果（统计用）。 */
    fun reportTemplate(hit: Boolean) = onTemplate(hit)

    @Volatile
    private var ocrDone = false

    @Volatile
    private var ocrResult: OcrResult? = null

    /** OCR 结果；OCR 不可用或失败为 null。首次调用时执行，之后返回缓存。 */
    @Synchronized
    fun ocr(): OcrResult? {
        if (!ocrDone) {
            ocrResult = recognizer()
            ocrDone = true
        }
        return ocrResult
    }

    /** OCR 是否已经执行过（安全闸门、采样只用已有结果时判断）。 */
    val ocrLoaded: Boolean get() = ocrDone

    companion object {
        /** 测试/夹具用：OCR 结果已知的帧。 */
        fun of(screenWidth: Int, screenHeight: Int, lines: List<OcrLine>?, gray: GrayImage? = null): VisionFrame =
            VisionFrame(screenWidth, screenHeight, 0, gray) { lines?.let { OcrResult(it) } }
    }
}

/**
 * 截图来源（Android 实现：`vision/ScreenshotVisionSource`，API 30+ 的 `AccessibilityService.takeScreenshot`）。
 * 在后台线程调用；可能阻塞到截图完成（有超时）。取不到（系统版本不够、频率限制、失败）返回 null。
 * [reason] 只用于调试日志（如 `ocr` / `closeIcon`）。
 */
fun interface VisionSource {
    fun capture(reason: String): VisionFrame?

    companion object {
        val NONE = VisionSource { null }
    }
}

/**
 * 截图频率控制（纯逻辑）：两次截图至少间隔 [minIntervalMs]（系统本身对 `takeScreenshot` 有最小间隔，约 333 ms，
 * 这里取得更保守）；连续失败 [failLimit] 次后冷却 [cooldownMs]，避免权限缺失时每轮都去试。
 */
class VisionThrottle(
    private val minIntervalMs: Long = 1_000,
    private val failLimit: Int = 3,
    private val cooldownMs: Long = 60_000,
) {
    private var lastShotMs = Long.MIN_VALUE / 2
    private var fails = 0
    private var coolUntilMs = Long.MIN_VALUE / 2

    /** 现在要截图还需等多少毫秒；-1 = 处于失败冷却期，本次不截。 */
    @Synchronized
    fun waitMs(now: Long): Long {
        if (now < coolUntilMs) return -1
        return (lastShotMs + minIntervalMs - now).coerceAtLeast(0)
    }

    @Synchronized
    fun onShot(now: Long, ok: Boolean) {
        lastShotMs = now
        if (ok) { fails = 0; return }
        fails++
        if (fails >= failLimit) {
            coolUntilMs = now + cooldownMs
            fails = 0
        }
    }
}

/**
 * 视觉兜底的运行统计（纯逻辑）：截图次数/失败、OCR 次数与耗时、内存峰值。运行结束写一行调试日志，
 * 对应第 12 轮验收"单轮 OCR 耗时、内存峰值有记录"。只记数字，不记任何识别到的文字。
 */
class VisionStats {
    var shots = 0; private set
    var shotFails = 0; private set
    var shotMsTotal = 0L; private set
    var ocrRuns = 0; private set
    var ocrMsTotal = 0L; private set
    var ocrMsMax = 0L; private set
    var heapPeakKb = 0L; private set
    var templateRuns = 0; private set
    var templateHits = 0; private set

    @Synchronized
    fun shot(ok: Boolean, ms: Long) { if (ok) { shots++; shotMsTotal += ms } else shotFails++ }

    @Synchronized
    fun ocr(ms: Long, heapKb: Long) {
        ocrRuns++
        ocrMsTotal += ms
        if (ms > ocrMsMax) ocrMsMax = ms
        if (heapKb > heapPeakKb) heapPeakKb = heapKb
    }

    @Synchronized
    fun heap(kb: Long) { if (kb > heapPeakKb) heapPeakKb = kb }

    @Synchronized
    fun template(hit: Boolean) { templateRuns++; if (hit) templateHits++ }

    /** 调试日志一行；没用到视觉时为 null。 */
    @Synchronized
    fun summary(): String? {
        if (shots == 0 && shotFails == 0) return null
        val shotAvg = if (shots > 0) shotMsTotal / shots else 0
        val ocrAvg = if (ocrRuns > 0) ocrMsTotal / ocrRuns else 0
        return "VISION shots=$shots fails=$shotFails shotAvgMs=$shotAvg ocr=$ocrRuns ocrAvgMs=$ocrAvg ocrMaxMs=$ocrMsMax " +
            "template=$templateHits/$templateRuns heapPeakMb=${heapPeakKb / 1024}"
    }
}
