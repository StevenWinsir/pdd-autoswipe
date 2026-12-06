package com.pddhelper.autoswipe.vision

import android.accessibilityservice.AccessibilityService
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.view.Display
import androidx.annotation.RequiresApi
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 截图通道（第 12 轮，交接书 2.12）：`AccessibilityService.takeScreenshot`（API 30 起，无障碍配置 `canTakeScreenshot`）。
 *
 * - **按需**：只有快照真的要用视觉（`ocr:` 选择器、`ocrFallback` 且节点树几乎没有文字、"×"模板兜底）时才会调用，
 *   同一快照至多一次（见 `ScreenSnapshot.visionFrame`），不每轮截图；
 * - **频率**：[VisionThrottle]（两次至少间隔 1 秒，需要等时最多等 [MAX_WAIT_MS]；连续失败 3 次冷却 1 分钟）；
 * - **内存**：同一时间最多持有一张全尺寸位图——OCR 做完立即回收；没做 OCR 的在下一次截图或 [close] 时回收。
 *   灰度小图（宽 [GRAY_WIDTH]）在截图时就算好，供模板比对；
 * - 截图只在内存里用于识别，不落盘（"采样附带截图"是用户主动操作，走 [Screenshots.take]）。
 *
 * 在后台线程调用（阻塞等待截图回调，超时 [SHOT_TIMEOUT_MS]）。
 */
@RequiresApi(Build.VERSION_CODES.R)
class ScreenshotVisionSource(
    private val service: AccessibilityService,
    private val throttle: VisionThrottle = VisionThrottle(),
    private val stats: VisionStats = VisionStats(),
    private val log: (String) -> Unit = {},
) : VisionSource, Closeable {

    private val lock = Any()
    private var live: Bitmap? = null

    override fun capture(reason: String): VisionFrame? {
        val wait = throttle.waitMs(SystemClock.elapsedRealtime())
        if (wait < 0) return null
        if (wait > MAX_WAIT_MS) { log("vision skip ($reason): throttled ${wait}ms"); return null }
        if (wait > 0) try { Thread.sleep(wait) } catch (_: InterruptedException) { return null }
        recycleLive()
        val t0 = SystemClock.elapsedRealtime()
        val shot = Screenshots.take(service)
        throttle.onShot(SystemClock.elapsedRealtime(), shot.bitmap != null)
        val ms = SystemClock.elapsedRealtime() - t0
        stats.shot(shot.bitmap != null, ms)
        val bmp = shot.bitmap ?: run {
            log("vision shot failed ($reason): ${shot.error}")
            return null
        }
        // 横竖屏与截图方向不一致时不用（坐标会错位）：不确定就不点
        val landscape = service.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if ((bmp.width > bmp.height) != landscape) {
            log("vision shot orientation mismatch ${bmp.width}x${bmp.height} landscape=$landscape")
            bmp.recycle()
            return null
        }
        val gray = toGray(bmp)
        synchronized(lock) { live = bmp }
        stats.heap(heapKb())
        log("vision shot ($reason) ${bmp.width}x${bmp.height} ${ms}ms")
        return VisionFrame(bmp.width, bmp.height, SystemClock.elapsedRealtime(), gray, stats::template) { ocr(bmp, reason) }
    }

    private fun ocr(bmp: Bitmap, reason: String): OcrResult? {
        synchronized(lock) { if (live !== bmp || bmp.isRecycled) return null }
        val r = MlKitOcr.recognize(bmp)
        val heap = heapKb()
        recycleLive()
        if (r == null) { log("vision ocr failed ($reason): ${MlKitOcr.failure}"); return null }
        stats.ocr(r.ms, heap)
        // 只记行数与耗时，不记识别到的文字（调试日志承诺不记录页面内容）
        log("vision ocr ($reason) lines=${r.lines.size} ${r.ms}ms heapMb=${heap / 1024}")
        return r
    }

    private fun recycleLive() {
        synchronized(lock) {
            live?.let { if (!it.isRecycled) it.recycle() }
            live = null
        }
    }

    override fun close() {
        recycleLive()
        MlKitOcr.release()
    }

    companion object {
        const val MAX_WAIT_MS = 1_200L
        const val SHOT_TIMEOUT_MS = 2_500L
        const val GRAY_WIDTH = 360

        /** 进程内存（Java 堆已用 + 原生堆已分配），KB。 */
        fun heapKb(): Long {
            val rt = Runtime.getRuntime()
            return (rt.totalMemory() - rt.freeMemory()) / 1024 + Debug.getNativeHeapAllocatedSize() / 1024
        }

        /** 缩到宽 [GRAY_WIDTH] 的灰度图（ITU-R BT.601 亮度）。 */
        fun toGray(bmp: Bitmap): GrayImage {
            val w = GRAY_WIDTH.coerceAtMost(bmp.width)
            val h = (bmp.height.toLong() * w / bmp.width).toInt().coerceAtLeast(1)
            val small = Bitmap.createScaledBitmap(bmp, w, h, true)
            val px = IntArray(w * h)
            small.getPixels(px, 0, w, 0, 0, w, h)
            if (small !== bmp) small.recycle()
            for (i in px.indices) {
                val c = px[i]
                px[i] = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
            }
            return GrayImage(w, h, px, bmp.width.toDouble() / w)
        }
    }
}

/** 一次截图（软件位图，ARGB_8888）；失败时 [bitmap] 为 null，[error] 为原因。 */
class Shot(val bitmap: Bitmap?, val error: String?)

/** `takeScreenshot` 的同步封装（API 30+，后台线程调用）。 */
object Screenshots {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "vision-shot").apply { isDaemon = true } }

    /** 最近一次失败的原因（主界面"视觉兜底"状态显示用）。 */
    @Volatile
    var lastError: String? = null
        private set

    @RequiresApi(Build.VERSION_CODES.R)
    fun take(service: AccessibilityService): Shot {
        val latch = CountDownLatch(1)
        var bitmap: Bitmap? = null
        var error: String? = null
        try {
            service.takeScreenshot(Display.DEFAULT_DISPLAY, executor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    try {
                        val buf = result.hardwareBuffer
                        val hw = Bitmap.wrapHardwareBuffer(buf, result.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB))
                        bitmap = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.recycle()
                        buf.close()
                        if (bitmap == null) error = "无法读取截图缓冲区"
                    } catch (t: Throwable) {
                        error = "读取截图失败：${t.javaClass.simpleName}"
                    } finally {
                        latch.countDown()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    error = describe(errorCode)
                    latch.countDown()
                }
            })
        } catch (t: Throwable) {
            error = "截图调用失败：${t.javaClass.simpleName}: ${t.message}"
            latch.countDown()
        }
        if (!latch.await(ScreenshotVisionSource.SHOT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) error = "截图超时"
        lastError = error
        return Shot(if (error == null) bitmap else null.also { bitmap?.recycle() }, error)
    }

    fun describe(code: Int): String = when (code) {
        AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
            "无障碍服务没有截图能力（升级到本版本后需关闭再重新开启一次本应用的无障碍服务）"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "截图太频繁（系统最小间隔限制）"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "显示屏无效"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> "系统截图内部错误"
        else -> "截图失败（错误码 $code）"
    }
}
