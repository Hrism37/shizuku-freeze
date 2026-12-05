package com.example.freeze

import android.content.Context
import com.example.freeze.shell.ShizukuShellGateway

/**
 * 极简手工依赖图。本项目只有自用规模，不引入 Hilt/Koin，
 * 保证依赖最少且初始化顺序一目了然。
 */
object AppGraph {
    @Volatile
    private var appContext: Context? = null

    val gateway: ShizukuShellGateway by lazy {
        val context = requireNotNull(appContext) { "AppGraph.init() 必须先调用" }
        ShizukuShellGateway(context)
    }

    fun init(context: Context) {
        appContext = context.applicationContext
    }
}
