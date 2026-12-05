package com.example.freeze

import android.app.Application
import rikka.shizuku.Shizuku

class FreezeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppGraph.init(this)

        // Shizuku binder 生命周期：收到/断开/授权结果都触发一次状态刷新，
        // 磁贴和界面订阅同一个 StateFlow，不各自散落 Shizuku API。
        Shizuku.addBinderReceivedListenerSticky { AppGraph.gateway.refreshAsync() }
        Shizuku.addBinderDeadListener { AppGraph.gateway.onBinderDead() }
        Shizuku.addRequestPermissionResultListener { _, _ -> AppGraph.gateway.refreshAsync() }
    }
}
