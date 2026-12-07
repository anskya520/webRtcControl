package com.hospital.agent

import android.app.Application
import android.content.Context
import android.util.Log

/**
 * 应用全局入口
 * 初始化全局配置，保持核心Context引用
 */
class MonitorApplication : Application() {

    companion object {
        private const val TAG = "MonitorApp"
        lateinit var instance: MonitorApplication
            private set

        fun appContext(): Context = instance.applicationContext
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        Log.i(TAG, "MonitorAgent 应用启动")
    }
}
