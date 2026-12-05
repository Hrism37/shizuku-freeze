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
    /**
     * 通道已可用。注意：**不再代表 pingBinder 成功**。
     * 部分 Android 17 设备上 pingBinder()/getVersion() 会误报不可用，但只要
     * UserService 能绑定并返回结果，就说明通道真的通。version 只做展示，
     * 取不到时记 -1。
     */
    data class Ready(val version: Int = -1) : GatewayState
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

    /** 最近一次失败/探测的原始错误，供界面直接展示（只读）。 */
    val lastErrorText: String? get() = lastError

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

    /**
     * 重新探测通道。
     *
     * v1.2.1 关键修正：之前这里用 `Shizuku.pingBinder()` 当门禁，而 ping 在
     * 部分设备上会**假阴性**（返回 false 但实际能绑定、能执行）——这正是
     * "提示未检测到 Shizuku、其实设备能直接调用"的根源。现在 ping 不再是门禁，
     * 改为「真的去绑一次」，用绑定结果作为唯一判据：
     *   1) 已经绑定成功且 binder 存活 → 直接 Ready；
     *   2) 否则调用 ensureService() 实测（短超时），成败由它写状态。
     *
     * 另注意 isShizukuInstalled 的包名曾是错的（写成 moe.shizuku.privilege，
     * 正确是 moe.shizuku.privileged.api），会把装了 Shizuku 的设备误判成未安装。
     */
    override suspend fun refresh() {
        withContext(Dispatchers.IO) {
            if (!isShizukuInstalled(context)) {
                _state.value = GatewayState.NotInstalled
                return@withContext
            }
            val svc = service
            if (svc != null && svc.asBinder().isBinderAlive) {
                _state.value = GatewayState.Ready(safeVersion())
                return@withContext
            }
            // 未绑定：直接实测一次绑定，这是唯一可信的"能不能用"判据。
            // 用较短的探测超时，避免磁贴刷新时被 10s 卡住。
            // 成败由 ensureService 自己写进 _state 与 lastError，这里不再二次猜测。
            ensureService(PROBE_TIMEOUT_MS)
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

    private suspend fun ensureService(
        timeoutMs: Long = BIND_TIMEOUT_MS
    ): IShellService? = bindMutex.withLock {
        val current = service
        if (current != null && current.asBinder().isBinderAlive) return@withLock current
        service = null

        // 不做任何预检：不查包、不 ping。直接绑定，让 Shizuku 自己回答能不能用。
        // 预检在这台 Android 17 设备上全是误报源（包可见性、pingBinder 假阴性），
        // 而绑定是唯一真实判据——能连上就一定能执行。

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
            val connected = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            val svc = bound
            if (!connected || svc == null) {
                runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
                activeConnection = null
                _state.value = GatewayState.NotRunning
                lastError = "UserService 绑定超时（${timeoutMs / 1000}s 内未回调）"
                return@withLock null
            }
            service = svc
            lastError = null
            _state.value = GatewayState.Ready(safeVersion())
            svc
        } catch (t: Throwable) {
            runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
            activeConnection = null
            val original = "${t.javaClass.simpleName}: ${t.message}"
            lastError = "绑定 UserService 失败（原始错误: $original）"
            // 按真实异常归类，不做任何猜测：
            // - SecurityException：Shizuku 服务活着，但拒绝了本应用（需要在 Shizuku 里授权）
            // - NullPointerException / IllegalStateException：Shizuku 未运行或未安装
            //   （binder 为 null 时库内部会这样抛）
            _state.value = when {
                t is SecurityException -> GatewayState.PermissionDenied
                !isShizukuInstalled(context) -> GatewayState.NotInstalled
                else -> GatewayState.NotRunning
            }
            null
        }
    }

    /** getVersion() 只读静态字段，但仍包一层：取不到就记 -1，绝不让它把状态探测弄崩。 */
    private fun safeVersion(): Int = runCatching { Shizuku.getVersion() }.getOrDefault(-1)

    private fun describingState(): String = when (val s = _state.value) {
        is GatewayState.NotInstalled ->
            "没有找到 Shizuku 或 Sui 的安装包"
        is GatewayState.NotRunning ->
            "连不上 Shizuku 服务（可能没启动，或无线调试已断开）"
        is GatewayState.PermissionDenied ->
            "Shizuku 拒绝了本应用，需要到 Shizuku 应用里允许本应用"
        is GatewayState.Ready ->
            "Shizuku 通道连接失败（UserService 未能绑定），可尝试重新打开本应用"
    }

    private fun describingFailure(): String = buildString {
        append(describingState())
        lastError?.takeIf { it.isNotBlank() }?.let { append("；").append(it) }
    }

    companion object {
        private const val BIND_TIMEOUT_MS = 10_000L
        /** 状态探测用的短超时：只想知道"通不通"，不需要长时间等。 */
        private const val PROBE_TIMEOUT_MS = 3_000L
        // 官方包名（已从 provider-13.1.5.aar 的 ShizukuProvider 常量核实）：
        // moe.shizuku.privileged.api 是标准 Shizuku；被国内厂商改名/仿冒的分支不在此列。
        private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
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
