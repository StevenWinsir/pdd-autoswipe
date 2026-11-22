package com.pddhelper.autoswipe

import android.app.Application
import com.pddhelper.autoswipe.data.AppData

/** 进程入口：无障碍服务或界面任一方先拉起进程时，都先把方案与设置读入内存。 */
class PddApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppData.init(this)
    }
}
