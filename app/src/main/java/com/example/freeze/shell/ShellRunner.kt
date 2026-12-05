package com.example.freeze.shell

import kotlinx.coroutines.flow.StateFlow

/**
 * 全应用唯一的特权命令执行入口抽象。
 *
 * 业务层（执行器、状态查询器、执行引擎）只依赖本接口，
 * 不直接依赖 Shizuku，也不 import rikka.shizuku.*。
 */
interface ShellRunner {
    /** 当前 Shizuku 通道状态，磁贴/界面统一订阅。 */
    val state: StateFlow<GatewayState>

    /** 重新探测 Shizuku 安装/运行/授权状态。 */
    suspend fun refresh()

    /**
     * 以 shell 身份执行一条命令。
     * 任何未就绪/超时/异常都会转成 ShellResult，不抛异常。
     */
    suspend fun exec(command: String, timeoutMs: Long = 10_000): ShellResult
}
