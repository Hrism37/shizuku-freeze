package com.example.freeze.engine

import com.example.freeze.model.AccessibilityDisableAction
import com.example.freeze.model.AccessibilityEnableAction
import com.example.freeze.model.Action
import com.example.freeze.model.FreezeAppAction
import com.example.freeze.model.GrantNotificationListenerAction
import com.example.freeze.model.RevokeNotificationListenerAction
import com.example.freeze.model.UnfreezeAppAction
import com.example.freeze.model.isValidClassName
import com.example.freeze.model.isValidPackageName
import com.example.freeze.shell.ShellRunner

sealed interface ExecResult {
    data class Success(val detail: String = "") : ExecResult
    data class Failure(val error: String) : ExecResult
}

/** 每种动作类型有独立执行器；执行器只负责"做"，不负责幂等判断（由引擎查询器先行判断）。 */
interface ActionExecutor {
    suspend fun execute(action: Action, shell: ShellRunner): ExecResult
}

/** 单引号包裹并转义，避免把参数拼进 shell 时被元字符影响。 */
internal fun shQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

/**
 * 冻结/恢复执行器。
 * 冻结 = DISABLED_USER（pm disable-user），恢复 = DEFAULT（pm default-state）。
 * 不使用 DISABLED：它会让应用进入"禁用"状态，部分系统应用难以在界面上恢复。
 */
class FreezeExecutor : ActionExecutor {
    override suspend fun execute(action: Action, shell: ShellRunner): ExecResult {
        val packageName = action.targetPackageName
        if (!isValidPackageName(packageName)) {
            return ExecResult.Failure("包名不合法: $packageName")
        }
        val command = when (action) {
            is FreezeAppAction -> "pm disable-user --user 0 ${shQuote(packageName)}"
            is UnfreezeAppAction -> "pm default-state --user 0 ${shQuote(packageName)}"
            else -> return ExecResult.Failure("FreezeExecutor 不支持 ${action.type}")
        }
        val result = shell.exec(command, 20_000)
        if (result.ok) {
            return ExecResult.Success("exit=0 stdout=${result.stdout.trim()}".trim())
        }
        val rawError = buildString {
            append("exit=${result.exitCode}")
            if (result.timedOut) append(" 超时")
            val stderr = result.stderr.trim()
            if (stderr.isNotEmpty()) append(" stderr=").append(stderr)
            val stdout = result.stdout.trim()
            if (stdout.isNotEmpty()) append(" stdout=").append(stdout)
        }
        return ExecResult.Failure(rawError)
    }
}

/**
 * 通知监听权限执行器。
 *
 * 主路径：读取 Settings.Secure 原值，做增量添加/删除后写回；
 * 绝不整体覆盖或写空，避免清掉其他应用的监听权限。
 * 降级路径：settings 写入失败（例如被系统策略拒绝）时改用
 * `cmd notification allow_listener / disallow_listener`，执行后仍以回读为准。
 */
class NotificationListenerExecutor : ActionExecutor {

    override suspend fun execute(action: Action, shell: ShellRunner): ExecResult {
        val packageName = action.targetPackageName
        val component = action.componentClassName
            ?: return ExecResult.Failure("通知监听动作缺少组件类名")
        if (!isValidPackageName(packageName)) {
            return ExecResult.Failure("包名不合法: $packageName")
        }
        if (!isValidClassName(component)) {
            return ExecResult.Failure("组件类名不合法: $component")
        }
        val flattened = "$packageName/$component"

        val read = shell.exec("settings get secure enabled_notification_listeners", 15_000)
        if (!read.ok) {
            return ExecResult.Failure("读取 enabled_notification_listeners 失败: ${read.stderr.trim()}")
        }
        val current = ShellParsers.enabledListeners(read.stdout)

        return when (action) {
            is RevokeNotificationListenerAction -> revoke(action, shell, current, flattened)
            is GrantNotificationListenerAction -> grant(action, shell, current, flattened)
            else -> ExecResult.Failure("NotificationListenerExecutor 不支持 ${action.type}")
        }
    }

    private suspend fun revoke(
        action: Action,
        shell: ShellRunner,
        current: List<String>,
        flattened: String
    ): ExecResult {
        val next = current.filterNot { it == flattened }
        if (next.size == current.size) {
            return ExecResult.Success("无需变更：条目不存在")
        }
        if (next.isEmpty()) {
            // 删除后不写空值（严禁把列表整体写空），改用系统命令精确删除。
            return runCmdFallback(shell, allow = false, flattened = flattened)
        }
        val joined = next.joinToString(":")
        val put = shell.exec("settings put secure enabled_notification_listeners ${shQuote(joined)}", 15_000)
        if (put.ok) {
            return ExecResult.Success("已写回 ${next.size} 条监听配置")
        }
        // 写回失败 -> 降级，但先确认原值没被破坏。
        val again = shell.exec("settings get secure enabled_notification_listeners", 15_000)
        if (again.ok) {
            val after = ShellParsers.enabledListeners(again.stdout)
            if (after != current) {
                return ExecResult.Failure("写回失败且原值已变化，停止降级。原错误: ${put.stderr.trim()}")
            }
        }
        return runCmdFallback(shell, allow = false, flattened = flattened)
    }

    private suspend fun grant(
        action: Action,
        shell: ShellRunner,
        current: List<String>,
        flattened: String
    ): ExecResult {
        if (current.any { it == flattened }) {
            return ExecResult.Success("无需变更：条目已存在")
        }
        val joined = (current + flattened).joinToString(":")
        val put = shell.exec("settings put secure enabled_notification_listeners ${shQuote(joined)}", 15_000)
        if (put.ok) {
            return ExecResult.Success("已写回 ${current.size + 1} 条监听配置")
        }
        return runCmdFallback(shell, allow = true, flattened = flattened)
    }

    private suspend fun runCmdFallback(shell: ShellRunner, allow: Boolean, flattened: String): ExecResult {
        val subCommand = if (allow) "allow_listener" else "disallow_listener"
        val result = shell.exec("cmd notification $subCommand ${shQuote(flattened)}", 20_000)
        val raw = buildString {
            append("exit=${result.exitCode}")
            val stderr = result.stderr.trim()
            if (stderr.isNotEmpty()) append(" stderr=").append(stderr)
        }
        return if (result.ok) {
            ExecResult.Success("已通过 cmd notification $subCommand 降级执行")
        } else {
            ExecResult.Failure("settings 与 cmd notification 均失败: $raw")
        }
    }
}

/**
 * 无障碍服务开关执行器。
 *
 * 与通知监听一致的"增量读改写"原则：只增删目标条目，绝不清空或覆盖其它服务。
 * - 启用：把条目加入 enabled_accessibility_services，并确保总开关 accessibility_enabled=1；
 * - 关闭：只删除目标条目；仅当列表被删空时才把总开关置 0，避免误关其它无障碍服务。
 * Android 17 若限制 shell 写 secure settings，会原样返回错误信息进入日志；
 * 无障碍没有与 cmd notification 等价的 shell 子命令，因此没有降级路径。
 */
class AccessibilityExecutor : ActionExecutor {

    override suspend fun execute(action: Action, shell: ShellRunner): ExecResult {
        val packageName = action.targetPackageName
        val component = action.componentClassName
            ?: return ExecResult.Failure("无障碍动作缺少组件类名")
        if (!isValidPackageName(packageName)) {
            return ExecResult.Failure("包名不合法: $packageName")
        }
        if (!isValidClassName(component)) {
            return ExecResult.Failure("组件类名不合法: $component")
        }
        val flattened = "$packageName/$component"

        val read = shell.exec("settings get secure enabled_accessibility_services", 15_000)
        if (!read.ok) {
            return ExecResult.Failure("读取 enabled_accessibility_services 失败: ${read.stderr.trim()}")
        }
        val current = ShellParsers.enabledAccessibilityServices(read.stdout)

        return when (action) {
            is AccessibilityEnableAction -> enable(shell, current, flattened)
            is AccessibilityDisableAction -> disable(shell, current, flattened)
            else -> ExecResult.Failure("AccessibilityExecutor 不支持 ${action.type}")
        }
    }

    private suspend fun enable(
        shell: ShellRunner,
        current: List<String>,
        flattened: String
    ): ExecResult {
        val next = if (flattened in current) current else current + flattened
        if (next.size != current.size) {
            writeList(shell, next)?.let { return it }
        }
        val master = shell.exec("settings get secure accessibility_enabled", 15_000)
        val masterOn = master.ok && ShellParsers.accessibilityMasterEnabled(master.stdout)
        if (!masterOn) {
            val set = shell.exec("settings put secure accessibility_enabled 1", 15_000)
            if (!set.ok) {
                return ExecResult.Failure(
                    "服务列表已写入，但打开无障碍总开关失败: exit=${set.exitCode} stderr=${set.stderr.trim()}"
                )
            }
        }
        val others = (next.size - 1).coerceAtLeast(0)
        return ExecResult.Success("已启用无障碍服务（保留其余 $others 条）")
    }

    private suspend fun disable(
        shell: ShellRunner,
        current: List<String>,
        flattened: String
    ): ExecResult {
        if (flattened !in current) {
            return ExecResult.Success("无需变更：条目不存在")
        }
        val next = current.filterNot { it == flattened }
        if (next.isEmpty()) {
            val del = shell.exec("settings delete secure enabled_accessibility_services", 15_000)
            if (!del.ok) {
                return ExecResult.Failure(
                    "删除 enabled_accessibility_services 失败: exit=${del.exitCode} stderr=${del.stderr.trim()}"
                )
            }
            val off = shell.exec("settings put secure accessibility_enabled 0", 15_000)
            if (!off.ok) {
                return ExecResult.Failure(
                    "列表已清空，但关闭无障碍总开关失败: exit=${off.exitCode} stderr=${off.stderr.trim()}"
                )
            }
            return ExecResult.Success("已移除最后一个无障碍服务，并关闭总开关")
        }
        writeList(shell, next)?.let { return it }
        return ExecResult.Success("已移除目标服务，其余 ${next.size} 条保留")
    }

    /** 成功返回 null，失败返回带原始错误的 ExecResult.Failure。 */
    private suspend fun writeList(shell: ShellRunner, entries: List<String>): ExecResult.Failure? {
        val joined = entries.joinToString(":")
        val put = shell.exec(
            "settings put secure enabled_accessibility_services ${shQuote(joined)}",
            15_000
        )
        if (!put.ok) {
            return ExecResult.Failure(
                "写入 enabled_accessibility_services 失败: exit=${put.exitCode} stderr=${put.stderr.trim()}"
            )
        }
        return null
    }
}
