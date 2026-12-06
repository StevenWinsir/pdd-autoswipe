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
 *
 * 第 12 轮：可选"采样附带截图"（Android 11+）——同名 `.png` 与 json 放在一起（改名、删除、导出都跟着走），
 * json 里同时写入 OCR 结果（`ocr` 字段，夹具测试可直接用）。截图可能包含昵称、头像、余额等个人信息，导出时明确提示。
 */
object SceneSamples {
    private const val DIR = "scene_samples"
    const val MAX_FILES = 200
    const val EXPORT_DIR = "pdd-autoswipe/fixtures"

    data class Sample(val group: String, val name: String, val file: File) {
        val scene: String get() = SampleNaming.sceneOf(name)
        val sizeKb: Long get() = (file.length() + (shot.takeIf { it.exists() }?.length() ?: 0) + 1023) / 1024

        /** 附带的截图（第 12 轮）：同名 `.png`；不存在 = 没附带。 */
        val shot: File get() = pngOf(file)
        val hasShot: Boolean get() = shot.exists()
    }

    private fun pngOf(json: File) = File(json.parentFile, json.name.removeSuffix(".json") + ".png")

    /** 导出时的隐私提示（第 12 轮：有截图时加一句）。 */
    fun privacyNote(samples: List<Sample>): String =
        "文件中含页面文字" + (if (samples.any { it.hasShot }) "，截图可能包含昵称、头像、余额等个人信息" else "") + "，注意不要外传"

    /** 给已保存的采样附上截图（PNG）。在后台线程调用。 */
    fun saveShot(s: Sample, bitmap: android.graphics.Bitmap): Boolean = try {
        s.shot.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    } catch (e: Exception) {
        false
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
        val shot = s.shot
        if (!s.file.renameTo(target)) return null
        if (shot.exists()) shot.renameTo(pngOf(target))
        s.file.parentFile?.takeIf { it.list().isNullOrEmpty() }?.delete()
        return Sample(g, name, target)
    }

    fun delete(s: Sample): Boolean {
        s.shot.takeIf { it.exists() }?.delete()
        return s.file.delete().also { s.file.parentFile?.takeIf { it.list().isNullOrEmpty() }?.delete() }
    }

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
        return if (ok == samples.size) LogExporter.Result(true, "已导出 $ok 份采样到$where（${privacyNote(samples)}）")
        else LogExporter.Result(ok > 0, "导出 $ok/${samples.size} 份；失败：$last")
    }

    private fun exportOne(context: Context, s: Sample): LogExporter.Result {
        val r = exportFile(context, s.group, s.name, "application/json", s.file.readBytes())
        if (!r.ok || !s.hasShot) return r
        return exportFile(context, s.group, s.shot.name, "image/png", s.shot.readBytes())
    }

    private fun exportFile(context: Context, group: String, name: String, mime: String, bytes: ByteArray): LogExporter.Result = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$EXPORT_DIR/$group")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return LogExporter.Result(false, "无法在“下载”目录创建文件")
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: return LogExporter.Result(false, "无法写入导出文件")
            LogExporter.Result(true, name)
        } else {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return LogExporter.Result(false, "外部存储不可用")
            val d = File(base, "$EXPORT_DIR/$group").apply { mkdirs() }
            File(d, name).writeBytes(bytes)
            LogExporter.Result(true, name)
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
