package com.pddhelper.autoswipe.data

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/** 日志文件命名、保留期与行格式：纯逻辑，可在 JVM 上测试。 */
object LogFiles {
    const val KEEP_DAYS = 7
    private const val PREFIX = "log-"
    private const val SUFFIX = ".txt"
    private val DATE = DateTimeFormatter.ISO_LOCAL_DATE
    private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    fun nameFor(date: LocalDate) = "$PREFIX${DATE.format(date)}$SUFFIX"

    fun dateOf(name: String): LocalDate? {
        if (!name.startsWith(PREFIX) || !name.endsWith(SUFFIX)) return null
        return runCatching { LocalDate.parse(name.removePrefix(PREFIX).removeSuffix(SUFFIX), DATE) }.getOrNull()
    }

    /** 只保留最近 [keepDays] 天（含今天）；返回应删除的文件名。无法解析日期的文件不动。 */
    fun expired(names: List<String>, today: LocalDate, keepDays: Int = KEEP_DAYS): List<String> {
        val oldest = today.minusDays((keepDays - 1).toLong())
        return names.filter { n -> dateOf(n)?.let { it.isBefore(oldest) } == true }
    }

    fun line(timeMs: Long, zone: ZoneId, message: String): String =
        "${TIME.format(Instant.ofEpochMilli(timeMs).atZone(zone))} $message"

    /** 导出时按日期先后拼接。 */
    fun inOrder(names: List<String>): List<String> =
        names.mapNotNull { n -> dateOf(n)?.let { it to n } }.sortedBy { it.first }.map { it.second }
}

/**
 * 调试日志（2.8）：开关控制；写入走单线程队列，不阻塞调度；按天分文件，只保留最近 7 天。
 * 内容只有参数、计数与状态，不含任何页面文字。关闭开关时 [write] 是一次布尔判断，几乎零开销。
 */
object DebugLog {
    @Volatile
    var enabled: Boolean = false

    private var dir: File? = null
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "DebugLog").apply { isDaemon = true } }

    @Synchronized
    fun init(context: Context) {
        if (dir != null) return
        dir = File(context.applicationContext.filesDir, "logs").apply { mkdirs() }
        purgeOld()
    }

    fun write(message: String) {
        if (!enabled) return
        val now = System.currentTimeMillis()
        executor.execute { append(now, message) }
    }

    /**
     * 第 13 轮：在调用线程上同步写一行（进程马上要因崩溃退出时用，异步队列来不及）。
     * 与 [write] 一样受开关控制。
     */
    fun writeSync(message: String) {
        if (!enabled) return
        append(System.currentTimeMillis(), message)
    }

    @Synchronized
    private fun append(now: Long, message: String) {
        val d = dir ?: return
        runCatching {
            val zone = ZoneId.systemDefault()
            val date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            File(d, LogFiles.nameFor(date)).appendText(LogFiles.line(now, zone, message) + "\n")
        }
    }

    /** 删除 7 天前的日志文件（启动时、每次开始运行时调用）。 */
    fun purgeOld(today: LocalDate = LocalDate.now()) {
        val d = dir ?: return
        executor.execute {
            runCatching {
                val names = d.list()?.toList().orEmpty()
                LogFiles.expired(names, today).forEach { File(d, it).delete() }
            }
        }
    }

    /** 读出全部日志（旧→新）。在后台线程调用。 */
    fun readAll(): String {
        val d = dir ?: return ""
        return runCatching {
            val names = LogFiles.inOrder(d.list()?.toList().orEmpty())
            names.joinToString("") { File(d, it).readText() }
        }.getOrDefault("")
    }

    fun clear() {
        val d = dir ?: return
        executor.execute { runCatching { d.listFiles()?.forEach { it.delete() } } }
    }

    fun sizeBytes(): Long = dir?.listFiles()?.sumOf { it.length() } ?: 0L
}
