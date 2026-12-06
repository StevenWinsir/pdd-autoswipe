package com.pddhelper.autoswipe.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.pddhelper.autoswipe.automation.perception.CaptureLimits
import com.pddhelper.autoswipe.automation.perception.ScreenSnapshot
import com.pddhelper.autoswipe.automation.perception.SnapshotJson
import com.pddhelper.autoswipe.tools.SampleNaming
import java.io.File

/**
 * 场景采样（第 10 轮，交接书 2.9）：一键把当前页面的快照（含页面文字）存进**应用私有目录**
 * `files/scene_samples/<分组>/<场景>_<序号>.json`，格式与测试夹具完全相同（[SnapshotJson]）。
 * 在"采样管理"页里改名（= 改场景名/分组）、删除、批量导出；导出到"下载/pdd-autoswipe/fixtures/<分组>/"，
 * 目录结构与 `src/test/resources/fixtures/` 一致，整个拷进去即可当夹具。
 * 只有用户主动采样/导出时才落盘；导出时提示"文件中含页面文字，注意不要外传"。
 */
object SceneSamples {
    private const val DIR = "scene_samples"
    const val MAX_FILES = 200
    const val EXPORT_DIR = "pdd-autoswipe/fixtures"

    data class Sample(val group: String, val name: String, val file: File) {
        val scene: String get() = SampleNaming.sceneOf(name)
        val sizeKb: Long get() = (file.length() + 1023) / 1024
    }

    private fun root(context: Context) = File(context.applicationContext.filesDir, DIR)

    /** 保存一份采样，默认场景名 `scene`（之后在管理页改名）。在后台线程调用。 */
    fun save(context: Context, snapshot: ScreenSnapshot, group: String, scene: String = "scene", limits: CaptureLimits = CaptureLimits.DEFAULT): Sample {
        val text = SnapshotJson.encode(snapshot, limits)
        val d = File(root(context), SampleNaming.sanitize(group)).apply { mkdirs() }
        val name = SampleNaming.nextName(scene, d.list().orEmpty().toList())
        val f = File(d, name)
        f.writeText(text, Charsets.UTF_8)
        trim(context)
        return Sample(d.name, name, f)
    }

    fun list(context: Context): List<Sample> =
        root(context).listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.flatMap { d ->
            d.listFiles()?.filter { it.name.endsWith(".json") }?.sortedBy { it.name }?.map { Sample(d.name, it.name, it) }.orEmpty()
        }.orEmpty()

    /** 改名：新的分组 + 场景名，序号自动取下一个。@return 新的采样；目标与原来相同时原样返回。 */
    fun rename(context: Context, s: Sample, group: String, scene: String): Sample? {
        val g = SampleNaming.sanitize(group)
        val d = File(root(context), g).apply { mkdirs() }
        if (g == s.group && SampleNaming.sanitize(scene) == s.scene) return s
        val name = SampleNaming.nextName(scene, d.list().orEmpty().toList())
        val target = File(d, name)
        if (!s.file.renameTo(target)) return null
        s.file.parentFile?.takeIf { it.list().isNullOrEmpty() }?.delete()
        return Sample(g, name, target)
    }

    fun delete(s: Sample): Boolean = s.file.delete().also { s.file.parentFile?.takeIf { it.list().isNullOrEmpty() }?.delete() }

    /** 导出到"下载/pdd-autoswipe/fixtures/<分组>/<文件名>"。在后台线程调用。 */
    fun export(context: Context, samples: List<Sample>): LogExporter.Result {
        if (samples.isEmpty()) return LogExporter.Result(false, "没有选中的采样。")
        var ok = 0
        var last: String? = null
        for (s in samples) {
            val r = exportOne(context, s)
            if (r.ok) ok++ else last = r.message
        }
        val where = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "“下载/$EXPORT_DIR”" else "本应用外部目录"
        return if (ok == samples.size) LogExporter.Result(true, "已导出 $ok 份采样到$where（文件中含页面文字，注意不要外传）")
        else LogExporter.Result(ok > 0, "导出 $ok/${samples.size} 份；失败：$last")
    }

    private fun exportOne(context: Context, s: Sample): LogExporter.Result = try {
        val text = s.file.readText(Charsets.UTF_8)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, s.name)
                put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$EXPORT_DIR/${s.group}")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return LogExporter.Result(false, "无法在“下载”目录创建文件")
            resolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                ?: return LogExporter.Result(false, "无法写入导出文件")
            LogExporter.Result(true, s.name)
        } else {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return LogExporter.Result(false, "外部存储不可用")
            val d = File(base, "$EXPORT_DIR/${s.group}").apply { mkdirs() }
            File(d, s.name).writeText(text, Charsets.UTF_8)
            LogExporter.Result(true, s.name)
        }
    } catch (e: Exception) {
        LogExporter.Result(false, "导出失败：${e.message}")
    }

    /** 超过上限时删最旧的。 */
    private fun trim(context: Context) {
        val all = list(context).sortedBy { it.file.lastModified() }
        all.dropLast(MAX_FILES).forEach(::delete)
    }
}
