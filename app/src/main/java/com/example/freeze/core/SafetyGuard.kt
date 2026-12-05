package com.example.freeze.core

/**
 * 冻结黑名单与系统应用保护。
 *
 * 黑名单里的包冻结后大概率让手机无法操作、无法恢复，或者直接摧毁本工具的特权通道，
 * 因此一律拒绝执行（不是二次确认，而是硬拒绝）。
 */
object SafetyGuard {

    /** 黑名单：包名 -> 拒绝依据（逐项注释，便于以后审阅）。 */
    val blockedPackages: Map<String, String> = linkedMapOf(
        // 冻结自己 = 应用再也打不开，磁贴虽然还在但执行逻辑可能随进程消失，只能 adb 救回。
        "com.example.freeze" to "本应用自身",
        // 冻结框架包会让系统 UI、权限服务、包管理相关的核心进程连锁崩溃。
        "android" to "Android 框架包",
        // 冻结 SystemUI 后状态栏/通知栏/控制中心全部消失，磁贴本身也没法再点。
        "com.android.systemui" to "系统界面（状态栏与控制中心）",
        // 冻结设置后无法进入系统设置手动恢复被冻结的应用。
        "com.android.settings" to "系统设置",
        // 冻结 shell 会让 Shizuku 的 UserService/命令通道失效，等于自断特权通道。
        "com.android.shell" to "shell 命令进程",
        // 冻结安装器后无法安装/卸载 APK，也无法通过安装包覆盖恢复。
        "com.android.packageinstaller" to "系统安装器",
        "com.google.android.packageinstaller" to "系统安装器（Google）",
        // 权限控制器负责运行时权限弹窗；冻结后应用无法再申请任何权限。
        "com.android.permissioncontroller" to "权限控制器",
        "com.google.android.permissioncontroller" to "权限控制器（Google）",
        // Shizuku / Sui 是本项目的唯一特权来源，冻结后无法执行任何操作。
        // 官方包名是 moe.shizuku.privileged.api；这里仍保留旧的错误写法作为兜底，
        // 防止历史配置或第三方改包名的 Shizuku 分支绕过黑名单。
        "moe.shizuku.privileged.api" to "Shizuku 本体",
        "moe.shizuku.privilege" to "Shizuku 本体（旧版包名）",
        "rikka.sui" to "Sui"
    )

    sealed interface FreezeDecision {
        data object Allow : FreezeDecision
        data class RequireConfirm(val reason: String) : FreezeDecision
        data class Blocked(val reason: String) : FreezeDecision
    }

    /**
     * @param isSystemApp 由 PackageManager 的 FLAG_SYSTEM/FLAG_UPDATED_SYSTEM_APP 判断，
     *   不要用包名前缀猜，避免误判厂商包。
     */
    fun checkFreeze(targetPackage: String, isSystemApp: Boolean): FreezeDecision {
        blockedPackages[targetPackage]?.let { reason ->
            return FreezeDecision.Blocked("拒绝冻结 $targetPackage：$reason，冻结后无法通过手机界面恢复")
        }
        if (isSystemApp) {
            return FreezeDecision.RequireConfirm(
                "$targetPackage 是系统预装应用，冻结可能导致系统功能异常，且需要手动恢复"
            )
        }
        return FreezeDecision.Allow
    }

    /** 黑名单也禁止出现在"通知监听"动作里：撤销 Shizuku 的通知权限本身无害，但没必要。 */
    fun isBlocked(packageName: String): Boolean = blockedPackages.containsKey(packageName)
}
