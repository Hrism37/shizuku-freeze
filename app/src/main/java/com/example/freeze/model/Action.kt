package com.example.freeze.model

/**
 * 动作类型。新增类型（例如后续 AppOps 类动作）时，只需要：
 * 1) 在本枚举加一项；
 * 2) 在 Action 下加一个子类；
 * 3) 在 ActionRegistry 注册状态查询器与执行器；
 * 4) 在 ConfigStore 的 JSON 读写里补一个分支。
 *
 * 反向动作由类型推导，用户不需要重复配置两遍。
 */
enum class ActionType(
    val label: String,
    val isNotificationAction: Boolean
) {
    FREEZE_APP("冻结应用", false),
    UNFREEZE_APP("恢复应用", false),
    NOTIF_LISTENER_REVOKE("撤销通知使用权", true),
    NOTIF_LISTENER_GRANT("授予通知使用权", true),
    ACCESSIBILITY_ENABLE("启用无障碍服务", false),
    ACCESSIBILITY_DISABLE("关闭无障碍服务", false);

    val isFreeze: Boolean get() = this == FREEZE_APP

    /** 通知监听与无障碍服务动作都需要再指定包内的具体组件。 */
    val requiresComponent: Boolean get() = isNotificationAction || isAccessibilityAction

    val isAccessibilityAction: Boolean
        get() = this == ACCESSIBILITY_ENABLE || this == ACCESSIBILITY_DISABLE

    /** 由类型推导反向动作类型；这是"恢复"时使用的方向。 */
    fun reverse(): ActionType = when (this) {
        FREEZE_APP -> UNFREEZE_APP
        UNFREEZE_APP -> FREEZE_APP
        NOTIF_LISTENER_REVOKE -> NOTIF_LISTENER_GRANT
        NOTIF_LISTENER_GRANT -> NOTIF_LISTENER_REVOKE
        ACCESSIBILITY_ENABLE -> ACCESSIBILITY_DISABLE
        ACCESSIBILITY_DISABLE -> ACCESSIBILITY_ENABLE
    }
}

/**
 * 动作模型。targetPackageName 必填；componentClassName 只在通知监听类动作使用。
 * note 仅用于界面备忘，不影响执行。
 */
sealed class Action {
    abstract val type: ActionType
    abstract val targetPackageName: String
    abstract val componentClassName: String?
    abstract val note: String

    /**
     * 再次点击磁贴时，这条动作是否参与逆向恢复。
     * 关闭的条目在恢复时被整条跳过（保持原样，不产生任何命令）。
     * 反向动作继承该设置，因此 A 的勾选状态决定 A 的逆向是否执行。
     */
    abstract val reverseOnSecondTap: Boolean

    /**
     * 生成反向动作。注意：反向的"冻结"动作如果目标是系统应用，
     * systemAppConfirmed 会重置为 false，执行引擎会拒绝并要求重新确认。
     */
    abstract fun reversed(): Action
}

/** 冻结应用：PackageManager.setApplicationEnabledSetting(pkg, DISABLED_USER)。 */
data class FreezeAppAction(
    override val targetPackageName: String,
    override val note: String = "",
    /** 系统预装应用的冻结需要用户在配置界面二次确认后记住。 */
    val systemAppConfirmed: Boolean = false,
    override val reverseOnSecondTap: Boolean = true
) : Action() {
    override val type: ActionType get() = ActionType.FREEZE_APP
    override val componentClassName: String? get() = null
    override fun reversed(): Action =
        UnfreezeAppAction(targetPackageName, note, reverseOnSecondTap)
}

/** 恢复应用：PackageManager.setApplicationEnabledSetting(pkg, DEFAULT)。 */
data class UnfreezeAppAction(
    override val targetPackageName: String,
    override val note: String = "",
    override val reverseOnSecondTap: Boolean = true
) : Action() {
    override val type: ActionType get() = ActionType.UNFREEZE_APP
    override val componentClassName: String? get() = null
    override fun reversed(): Action =
        FreezeAppAction(targetPackageName, note, reverseOnSecondTap = reverseOnSecondTap)
}

/** 撤销通知使用权：从 enabled_notification_listeners 中增量删除目标组件。 */
data class RevokeNotificationListenerAction(
    override val targetPackageName: String,
    override val componentClassName: String,
    override val note: String = "",
    override val reverseOnSecondTap: Boolean = true
) : Action() {
    override val type: ActionType get() = ActionType.NOTIF_LISTENER_REVOKE
    /** 形如 包名/监听类全名，与 Settings.Secure 条目格式一致。 */
    val flattened: String get() = "$targetPackageName/$componentClassName"
    override fun reversed(): Action =
        GrantNotificationListenerAction(targetPackageName, componentClassName, note, reverseOnSecondTap)
}

/** 授予通知使用权：向 enabled_notification_listeners 中增量添加目标组件。 */
data class GrantNotificationListenerAction(
    override val targetPackageName: String,
    override val componentClassName: String,
    override val note: String = "",
    override val reverseOnSecondTap: Boolean = true
) : Action() {
    override val type: ActionType get() = ActionType.NOTIF_LISTENER_GRANT
    val flattened: String get() = "$targetPackageName/$componentClassName"
    override fun reversed(): Action =
        RevokeNotificationListenerAction(targetPackageName, componentClassName, note, reverseOnSecondTap)
}

/**
 * 启用某个应用的无障碍服务：
 * 把 "包名/服务类全名" 增量加入 Settings.Secure 的 enabled_accessibility_services，
 * 并确保总开关 accessibility_enabled=1（只打开，不影响其它服务）。
 */
data class AccessibilityEnableAction(
    override val targetPackageName: String,
    override val componentClassName: String,
    override val note: String = "",
    override val reverseOnSecondTap: Boolean = true
) : Action() {
    override val type: ActionType get() = ActionType.ACCESSIBILITY_ENABLE
    val flattened: String get() = "$targetPackageName/$componentClassName"
    override fun reversed(): Action =
        AccessibilityDisableAction(targetPackageName, componentClassName, note, reverseOnSecondTap)
}

/**
 * 关闭某个应用的无障碍服务：
 * 从 enabled_accessibility_services 中只删除目标条目，其余服务原样保留；
 * 仅当列表被删空时才把总开关 accessibility_enabled 置 0。
 */
data class AccessibilityDisableAction(
    override val targetPackageName: String,
    override val componentClassName: String,
    override val note: String = "",
    override val reverseOnSecondTap: Boolean = true
) : Action() {
    override val type: ActionType get() = ActionType.ACCESSIBILITY_DISABLE
    val flattened: String get() = "$targetPackageName/$componentClassName"
    override fun reversed(): Action =
        AccessibilityEnableAction(targetPackageName, componentClassName, note, reverseOnSecondTap)
}

/** 校验包名是否像合法 Android 包名，避免把 shell 元字符带进命令。 */
fun isValidPackageName(packageName: String): Boolean =
    Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$").matches(packageName)

/** 校验组件类全名，只允许包名允许的字符与 $ 内部类分隔符。 */
fun isValidClassName(className: String): Boolean =
    Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_$]+)+$").matches(className)

/**
 * 按类型重建实例并替换 reverseOnSecondTap。
 * 各子类是 data class，用 copy 更省事，但 sealed 基类没有 copy，
 * 这里统一按类型分派，避免在 UI 层写 when 分支。
 */
fun Action.withReverseOnSecondTap(value: Boolean): Action = when (this) {
    is FreezeAppAction -> copy(reverseOnSecondTap = value)
    is UnfreezeAppAction -> copy(reverseOnSecondTap = value)
    is RevokeNotificationListenerAction -> copy(reverseOnSecondTap = value)
    is GrantNotificationListenerAction -> copy(reverseOnSecondTap = value)
    is AccessibilityEnableAction -> copy(reverseOnSecondTap = value)
    is AccessibilityDisableAction -> copy(reverseOnSecondTap = value)
}
