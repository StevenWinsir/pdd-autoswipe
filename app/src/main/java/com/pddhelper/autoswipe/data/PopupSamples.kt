package com.pddhelper.autoswipe.data

import android.content.Context
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotJson
import com.pddhelper.autoswipe.automation.popup.PopupSampleSink
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/**
 * 未知弹窗采样（第 8 轮任务 5，交接书 2.6 / 2.9）：引擎遇到认不出的弹窗时，把当时的快照（含页面文字）
 * 存进**应用私有目录** `files/samples/`，最多保留 [MAX_FILES] 份；只有用户在统计页主动导出时才会写到"下载"目录。
 * 文件格式与测试夹具相同（[SnapshotJson]），导出后放进 `src/test/resources/fixtures/` 即可用于补全局弹窗库。
 */
object PopupSamples {
    const val MAX_FILES = 30
    private const val DIR = "samples"
    private const val PREFIX = "unknown_popup-"
    private val TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "PopupSamples").apply { isDaemon = true } }

    private fun dir(context: Context) = File(context.applicationContext.filesDir, DIR)

    /** 引擎用的写入口：编码在调用线程（快照节点已采集），写盘在后台线程。 */
    fun sink(context: Context): PopupSampleSink = PopupSampleSink { snapshot: ScreenSnapshot, rule ->
        val text = runCatching { SnapshotJson.encode(snapshot, rule.defaults.capture) }.getOrNull() ?: return@PopupSampleSink
        val name = "$PREFIX${rule.id}-${TIME.format(LocalDateTime.now())}.json"
        val d = dir(context)
        executor.execute {
            runCatching {
                d.mkdirs()
                File(d, name).writeText(text, Charsets.UTF_8)
                d.listFiles()?.filter { it.name.startsWith(PREFIX) }?.sortedBy { it.name }?.dropLast(MAX_FILES)?.forEach { it.delete() }
            }
        }
    }

    fun list(context: Context): List<File> =
        dir(context).listFiles()?.filter { it.name.startsWith(PREFIX) && it.name.endsWith(".json") }?.sortedBy { it.name }.orEmpty()

    fun count(context: Context): Int = list(context).size

    fun clear(context: Context) { list(context).forEach { it.delete() } }

    /** 把全部采样逐个导出到"下载"目录（同名 .json）。在后台线程调用。 */
    fun exportAll(context: Context): LogExporter.Result {
        val files = list(context)
        if (files.isEmpty()) return LogExporter.Result(false, "没有未知弹窗采样。")
        var ok = 0
        var last: String? = null
        for (f in files) {
            val r = LogExporter.exportFile(context, f.name, "application/json", f.readText(Charsets.UTF_8))
            if (r.ok) ok++ else last = r.message
        }
        return if (ok == files.size) LogExporter.Result(true, "已导出 $ok 份采样到“下载”目录（文件含页面文字，注意不要外传）")
        else LogExporter.Result(ok > 0, "导出 $ok/${files.size} 份；失败：$last")
    }
}
