package com.pddhelper.autoswipe.tools

import android.content.Context
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * 示教生成的规则草稿（第 10 轮）：存在应用私有目录 `files/drafts/`，最多保留 [MAX] 份，
 * 由规则编辑页打开、修改、校验通过后再保存为导入规则。
 */
object RuleDrafts {
    private const val DIR = "drafts"
    private const val MAX = 20
    private val TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    fun save(context: Context, draft: RuleDraftBuilder.Draft): File {
        val d = File(context.applicationContext.filesDir, DIR).apply { mkdirs() }
        val f = File(d, "${draft.ruleId}-${TIME.format(LocalDateTime.now())}.json")
        f.writeText(draft.json, Charsets.UTF_8)
        d.listFiles()?.sortedBy { it.lastModified() }?.dropLast(MAX)?.forEach { it.delete() }
        return f
    }

    /** 只读取本应用草稿目录里的文件（编辑页收到的路径必须在这里面）。 */
    fun read(context: Context, path: String): String? {
        val d = File(context.applicationContext.filesDir, DIR).canonicalFile
        val f = File(path).canonicalFile
        return if (f.parentFile == d && f.exists()) f.readText(Charsets.UTF_8) else null
    }
}
