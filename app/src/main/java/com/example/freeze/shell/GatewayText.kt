package com.example.freeze.shell

/** Shizuku 状态的可读说明；磁贴 Toast、界面、日志共用，避免文案漂移。 */
fun describeGateway(state: GatewayState): String = when (state) {
    is GatewayState.NotInstalled ->
        "未检测到 Shizuku/Sui，请先安装并激活 Shizuku"
    is GatewayState.NotRunning ->
        "Shizuku 未运行。无线调试重启后需要在 Shizuku 里重新激活"
    is GatewayState.PermissionDenied ->
        "Shizuku 拒绝了本应用的调用（未授权）。请到 Shizuku 应用里授权本应用，然后点「重新检测」"
    is GatewayState.Ready ->
        "已连接（Shizuku API v${state.version}）"
}
