package com.example.freeze.engine

import com.example.freeze.model.Action
import com.example.freeze.model.ActionType
import com.example.freeze.shell.ShellRunner

/** 只读状态查询结果：用于执行前幂等判断，以及执行后回读校验。 */
sealed interface QueryResult {
    /** 期望状态已满足（冻结已冻结 / 已撤销等）。 */
    data object Satisfied : QueryResult
    data object Unsatisfied : QueryResult
    data class Unknown(val reason: String) : QueryResult
}

/**
 * 每种 ActionType 有独立的状态查询器。
 * 查询器只读，不做任何修改。
 */
interface ActionStateQuery {
    suspend fun query(action: Action, shell: ShellRunner): QueryResult
}

internal object ShellParsers {

    /** `pm list packages -d --user 0` 输出 -> 包名集合。 */
    fun disabledPackages(stdout: String): Set<String> = stdout.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("package:") }
        .map { it.removePrefix("package:") }
        .toSet()

    /**
     * `settings get secure enabled_notification_listeners` 输出 -> 条目列表。
     * 系统未设置时输出字面量 null。
     */
    fun enabledListeners(stdout: String): List<String> {
        val value = stdout.trim()
        if (value.isEmpty() || value == "null") return emptyList()
        return value.split(':').map { it.trim() }.filter { it.isNotEmpty() }
    }
}

/** 冻结状态查询：以 `pm list packages -d` 的实际结果为准。 */
class FreezeStateQuery : ActionStateQuery {
    override suspend fun query(action: Action, shell: ShellRunner): QueryResult {
        val result = shell.exec("pm list packages -d --user 0", 15_000)
        if (!result.ok) {
            return QueryResult.Unknown("读取冻结列表失败: ${result.stderr.trim().ifBlank { "exit=${result.exitCode}" }}")
        }
        val frozen = ShellParsers.disabledPackages(result.stdout)
        val isFrozen = frozen.contains(action.targetPackageName)
        return when (action.type) {
            ActionType.FREEZE_APP -> if (isFrozen) QueryResult.Satisfied else QueryResult.Unsatisfied
            ActionType.UNFREEZE_APP -> if (!isFrozen) QueryResult.Satisfied else QueryResult.Unsatisfied
            else -> QueryResult.Unknown("FreezeStateQuery 不支持 ${action.type}")
        }
    }
}

/** 通知监听权限状态查询：以 enabled_notification_listeners 原值为准。 */
class NotificationListenerStateQuery : ActionStateQuery {
    override suspend fun query(action: Action, shell: ShellRunner): QueryResult {
        val component = action.componentClassName
            ?: return QueryResult.Unknown("通知监听动作缺少组件类名")
        val result = shell.exec("settings get secure enabled_notification_listeners", 15_000)
        if (!result.ok) {
            return QueryResult.Unknown("读取通知监听列表失败: ${result.stderr.trim().ifBlank { "exit=${result.exitCode}" }}")
        }
        val entries = ShellParsers.enabledListeners(result.stdout)
        val present = entries.any { it == "${
            action.targetPackageName
        }/$component" }
        return when (action.type) {
            ActionType.NOTIF_LISTENER_REVOKE ->
                if (!present) QueryResult.Satisfied else QueryResult.Unsatisfied
            ActionType.NOTIF_LISTENER_GRANT ->
                if (present) QueryResult.Satisfied else QueryResult.Unsatisfied
            else -> QueryResult.Unknown("NotificationListenerStateQuery 不支持 ${action.type}")
        }
    }
}
