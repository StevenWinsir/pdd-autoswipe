package com.pddhelper.autoswipe.monitor

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import java.io.File

/**
 * 第 13 轮：读取本进程资源与电池状态（Android 实现）。每次调用都很便宜：
 * 电池用粘性广播（不注册接收器），线程/句柄数读 /proc/self，PSS 用 [Debug.getPss]（约 1～5 ms，30 秒一次）。
 */
class DeviceProbe(private val context: Context) {
    fun sample(atMs: Long): DeviceSample {
        val rt = Runtime.getRuntime()
        val battery = runCatching {
            context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
        // 只看是否接了电源（AC/USB/无线）：部分机型与模拟器拔掉电源后 EXTRA_STATUS 仍短暂报"充电中"，会让低电量保护失效
        val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val charging = plugged != 0
        val temp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE && it > -400 }
        return DeviceSample(
            atMs = atMs,
            heapKb = (rt.totalMemory() - rt.freeMemory()) / 1024,
            nativeKb = Debug.getNativeHeapAllocatedSize() / 1024,
            pssKb = runCatching { Debug.getPss() }.getOrDefault(-1L),
            threads = runCatching { File("/proc/self/task").list()?.size }.getOrNull() ?: -1,
            fds = runCatching { File("/proc/self/fd").list()?.size }.getOrNull() ?: -1,
            batteryPct = pct,
            charging = charging,
            tempDeciC = temp,
        )
    }
}

/** 长稳报告的保存（最近 [LongRunCodec.KEEP] 份，SharedPreferences）。 */
object LongRunStore {
    private const val PREFS = "longrun"
    private const val K = "reports"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun save(c: Context, r: LongRunReport) {
        val p = prefs(c)
        p.edit().putString(K, LongRunCodec.prepend(p.getString(K, null), r)).apply()
    }

    fun all(c: Context): List<LongRunReport> = LongRunCodec.decodeAll(prefs(c).getString(K, null))

    fun clear(c: Context) { prefs(c).edit().remove(K).apply() }
}

/** 采样与日志节奏。 */
object DeviceMonitor {
    const val SAMPLE_INTERVAL_MS = 30_000L
    /** 每 N 个样本写一行 HEALTH 日志（5 分钟）；第一个样本也写。 */
    const val LOG_EVERY = 10
}
