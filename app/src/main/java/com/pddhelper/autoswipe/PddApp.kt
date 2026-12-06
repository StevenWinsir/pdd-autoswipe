package com.pddhelper.autoswipe

import android.app.Application
import android.content.ComponentCallbacks2
import com.pddhelper.autoswipe.data.AppData
import com.pddhelper.autoswipe.data.DebugLog
import com.pddhelper.autoswipe.stats.SessionRepository

/** 进程入口：无障碍服务或界面任一方先拉起进程时，都先把方案、设置、统计读入内存。 */
class PddApp : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        // 第 13 轮：先装崩溃记录器，后面初始化里出的问题也能记下
        com.pddhelper.autoswipe.monitor.CrashRecorder.install(this)
        DebugLog.init(this)
        AppData.init(this)
        SessionRepository.init(this)
        // 第 13 轮：上次进程为什么退出（Android 11+，系统记录）
        runCatching { com.pddhelper.autoswipe.monitor.ExitHistory.check(this) }
    }

    /**
     * 低内存：本应用常驻内存很小（无大对象缓存，页面节点树限深限量且用完即回收），没有可主动释放的东西；
     * 这里只记一行日志，便于事后对照"为什么被杀"。
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            val rt = Runtime.getRuntime()
            DebugLog.write("trim memory level=$level heapMb=${(rt.totalMemory() - rt.freeMemory()) / 1048576} nativeMb=${android.os.Debug.getNativeHeapAllocatedSize() / 1048576}")
        }
    }

    companion object {
        lateinit var instance: PddApp
            private set
    }
}
