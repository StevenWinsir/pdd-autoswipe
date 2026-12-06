package com.pddhelper.autoswipe.vision

import android.graphics.Bitmap
import android.os.SystemClock
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.util.concurrent.TimeUnit

/**
 * 离线中文 OCR（第 12 轮，交接书 2.12）：ML Kit 文字识别的**内置模型版本**（`text-recognition-chinese`），
 * 模型随 APK 打包，离线运行，不需要网络权限，也不依赖 Google Play 服务。
 *
 * - 识别器按需创建、进程内复用；[release] 释放（运行结束时调用，模型占用的原生内存随之释放）；
 * - 只能在后台线程调用（内部阻塞等待结果，超时 [TIMEOUT_MS]）；
 * - 本机 ABI 没有对应的原生库（只打包了 arm64-v8a / armeabi-v7a）或初始化失败时，[available] 为 false，
 *   原因在 [failure]，视觉能力整体视为不可用，其余功能不受影响。
 */
object MlKitOcr {
    const val TIMEOUT_MS = 6_000L

    @Volatile
    private var client: TextRecognizer? = null

    /** 最近一次失败的原因（只含异常类型与说明，不含识别内容）。 */
    @Volatile
    var failure: String? = null
        private set

    val available: Boolean get() = failure == null || client != null

    @Synchronized
    private fun client(): TextRecognizer? {
        client?.let { return it }
        return try {
            TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()).also { client = it; failure = null }
        } catch (t: Throwable) {
            // UnsatisfiedLinkError（ABI 不支持）、初始化异常等：不崩溃，视觉能力不可用
            failure = "${t.javaClass.simpleName}: ${t.message}"
            null
        }
    }

    /** 识别整张截图。坐标即截图像素（= 屏幕像素）。失败为 null。 */
    fun recognize(bitmap: Bitmap): OcrResult? {
        val c = client() ?: return null
        val t0 = SystemClock.elapsedRealtime()
        return try {
            val text = Tasks.await(c.process(InputImage.fromBitmap(bitmap, 0)), TIMEOUT_MS, TimeUnit.MILLISECONDS)
            val lines = ArrayList<OcrLine>()
            for (block in text.textBlocks) for (line in block.lines) {
                val b = line.boundingBox ?: continue
                lines += OcrLine(
                    text = line.text,
                    left = b.left, top = b.top, right = b.right, bottom = b.bottom,
                    elements = line.elements.mapNotNull { e ->
                        val eb = e.boundingBox ?: return@mapNotNull null
                        OcrLine(e.text, eb.left, eb.top, eb.right, eb.bottom)
                    },
                )
            }
            OcrResult(lines, SystemClock.elapsedRealtime() - t0)
        } catch (t: Throwable) {
            failure = "${t.javaClass.simpleName}: ${t.message}"
            null
        }
    }

    @Synchronized
    fun release() {
        try { client?.close() } catch (_: Throwable) { }
        client = null
    }
}
