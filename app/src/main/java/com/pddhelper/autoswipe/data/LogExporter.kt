package com.pddhelper.autoswipe.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * 把调试日志导出为一个 UTF-8 文本文件：
 * - Android 10+：写入公共"下载"目录（MediaStore，不需要任何存储权限）；
 * - Android 8/9：没有存储权限可用，写到本应用的外部专属目录（文件管理器 / USB 可见），并在结果里给出路径。
 */
object LogExporter {
    data class Result(val ok: Boolean, val message: String)

    fun export(context: Context): Result {
        val body = DebugLog.readAll()
        if (body.isBlank()) return Result(false, "没有可导出的日志。请先打开“记录调试日志”并运行一段时间。")
        return exportText(context, "autoswipe-log", header(context) + body)
    }

    /** 通用：把文本导出为“下载”目录里的 <prefix>-时间.txt。 */
    fun exportText(context: Context, prefix: String, text: String): Result {
        val name = prefix + "-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now()) + ".txt"
        return exportFile(context, name, "text/plain", text)
    }

    /** 通用：把文本按给定文件名与类型导出到“下载”目录（第 8 轮：未知弹窗采样导出为 .json）。 */
    fun exportFile(context: Context, name: String, mime: String, text: String): Result {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return Result(false, "无法在“下载”目录创建文件")
                resolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                    ?: return Result(false, "无法写入导出文件")
                Result(true, "已导出到“下载”目录：$name")
            } else {
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: return Result(false, "外部存储不可用")
                val f = File(dir, name)
                f.writeText(text, Charsets.UTF_8)
                Result(true, "已导出到：${f.absolutePath}")
            }
        } catch (e: Exception) {
            Result(false, "导出失败：${e.message}")
        }
    }

    /** 文件头：版本与系统信息，方便对照排查（只在用户主动导出的本地文件里，不会上传）。 */
    private fun header(context: Context): String {
        val ver = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        return "# 拼多多上滑助手 调试日志  v$ver  Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})  ${Build.MANUFACTURER} ${Build.MODEL}\n" +
            "# 每次运行以 [RUN <开始时间>] START 开头、END 结尾；END 行的计数应与统计页一致。\n"
    }
}
