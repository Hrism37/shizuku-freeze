package com.example.freeze.shell

/** Shizuku 状态的可读说明；磁贴 Toast、界面、日志共用，避免文案漂移。 */
fun describeGateway(state: GatewayState): String = when (state) {
    is GatewayState.NotInstalled ->
        "没有找到 Shizuku 或 Sui 的安装包"
    is GatewayState.NotRunning ->
        "连不上 Shizuku 服务（可能没启动，或无线调试已断开）"
    is GatewayState.PermissionDenied ->
        "Shizuku 拒绝了本应用，需要到 Shizuku 应用里允许本应用"
    is GatewayState.Ready ->
        "已连接（Shizuku API v${state.version}）"
}

/**
 * 是否"确定不能执行"。
 *
 * 只有这两种状态才拦：包确实没装、或者 Shizuku 明确回了 SecurityException。
 * NotRunning 不再拦——本应用无法可靠判断 Shizuku 是否可用（pingBinder 会假阴性），
 * 唯一可信的判据是真正绑定一次，所以把决定权交给执行时的实测结果。
 */
val GatewayState.blocksExecution: Boolean
    get() = this is GatewayState.NotInstalled || this is GatewayState.PermissionDenied
