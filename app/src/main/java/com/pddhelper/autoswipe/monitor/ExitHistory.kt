package com.pddhelper.autoswipe.monitor

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.pddhelper.autoswipe.data.DebugLog

/**
 * 第 13 轮：进程为什么退出（"被系统杀后有通知"要能说清是谁杀的）。
 *
 * - Android 11+：启动时读系统记录的历史退出原因（[ActivityManager.getHistoricalProcessExitReasons]），
 *   只处理上次看过之后的新记录：写调试日志、保存最近 [KEEP] 条供统计页显示、给断线提醒补一句原因。
 * - 所有版本：[CrashRecorder] 记录本应用自己的未捕获异常（异常类型 + 本应用的调用栈，不含页面内容）。
 */
data class ExitRecord(
    val atMs: Long,
    val reason: Int,
    val importance: Int,
    val pssKb: Long,
    val rssKb: Long,
    /** 系统给出的简短说明（如 "lmk"），截断到 60 字。 */
    val description: String,
) {
    val label: String get() = ExitReasons.label(reason)
    val abnormal: Boolean get() = ExitReasons.abnormal(reason)

    /** 进程退出时是否在前台（前台服务也算）：后台被杀与前台运行中被杀的处理建议不同。 */
    val wasForeground: Boolean get() = importance in 1..ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE

    fun encode(): String = listOf(atMs, reason, importance, pssKb, rssKb, description.replace('|', ' ').replace('\n', ' ')).joinToString("|")

    companion object {
        fun decode(line: String): ExitRecord? = runCatching {
            val f = line.split('|', limit = 6)
            ExitRecord(f[0].toLong(), f[1].toInt(), f[2].toInt(), f[3].toLong(), f[4].toLong(), f.getOrElse(5) { "" })
        }.getOrNull()
    }
}

object ExitReasons {
    /** 与 [ApplicationExitInfo] 的 REASON_* 取值一致（编译期常量，JVM 单测可用）。 */
    fun label(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "应用自行退出"
        ApplicationExitInfo.REASON_SIGNALED -> "被系统信号终止（常见于厂商省电清理）"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "系统内存不足被回收"
        ApplicationExitInfo.REASON_CRASH -> "应用崩溃"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生库崩溃（如 OCR）"
        ApplicationExitInfo.REASON_ANR -> "应用无响应（ANR）"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "初始化失败"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "权限变更"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "资源占用过高被系统终止"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "用户强行停止/清除"
        ApplicationExitInfo.REASON_USER_STOPPED -> "用户停止"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "依赖的进程退出"
        ApplicationExitInfo.REASON_OTHER -> "被系统终止（其他原因）"
        ApplicationExitInfo.REASON_FREEZER -> "被系统冻结后终止"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "应用状态变更"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "应用已更新"
        else -> "原因未知"
    }

    /** 不是用户/升级/自己退出的：值得提醒与记录。 */
    fun abnormal(reason: Int): Boolean = reason !in setOf(
        ApplicationExitInfo.REASON_EXIT_SELF,
        ApplicationExitInfo.REASON_USER_REQUESTED,
        ApplicationExitInfo.REASON_USER_STOPPED,
        ApplicationExitInfo.REASON_PACKAGE_UPDATED,
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
        ApplicationExitInfo.REASON_PERMISSION_CHANGE,
    )

    /** 给用户的处理建议（统计页 / 提醒通知）。 */
    fun advice(r: ExitRecord): String? = when (r.reason) {
        ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_OTHER, ApplicationExitInfo.REASON_FREEZER,
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "按“后台保活引导”把本应用设为无限制/允许自启动"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "运行时少开其他大型应用；如经常出现请把调试日志发给开发者"
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR ->
            "请打开调试日志后复现，并导出日志"
        else -> null
    }
}

/** 纯逻辑：从系统返回的记录里挑出"上次看过之后"的新记录（按时间从新到旧）。 */
object ExitHistoryLogic {
    fun newSince(records: List<ExitRecord>, lastSeenMs: Long): List<ExitRecord> =
        records.filter { it.atMs > lastSeenMs }.sortedByDescending { it.atMs }

    fun merge(stored: List<ExitRecord>, fresh: List<ExitRecord>, keep: Int): List<ExitRecord> =
        (fresh + stored).distinctBy { it.atMs to it.reason }.sortedByDescending { it.atMs }.take(keep)
}

object ExitHistory {
    private const val PREFS = "exit_history"
    private const val K_LAST_SEEN = "last_seen"
    private const val K_RECORDS = "records"
    const val KEEP = 10

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 进程启动时调用一次（Application.onCreate）。 */
    fun check(c: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val am = c.getSystemService(ActivityManager::class.java) ?: return
        val infos = runCatching { am.getHistoricalProcessExitReasons(c.packageName, 0, 5) }.getOrNull() ?: return
        val p = prefs(c)
        val first = !p.contains(K_LAST_SEEN)
        val lastSeen = p.getLong(K_LAST_SEEN, 0L)
        val records = infos.map {
            ExitRecord(it.timestamp, it.reason, it.importance, it.pss, it.rss, (it.description ?: "").take(60))
        }
        val fresh = ExitHistoryLogic.newSince(records, lastSeen)
        val newest = records.maxOfOrNull { it.atMs } ?: lastSeen
        // 第一次（刚升级到本版本）只记下时间点，不把很久以前的退出当成"刚发生"
        if (first) { p.edit().putLong(K_LAST_SEEN, newest).apply(); return }
        if (fresh.isEmpty()) return
        for (r in fresh) {
            DebugLog.write("exit reason=${r.label}(${r.reason}) fg=${r.wasForeground} pssMb=${r.pssKb / 1024} rssMb=${r.rssKb / 1024} desc=${r.description}")
        }
        val merged = ExitHistoryLogic.merge(stored(c), fresh.filter { it.abnormal }, KEEP)
        p.edit().putLong(K_LAST_SEEN, newest).putString(K_RECORDS, merged.joinToString("\n") { it.encode() }).apply()
    }

    /** 最近的异常退出（新 → 旧）。 */
    fun stored(c: Context): List<ExitRecord> =
        prefs(c).getString(K_RECORDS, null).orEmpty().lineSequence().mapNotNull(ExitRecord::decode).toList()

    /** [sinceMs] 之后最近一次异常退出的说明（给断线提醒用）。 */
    fun latestAbnormalSince(c: Context, sinceMs: Long): ExitRecord? = stored(c).firstOrNull { it.atMs >= sinceMs && it.abnormal }

    fun clear(c: Context) { prefs(c).edit().remove(K_RECORDS).apply() }
}

/**
 * 本应用自己的未捕获异常：同步写入（进程马上就要退出）最近一次崩溃的摘要，再交还给系统默认处理（照常崩溃）。
 * 摘要 = 时间、线程名、异常类型链、本应用代码的前 12 帧；异常消息截断到 120 字（不会包含页面文字：引擎不把页面文字放进异常）。
 */
object CrashRecorder {
    private const val PREFS = "crash_last"
    private const val K_AT = "at"
    private const val K_TEXT = "text"

    fun install(c: Context) {
        val app = c.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val summary = summarize(t.name, e)
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(K_AT, System.currentTimeMillis()).putString(K_TEXT, summary).commit()
                DebugLog.writeSync("CRASH $summary")
            }
            prev?.uncaughtException(t, e)
        }
    }

    fun last(c: Context): Pair<Long, String>? {
        val p = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = p.getLong(K_AT, 0L)
        return if (at > 0) at to p.getString(K_TEXT, "").orEmpty() else null
    }

    fun clear(c: Context) { c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply() }

    /** 纯函数，单测覆盖。 */
    fun summarize(thread: String, e: Throwable): String = buildString {
        append("thread=").append(thread)
        var cur: Throwable? = e
        var depth = 0
        while (cur != null && depth < 4) {
            append(if (depth == 0) " " else " <- ").append(cur.javaClass.name)
            cur.message?.let { append(": ").append(it.replace('\n', ' ').take(120)) }
            cur = cur.cause?.takeIf { it !== cur }
            depth++
        }
        val frames = e.stackTrace.filter { it.className.startsWith("com.pddhelper") }.ifEmpty { e.stackTrace.toList() }.take(12)
        for (f in frames) append("\n  at ").append(f.className).append('.').append(f.methodName).append(':').append(f.lineNumber)
    }
}
