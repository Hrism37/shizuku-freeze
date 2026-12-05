package com.example.freeze.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.freeze.core.SafetyGuard
import com.example.freeze.data.AppCatalog
import com.example.freeze.data.InstalledApp
import com.example.freeze.data.ServiceComponent
import com.example.freeze.model.AccessibilityDisableAction
import com.example.freeze.model.AccessibilityEnableAction
import com.example.freeze.model.Action
import com.example.freeze.model.ActionType
import com.example.freeze.model.FreezeAppAction
import com.example.freeze.model.GrantNotificationListenerAction
import com.example.freeze.model.RevokeNotificationListenerAction
import com.example.freeze.model.UnfreezeAppAction
import kotlinx.coroutines.launch

private enum class AddStep { TYPE, APP, COMPONENT }

/**
 * 添加动作向导：选类型 -> 选应用 ->（通知监听类）选组件。
 * 查询不到 NotificationListenerService 时明确报错，绝不静默添加一条假动作。
 */
@Composable
fun AddActionDialog(
    catalog: AppCatalog,
    onDismiss: () -> Unit,
    onAdd: (Action) -> Unit
) {
    var step by remember { mutableStateOf(AddStep.TYPE) }
    var type by remember { mutableStateOf<ActionType?>(null) }
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    var query by remember { mutableStateOf("") }
    var chosenApp by remember { mutableStateOf<InstalledApp?>(null) }
    var components by remember { mutableStateOf<List<ServiceComponent>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingSystemApp by remember { mutableStateOf<InstalledApp?>(null) }
    val scope = rememberCoroutineScope()

    fun pickApp(app: InstalledApp) {
        val actionType = type ?: return
        error = null
        when (actionType) {
            ActionType.FREEZE_APP -> when (val decision = SafetyGuard.checkFreeze(app.packageName, app.isSystem)) {
                is SafetyGuard.FreezeDecision.Blocked -> error = decision.reason
                is SafetyGuard.FreezeDecision.RequireConfirm -> pendingSystemApp = app
                is SafetyGuard.FreezeDecision.Allow -> onAdd(FreezeAppAction(app.packageName))
            }

            ActionType.UNFREEZE_APP -> onAdd(UnfreezeAppAction(app.packageName))

            ActionType.NOTIF_LISTENER_REVOKE, ActionType.NOTIF_LISTENER_GRANT,
            ActionType.ACCESSIBILITY_ENABLE, ActionType.ACCESSIBILITY_DISABLE -> {
                chosenApp = app
                loading = true
                val accessibility = actionType.isAccessibilityAction
                scope.launch {
                    val list = runCatching {
                        if (accessibility) {
                            catalog.accessibilityComponents(app.packageName)
                        } else {
                            catalog.listenerComponents(app.packageName)
                        }
                    }.getOrDefault(emptyList())
                    loading = false
                    if (list.isEmpty()) {
                        error = if (accessibility) {
                            "该应用未声明无障碍服务（${app.label} / ${app.packageName}），无法添加此动作。"
                        } else {
                            "该应用未声明通知监听服务（${app.label} / ${app.packageName}），无法添加此动作。"
                        }
                    } else {
                        components = list
                        step = AddStep.COMPONENT
                    }
                }
            }
        }
    }

    LaunchedEffect(step) {
        if (step == AddStep.APP && apps == null) {
            loading = true
            apps = runCatching { catalog.installedApps() }.getOrDefault(emptyList())
            loading = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                when (step) {
                    AddStep.TYPE -> "选择动作类型"
                    AddStep.APP -> "选择目标应用"
                    AddStep.COMPONENT ->
                        if (type?.isAccessibilityAction == true) "选择无障碍服务" else "选择通知监听服务"
                }
            )
        },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 430.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                when (step) {
                    AddStep.TYPE -> ActionType.entries.forEach { candidate ->
                        Column(
                            Modifier.fillMaxWidth().clickable {
                                type = candidate
                                step = AddStep.APP
                            }.padding(vertical = 8.dp)
                        ) {
                            Text(candidate.label, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                typeDescription(candidate),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        HorizontalDivider()
                    }

                    AddStep.APP -> {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            label = { Text("搜索应用名或包名") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (loading && apps == null) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                                CircularProgressIndicator(Modifier.padding(16.dp))
                            }
                        }
                        val filtered = (apps ?: emptyList()).filter {
                            query.isBlank() ||
                                it.label.contains(query, ignoreCase = true) ||
                                it.packageName.contains(query, ignoreCase = true)
                        }
                        LazyColumn(Modifier.fillMaxWidth()) {
                            items(filtered.take(300), key = { it.packageName }) { app ->
                                Column(
                                    Modifier.fillMaxWidth().clickable { pickApp(app) }
                                        .padding(vertical = 8.dp)
                                ) {
                                    Text(
                                        app.label + if (app.isSystem) "（系统应用）" else "",
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                    Text(
                                        app.packageName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                HorizontalDivider()
                            }
                        }
                    }

                    AddStep.COMPONENT -> {
                        if (loading) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                                CircularProgressIndicator(Modifier.padding(16.dp))
                            }
                        }
                        val selectedType = type
                        LazyColumn(Modifier.fillMaxWidth()) {
                            items(components, key = { it.className }) { component ->
                                Column(
                                    Modifier.fillMaxWidth().clickable {
                                        when (selectedType) {
                                            ActionType.NOTIF_LISTENER_REVOKE ->
                                                onAdd(
                                                    RevokeNotificationListenerAction(
                                                        component.packageName,
                                                        component.className
                                                    )
                                                )
                                            ActionType.NOTIF_LISTENER_GRANT ->
                                                onAdd(
                                                    GrantNotificationListenerAction(
                                                        component.packageName,
                                                        component.className
                                                    )
                                                )
                                            ActionType.ACCESSIBILITY_ENABLE ->
                                                onAdd(
                                                    AccessibilityEnableAction(
                                                        component.packageName,
                                                        component.className
                                                    )
                                                )
                                            ActionType.ACCESSIBILITY_DISABLE ->
                                                onAdd(
                                                    AccessibilityDisableAction(
                                                        component.packageName,
                                                        component.className
                                                    )
                                                )
                                            else -> Unit
                                        }
                                    }.padding(vertical = 8.dp)
                                ) {
                                    Text(component.label, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        component.flattened,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (step != AddStep.TYPE) {
                TextButton(onClick = {
                    error = null
                    if (step == AddStep.COMPONENT) step = AddStep.APP else step = AddStep.TYPE
                }) { Text("上一步") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )

    val systemApp = pendingSystemApp
    if (systemApp != null) {
        AlertDialog(
            onDismissRequest = { pendingSystemApp = null },
            title = { Text("系统应用二次确认") },
            text = {
                Text(
                    "「${systemApp.label}」（${systemApp.packageName}）是系统预装应用。" +
                        "冻结后可能导致系统功能异常，需要手动恢复（README 中有 adb / pm 恢复方法）。确定要冻结吗？"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingSystemApp = null
                    onAdd(FreezeAppAction(systemApp.packageName, systemAppConfirmed = true))
                }) { Text("我理解风险，继续") }
            },
            dismissButton = {
                TextButton(onClick = { pendingSystemApp = null }) { Text("取消") }
            }
        )
    }
}

private fun typeDescription(type: ActionType): String = when (type) {
    ActionType.FREEZE_APP -> "把应用设为禁用（COMPONENT_ENABLED_STATE_DISABLED_USER）"
    ActionType.UNFREEZE_APP -> "把应用恢复为默认状态（COMPONENT_ENABLED_STATE_DEFAULT）"
    ActionType.NOTIF_LISTENER_REVOKE -> "从系统通知使用权列表中移除该应用的某个监听服务"
    ActionType.NOTIF_LISTENER_GRANT -> "把该应用的某个监听服务加进系统通知使用权列表"
    ActionType.ACCESSIBILITY_ENABLE ->
        "把该应用的无障碍服务加入系统 enabled_accessibility_services 并打开总开关（其它服务保留）"
    ActionType.ACCESSIBILITY_DISABLE ->
        "只从 enabled_accessibility_services 移除该应用的无障碍服务；删空时才关闭总开关"
}
