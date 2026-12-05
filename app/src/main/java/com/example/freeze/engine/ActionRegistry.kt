package com.example.freeze.engine

import com.example.freeze.model.Action
import com.example.freeze.model.ActionType

/**
 * 动作类型 -> 状态查询器/执行器的注册表。
 * 预留扩展点：以后加 AppOps 动作时，在 queries/executors 里补一行即可，
 * 引擎、磁贴、界面都不需要改。
 */
class ActionRegistry {

    private val queries: Map<ActionType, ActionStateQuery> = mapOf(
        ActionType.FREEZE_APP to FreezeStateQuery(),
        ActionType.UNFREEZE_APP to FreezeStateQuery(),
        ActionType.NOTIF_LISTENER_REVOKE to NotificationListenerStateQuery(),
        ActionType.NOTIF_LISTENER_GRANT to NotificationListenerStateQuery(),
        ActionType.ACCESSIBILITY_ENABLE to AccessibilityStateQuery(),
        ActionType.ACCESSIBILITY_DISABLE to AccessibilityStateQuery()
    )

    private val executors: Map<ActionType, ActionExecutor> = mapOf(
        ActionType.FREEZE_APP to FreezeExecutor(),
        ActionType.UNFREEZE_APP to FreezeExecutor(),
        ActionType.NOTIF_LISTENER_REVOKE to NotificationListenerExecutor(),
        ActionType.NOTIF_LISTENER_GRANT to NotificationListenerExecutor(),
        ActionType.ACCESSIBILITY_ENABLE to AccessibilityExecutor(),
        ActionType.ACCESSIBILITY_DISABLE to AccessibilityExecutor()
    )

    fun query(action: Action): ActionStateQuery =
        queries[action.type] ?: error("动作类型 ${action.type} 未注册状态查询器")

    fun executor(action: Action): ActionExecutor =
        executors[action.type] ?: error("动作类型 ${action.type} 未注册执行器")
}
