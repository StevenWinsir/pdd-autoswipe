package com.pddhelper.autoswipe.service.foreground

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * 前台服务空壳（specialUse，已在清单中声明）。
 * 第 1 轮不会被启动；常驻通知与调度器生命周期在第 5 轮接入。
 * 万一被误启动，立即自行结束，避免"未调用 startForeground"导致崩溃。
 */
class RunForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
