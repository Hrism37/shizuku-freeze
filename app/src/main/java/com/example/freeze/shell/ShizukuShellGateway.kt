package com.example.freeze.shell

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.example.freeze.shell.IShellService
import com.example.freeze.shell.ShellService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 统一特权通道状态；磁贴与界面都只依赖它，不直接碰 Shizuku。 */
sealed interface GatewayState {
    data object NotInstalled : GatewayState
    data object NotRunning : GatewayState
    data object PermissionDenied : GatewayState
    data class Ready(val version: Int) : GatewayState
}

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean
) {
    val ok: Boolean get() = exitCode == 0 && !timedOut
}

/**
 * 全应用唯一的 Shizuku 封装层：
 * - 连接/授权/pingBinder 存活检测
 * - UserService 绑定与重连
 * - 统一 exec 入口（超时、异常兜底、原始错误保留）
 *
 * 业务层不得 import rikka.shizuku.*。
 */
class ShizukuShellGateway(private val context: Context) : ShellRunner {

    private val _state = MutableStateFlow<GatewayState>(GatewayState.NotRunning)
    override val state: StateFlow<GatewayState> = _state.asStateFlow()

    private val bindMutex = Mutex()

    @Volatile
    private var service: IShellService? = null

    @Volatile
    private var activeConnection: ServiceConnection? = null

    private val userServiceArgs: Shizuku.UserServiceArgs =
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shell")
            .version(1)
            .debuggable((context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun refreshAsync() {
        scope.launch { refresh() }
    }

    fun requestPermissionIfPossible() {
        if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
        }
    }

    fun onBinderDead() {
        service = null
        activeConnection = null
        _state.value = GatewayState.NotRunning
    }

    override suspend fun refresh() {
        _state.value = withContext(Dispatchers.IO) {
            when {
                !isShizukuInstalled(context) -> GatewayState.NotInstalled
                !Shizuku.pingBinder() -> GatewayState.NotRunning
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED ->
                    GatewayState.PermissionDenied
                else -> GatewayState.Ready(Shizuku.getVersion())
            }
        }
    }

    /**
     * 统一执行入口。任何 Shizuku 未就绪的情况都返回失败结果而不是抛异常，
     * 调用方（执行器/自检页）只需要处理 ShellResult。
     */
    override suspend fun exec(command: String, timeoutMs: Long = 10_000): ShellResult = withContext(Dispatchers.IO) {
        val svc = ensureService()
            ?: return@withContext ShellResult(-1, "", describingState(), false)
        try {
            val seconds = ((timeoutMs + 999) / 1000).toInt().coerceIn(1, 120)
            val bundle = svc.exec(command, seconds)
            ShellResult(
                exitCode = bundle.getInt(ShellService.KEY_EXIT_CODE, -1),
                stdout = bundle.getString(ShellService.KEY_STDOUT).orEmpty(),
                stderr = bundle.getString(ShellService.KEY_STDERR).orEmpty(),
                timedOut = bundle.getBoolean(ShellService.KEY_TIMED_OUT, false)
            )
        } catch (t: Throwable) {
            // binder 掉线/服务进程崩溃：清空缓存，下次调用会重新绑定
            service = null
            ShellResult(
                exitCode = -1,
                stdout = "",
                stderr = "Shizuku 通道异常: ${t.javaClass.simpleName}: ${t.message}",
                timedOut = false
            )
        }
    }

    private suspend fun ensureService(): IShellService? = bindMutex.withLock {
        val current = service
        if (current != null && current.asBinder().isBinderAlive) return@withLock current
        service = null

        if (!isShizukuInstalled(context)) {
            _state.value = GatewayState.NotInstalled
            return@withLock null
        }
        if (!Shizuku.pingBinder()) {
            _state.value = GatewayState.NotRunning
            return@withLock null
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            _state.value = GatewayState.PermissionDenied
            return@withLock null
        }

        val latch = CountDownLatch(1)
        var bound: IShellService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                bound = binder?.let { IShellService.Stub.asInterface(it) }
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
            }

            override fun onBindingDied(name: ComponentName?) {
                service = null
                _state.value = GatewayState.NotRunning
            }
        }
        activeConnection = connection
        try {
            Shizuku.bindUserService(userServiceArgs, connection)
            val connected = latch.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            val svc = bound
            if (!connected || svc == null) {
                runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
                activeConnection = null
                _state.value = GatewayState.NotRunning
                return@withLock null
            }
            service = svc
            _state.value = GatewayState.Ready(Shizuku.getVersion())
            svc
        } catch (t: Throwable) {
            runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
            activeConnection = null
            _state.value = GatewayState.NotRunning
            null
        }
    }

    private fun describingState(): String = when (val s = _state.value) {
        is GatewayState.NotInstalled ->
            "未检测到 Shizuku/Sui，请先安装并激活 Shizuku"
        is GatewayState.NotRunning ->
            "Shizuku 未运行。无线调试重启后需要在 Shizuku 里重新激活"
        is GatewayState.PermissionDenied ->
            "Shizuku 已运行但本应用未获授权，请在 Shizuku 里授权"
        is GatewayState.Ready ->
            "Shizuku 通道连接失败（UserService 未能绑定），可尝试重新打开本应用"
    }

    companion object {
        private const val BIND_TIMEOUT_MS = 10_000L
        private const val PERMISSION_REQUEST_CODE = 0
        private const val SHIZUKU_PACKAGE = "moe.shizuku.privilege"
        private const val SUI_PACKAGE = "rikka.sui"

        private fun isShizukuInstalled(context: Context): Boolean {
            val pm = context.packageManager
            return runCatching { pm.getPackageInfo(SHIZUKU_PACKAGE, 0); true }
                .getOrElse {
                    runCatching { pm.getPackageInfo(SUI_PACKAGE, 0); true }.getOrDefault(false)
                }
        }
    }
}
