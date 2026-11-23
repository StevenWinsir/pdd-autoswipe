package com.pddhelper.autoswipe.stats

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * 运行统计仓库：内存里是 StateFlow（统计页订阅），每次变更整体重写一个小文本文件（最多 200 行），
 * 临时文件 + 改名，写到一半被杀不会损坏旧数据。
 */
object SessionRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var file: File? = null
    private val lock = Any()

    private val _records = MutableStateFlow<List<SessionRecord>>(emptyList())
    val records: StateFlow<List<SessionRecord>> = _records.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (file != null) return
        val f = File(context.applicationContext.filesDir, "sessions.txt")
        file = f
        val loaded = runCatching { if (f.exists()) f.readText() else null }.getOrNull()
        val fixed = SessionCodec.markInterrupted(SessionCodec.decodeAll(loaded)).sortedByDescending { it.startedAtMs }
        _records.value = fixed
        if (fixed.any { it.cause == EndCause.INTERRUPTED }) write()
    }

    /** 新增或更新一条（以开始时间为键）。 */
    fun upsert(record: SessionRecord) {
        synchronized(lock) { _records.value = SessionCodec.merge(_records.value, record) }
        write()
    }

    fun clear() {
        synchronized(lock) { _records.value = emptyList() }
        write()
    }

    /** 总是写入写盘那一刻的最新内容，因此多个写任务乱序执行也不会让旧数据覆盖新数据。 */
    private fun write() {
        val f = file ?: return
        scope.launch {
            synchronized(lock) {
                runCatching {
                    val tmp = File(f.parentFile, f.name + ".tmp")
                    tmp.writeText(SessionCodec.encodeAll(_records.value))
                    if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
                }
            }
        }
    }
}
