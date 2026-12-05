package com.example.freeze.shell

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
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
 * - pingBinder 存活检测
 * - UserService 绑定与重连
 * - 统一 exec 入口（超时、异常兜底、原始错误保留）
 *
 * 注意：本层**不再做授权预检**，也不主动调 Shizuku.requestPermission()。
 * 这是针对部分 Android 17 设备上 Shizuku 授权流程异常的处理：直接尝试绑定
 * UserService，能绑上就执行；绑定/调用被 Shizuku 拒绝时，把原始异常写进
 * lastError 并映射为 PermissionDenied，由界面提示去 Shizuku 里手动授权。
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

    /** 最近一次绑定/调用的原始错误，附加到失败结果里便于日志排查。 */
    @Volatile
    private var lastError: String? = null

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
                else -> GatewayState.Ready(Shizuku.getVersion())
            }
        }
    }

    /**
     * 统一执行入口。任何 Shizuku 未就绪的情况都返回失败结果而不是抛异常，
     * 调用方（执行器/自检页）只需要处理 ShellResult。
     */
    override suspend fun exec(command: String, timeoutMs: Long): ShellResult = withContext(Dispatchers.IO) {
        val svc = ensureService()
            ?: return@withContext ShellResult(-1, "", describingFailure(), false)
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
            lastError = "Shizuku 通道异常: ${t.javaClass.simpleName}: ${t.message}"
            ShellResult(
                exitCode = -1,
                stdout = "",
                stderr = lastError.orEmpty(),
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
                lastError = "UserService 绑定超时（${BIND_TIMEOUT_MS / 1000}s 内未回调）"
                return@withLock null
            }
            service = svc
            lastError = null
            _state.value = GatewayState.Ready(Shizuku.getVersion())
            svc
        } catch (t: Throwable) {
            runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
            activeConnection = null
            val original = "${t.javaClass.simpleName}: ${t.message}"
            lastError = "绑定 UserService 失败（原始错误: $original）"
            // Shizuku 在 binder 层拒绝（未授权）时通常是 SecurityException；
            // 不靠 checkSelfPermission 预判，直接按真实异常归类。
            _state.value = if (t is SecurityException) {
                GatewayState.PermissionDenied
            } else {
                GatewayState.NotRunning
            }
            null
        }
    }

    private fun describingState(): String = when (val s = _state.value) {
        is GatewayState.NotInstalled ->
            "未检测到 Shizuku/Sui，请先安装并激活 Shizuku"
        is GatewayState.NotRunning ->
            "Shizuku 未运行。无线调试重启后需要在 Shizuku 里重新激活"
        is GatewayState.PermissionDenied ->
            "Shizuku 拒绝了本应用的调用（未授权）。请在 Shizuku 应用里给本应用授权后重试"
        is GatewayState.Ready ->
            "Shizuku 通道连接失败（UserService 未能绑定），可尝试重新打开本应用"
    }

    private fun describingFailure(): String = buildString {
        append(describingState())
        lastError?.takeIf { it.isNotBlank() }?.let { append("；").append(it) }
    }

    companion object {
        private const val BIND_TIMEOUT_MS = 10_000L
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
