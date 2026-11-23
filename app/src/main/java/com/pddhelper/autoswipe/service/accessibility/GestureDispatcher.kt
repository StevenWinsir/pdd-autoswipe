package com.pddhelper.autoswipe.service.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import com.pddhelper.autoswipe.engine.gesture.GestureResult
import com.pddhelper.autoswipe.engine.gesture.GestureStats
import com.pddhelper.autoswipe.engine.gesture.StrokeSegment
import com.pddhelper.autoswipe.engine.gesture.SwipePlan
import com.pddhelper.autoswipe.state.AutoPauseReason
import com.pddhelper.autoswipe.state.RunEvent
import com.pddhelper.autoswipe.state.RunStateHub
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * 手势分发（2.1）：
 * - 任何时刻只允许一个手势在执行；上一个回调返回前再次调用直接返回 [GestureResult.BUSY]。
 * - 一次滑动由 3～5 段"续接描边"组成。系统要求续接描边放在后续的手势里，
 *   所以这里在上一段 onCompleted 回调里再分发下一段（finger 不抬起）。
 * - 分发一旦开始就不可被协程取消（NonCancellable），避免描边停在"手指按下"状态。
 * - 被取消：计入统计，并向状态机发 AutoPause(GESTURE_CANCELLED)（仅在"运行中"时被状态机接受）。
 */
class GestureDispatcher(private val service: AccessibilityService) {
    private val busy = AtomicBoolean(false)

    val isBusy: Boolean get() = busy.get()

    /** 最近一次手势结束的 elapsedRealtime；用于过滤自己手势引起的触摸/滚动事件（第 4 轮）。 */
    @Volatile
    var lastFinishedAtMs: Long? = null
        private set

    /** 最近一次被系统拒绝（dispatchGesture 返回 false 或抛异常）的原因，用于诊断。 */
    @Volatile
    var lastRejectDetail: String? = null
        private set

    /** @param singleStroke true = 整条路径作为一个描边一次性分发（部分系统拒绝"续接描边"时的退路；变速会退化为匀速）。 */
    suspend fun dispatch(plan: SwipePlan, singleStroke: Boolean = false): GestureResult {
        if (!busy.compareAndSet(false, true)) {
            return GestureResult.BUSY.also(GestureStats::record)
        }
        val result = try {
            withContext(NonCancellable) { if (singleStroke) runSingle(plan) else runChain(plan) }
        } finally {
            lastFinishedAtMs = android.os.SystemClock.elapsedRealtime()
            busy.set(false)
        }
        GestureStats.record(result)
        if (result == GestureResult.CANCELLED) {
            RunStateHub.dispatch(RunEvent.AutoPause(AutoPauseReason.GESTURE_CANCELLED))
        }
        return result
    }

    private suspend fun runSingle(plan: SwipePlan): GestureResult {
        val pts = plan.allPoints
        val path = Path().apply {
            moveTo(pts.first().x, pts.first().y)
            for (p in pts.drop(1)) lineTo(p.x, p.y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, plan.totalDurationMs.toLong())
        return dispatchOne(GestureDescription.Builder().addStroke(stroke).build())
    }

    private suspend fun runChain(plan: SwipePlan): GestureResult {
        var previous: GestureDescription.StrokeDescription? = null
        val last = plan.segments.lastIndex
        for ((i, seg) in plan.segments.withIndex()) {
            val path = seg.toPath()
            val willContinue = i != last
            val stroke = try {
                previous?.continueStroke(path, 0, seg.durationMs.toLong(), willContinue)
                    ?: GestureDescription.StrokeDescription(path, 0, seg.durationMs.toLong(), willContinue)
            } catch (e: RuntimeException) {
                lastRejectDetail = "构造第 ${i + 1} 段描边失败 ${e.javaClass.simpleName}: ${e.message}"
                return if (i > 0) GestureResult.CANCELLED else GestureResult.REJECTED
            }
            previous = stroke
            val r = dispatchOne(GestureDescription.Builder().addStroke(stroke).build())
            if (r == GestureResult.REJECTED && i > 0) {
                // 手势已经开始（手指按下并走过前几段）才被拒绝：不能当作"没发出去"去重试，否则会连滑两个视频。
                lastRejectDetail = "第 ${i + 1}/${last + 1} 段被拒绝：$lastRejectDetail"
                return GestureResult.CANCELLED
            }
            if (r != GestureResult.COMPLETED) return r
        }
        return GestureResult.COMPLETED
    }

    private suspend fun dispatchOne(desc: GestureDescription): GestureResult =
        suspendCancellableCoroutine { cont ->
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(GestureResult.COMPLETED)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(GestureResult.CANCELLED)
                }
            }
            var detail: String? = null
            val accepted = try {
                service.dispatchGesture(desc, callback, null).also { if (!it) detail = "dispatchGesture 返回 false" }
            } catch (e: RuntimeException) {
                detail = "${e.javaClass.simpleName}: ${e.message}"
                false
            }
            if (!accepted && cont.isActive) {
                lastRejectDetail = detail
                cont.resume(GestureResult.REJECTED)
            }
        }

    private fun StrokeSegment.toPath(): Path = Path().apply {
        moveTo(points.first().x, points.first().y)
        for (p in points.drop(1)) lineTo(p.x, p.y)
    }
}
