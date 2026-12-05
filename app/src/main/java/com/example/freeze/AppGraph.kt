package com.example.freeze

import android.content.Context
import com.example.freeze.data.AppCatalog
import com.example.freeze.data.ConfigStore
import com.example.freeze.data.LogStore
import com.example.freeze.data.SlotDirectionStore
import com.example.freeze.engine.ProfileRunner
import com.example.freeze.shell.ShizukuShellGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * 极简手工依赖图。本项目只有自用规模，不引入 Hilt/Koin，
 * 保证依赖最少且初始化顺序一目了然。
 */
object AppGraph {

    @Volatile
    private var appContext: Context? = null

    private fun context(): Context = requireNotNull(appContext) { "AppGraph.init() 必须先调用" }

    val gateway: ShizukuShellGateway by lazy { ShizukuShellGateway(context()) }
    val configStore: ConfigStore by lazy { ConfigStore(context()) }
    val logStore: LogStore by lazy { LogStore(context()) }
    val catalog: AppCatalog by lazy { AppCatalog(context()) }
    val directionStore: SlotDirectionStore by lazy { SlotDirectionStore(context()) }

    /** 供磁贴/界面共用的应用级协程作用域（IO 线程，不阻塞 onClick）。 */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val runner: ProfileRunner by lazy {
        ProfileRunner(
            shell = gateway,
            configStore = configStore,
            logStore = logStore,
            catalog = catalog,
            ownPackageName = context().packageName,
            directionStore = directionStore
        )
    }

    fun init(context: Context) {
        appContext = context.applicationContext
    }
}
