package com.example.freeze.ui

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.freeze.LogActivity
import com.example.freeze.data.AppCatalog
import com.example.freeze.data.ConfigStore
import com.example.freeze.data.LogStore
import com.example.freeze.data.OperationLog
import com.example.freeze.engine.ProfileRunner
import com.example.freeze.engine.RunMode
import com.example.freeze.model.Action
import com.example.freeze.model.ActionType
import com.example.freeze.model.TileIcons
import com.example.freeze.model.TileProfile
import com.example.freeze.model.withReverseOnSecondTap
import com.example.freeze.shell.ShizukuShellGateway
import com.example.freeze.shell.describeGateway
import com.example.freeze.tile.Tile1Service
import com.example.freeze.tile.Tile2Service
import com.example.freeze.tile.Tile3Service
import com.example.freeze.tile.tileIconRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executor

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(
    gateway: ShizukuShellGateway,
    configStore: ConfigStore,
    logStore: LogStore,
    catalog: AppCatalog,
    runner: ProfileRunner,
    initialSlotId: Int? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val config by configStore.config.collectAsStateWithLifecycle()
    val gatewayState by gateway.state.collectAsStateWithLifecycle()
    val runningSlots by runner.runningSlots.collectAsStateWithLifecycle()
    val logs by logStore.logs.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var addingSlot by remember { mutableStateOf<Int?>(null) }
    var highlightedSlot by remember { mutableStateOf(initialSlotId) }

    LaunchedEffect(Unit) { runCatching { gateway.refresh() } }

    fun showMessage(message: String) {
        scope.launch { snackbar.showSnackbar(message) }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val json = configStore.exportJson()
                    context.contentResolver.openOutputStream(uri)?.use { output ->
                        output.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("无法打开输出文件")
                }
            }
            showMessage(if (result.isSuccess) "配置已导出" else "导出失败：${result.exceptionOrNull()?.message}")
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("无法打开输入文件")
                }
            }
            text.onSuccess { json ->
                configStore.importJson(json)
                    .onSuccess { showMessage("配置已导入") }
                    .onFailure { showMessage("导入失败：${it.message}") }
            }.onFailure { showMessage("读取失败：${it.message}") }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("冻结开关") },
                actions = {
                    TextButton(onClick = {
                        context.startActivity(Intent(context, LogActivity::class.java))
                    }) { Text("日志") }
                    TextButton(onClick = { exportLauncher.launch("freeze-config.json") }) { Text("导出") }
                    TextButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/*")) }) { Text("导入") }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ShizukuCard(
                state = gatewayState,
                describe = describeGateway(gatewayState),
                detail = gateway.lastErrorText,
                onRefresh = { scope.launch { runCatching { gateway.refresh() } } }
            )

            AddTileCard(
                profiles = config.profiles,
                onRequestAdd = {
                    addTiles(context, config.profiles) { message ->
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    }
                }
            )

            config.profiles.sortedBy { it.id }.forEach { profile ->
                ProfileCard(
                    profile = profile,
                    running = profile.id in runningSlots,
                    latest = logStore.latestByAction(),
                    highlighted = highlightedSlot == profile.id,
                    onProfileChange = { configStore.upsertProfile(it) },
                    onAddAction = { addingSlot = profile.id },
                    onRun = { mode ->
                        scope.launch {
                            val report = runCatching { runner.runNow(profile.id, mode) }
                                .getOrElse { throwable ->
                                    showMessage("执行异常：${throwable.javaClass.simpleName}: ${throwable.message}")
                                    return@launch
                                }
                            showMessage(report.summary())
                            if (highlightedSlot == null) highlightedSlot = profile.id
                        }
                    }
                )
            }

            Text(
                "长按控制中心的磁贴可直接打开本界面。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.size(24.dp))
        }
    }

    if (!config.riskAcknowledged) {
        AlertDialog(
            onDismissRequest = { /* 必须确认后才能使用 */ },
            title = { Text("使用前风险说明") },
            text = {
                Text(
                    "这是一个自用工具，通过 Shizuku 以 shell 身份执行冻结/恢复与通知监听权限变更。\n\n" +
                        "· 误冻结应用/系统组件可能导致功能异常，需要按 README 手动恢复；\n" +
                        "· 通知监听权限的增删会直接改系统设置，操作前请确认目标；\n" +
                        "· 所有特权操作都依赖 Shizuku 已激活；本应用不再做应用内授权，若 Shizuku 拒绝调用，请到 Shizuku 应用里授权本应用。\n\n" +
                        "继续使用即表示你理解以上风险。"
                )
            },
            confirmButton = {
                TextButton(onClick = { configStore.setRiskAcknowledged() }) { Text("我已了解风险") }
            }
        )
    }

    addingSlot?.let { slotId ->
        AddActionDialog(
            catalog = catalog,
            onDismiss = { addingSlot = null },
            onAdd = { action ->
                configStore.profile(slotId)?.let { profile ->
                    configStore.upsertProfile(profile.copy(actions = profile.actions + action))
                }
                addingSlot = null
            }
        )
    }
}

/** 动画统一用短时长 + 减速曲线：够顺滑，但不会让人等。 */
private const val QUICK_MS = 150
private const val SOFT_MS = 180

@Composable
private fun ShizukuCard(
    state: com.example.freeze.shell.GatewayState,
    describe: String,
    detail: String?,
    onRefresh: () -> Unit
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Shizuku 状态", style = MaterialTheme.typography.titleMedium)
            Crossfade(
                targetState = describe,
                animationSpec = tween(QUICK_MS, easing = FastOutSlowInEasing),
                label = "shizuku-state"
            ) { text ->
                Text(text, style = MaterialTheme.typography.bodyLarge)
            }
            // 原始错误直接摊开给用户看，便于判断到底是没装、没启动还是被拒；
            // 这些信息在本机自用场景下没有泄露风险，比猜更有用。
            val errorText = detail?.takeIf {
                it.isNotBlank() && state !is com.example.freeze.shell.GatewayState.Ready
            }
            AnimatedVisibility(
                visible = errorText != null,
                enter = fadeIn(tween(QUICK_MS, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(QUICK_MS, easing = FastOutSlowInEasing))
            ) {
                Text(
                    "原始错误：${errorText.orEmpty()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onRefresh) { Text("重新检测") }
            }
            Text(
                "重启后需要重新激活 Shizuku。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AddTileCard(profiles: List<TileProfile>, onRequestAdd: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("控制中心磁贴", style = MaterialTheme.typography.titleMedium)
            Text(
                "3 个槽位，各绑定一组动作。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            profiles.sortedBy { it.id }.forEach { profile ->
                Text("· 槽位 ${profile.id}：${profile.name.ifBlank { "未命名" }}", style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = onRequestAdd) { Text("添加到控制中心") }
            Text(
                "厂商系统可能忽略此请求，届时请下拉控制中心 → 编辑 → 手动拖动。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileCard(
    profile: TileProfile,
    running: Boolean,
    latest: Map<String, OperationLog>,
    highlighted: Boolean,
    onProfileChange: (TileProfile) -> Unit,
    onAddAction: () -> Unit,
    onRun: (RunMode) -> Unit
) {
    Card(Modifier.fillMaxWidth().animateContentSize(tween(SOFT_MS, easing = FastOutSlowInEasing))) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val titleColor by animateColorAsState(
                    targetValue = if (highlighted) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface,
                    animationSpec = tween(SOFT_MS, easing = FastOutSlowInEasing),
                    label = "slot-title"
                )
                Text(
                    if (highlighted) "槽位 ${profile.id}（当前）" else "槽位 ${profile.id}",
                    style = MaterialTheme.typography.titleMedium,
                    color = titleColor,
                    modifier = Modifier.weight(1f)
                )
                Text(if (profile.enabled) "已启用" else "已停用", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = profile.enabled,
                    onCheckedChange = { onProfileChange(profile.copy(enabled = it)) }
                )
            }

            var name by remember(profile.id) { mutableStateOf(profile.name) }
            OutlinedTextField(
                value = name,
                onValueChange = { value ->
                    name = value.take(TileProfile.MAX_NAME_LENGTH)
                    onProfileChange(profile.copy(name = name))
                },
                label = { Text("磁贴名称（≤18 字）") },
                supportingText = { Text("${name.length}/${TileProfile.MAX_NAME_LENGTH}") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("图标", style = MaterialTheme.typography.bodySmall)
                iconChoices.forEach { (key, label) ->
                    FilterChip(
                        selected = profile.iconKey == key,
                        onClick = { onProfileChange(profile.copy(iconKey = key)) },
                        label = { Text(label, style = MaterialTheme.typography.bodySmall) }
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("再次点击自动恢复", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(
                    checked = profile.autoRestoreOnSecondTap,
                    onCheckedChange = {
                        onProfileChange(profile.copy(autoRestoreOnSecondTap = it))
                    }
                )
            }

            Text("动作", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (profile.actions.isEmpty()) {
                Text("点下方添加。", style = MaterialTheme.typography.bodySmall)
            }

            profile.actions.forEachIndexed { index, action ->
                AnimatedActionRow(rowKey = latestKey(action)) {
                    ActionRow(
                        index = index,
                        action = action,
                        lastLog = latest[latestKey(action)],
                        canMoveUp = index > 0,
                        canMoveDown = index < profile.actions.lastIndex,
                        onMoveUp = {
                            val list = profile.actions.toMutableList()
                            if (index > 0) {
                                list.add(index - 1, list.removeAt(index))
                                onProfileChange(profile.copy(actions = list))
                            }
                        },
                        onMoveDown = {
                            val list = profile.actions.toMutableList()
                            if (index < list.lastIndex) {
                                list.add(index + 1, list.removeAt(index))
                                onProfileChange(profile.copy(actions = list))
                            }
                        },
                        onDelete = {
                            val list = profile.actions.toMutableList()
                            if (index in list.indices) list.removeAt(index)
                            onProfileChange(profile.copy(actions = list))
                        },
                        onToggleReverse = { checked ->
                            val list = profile.actions.toMutableList()
                            if (index in list.indices) {
                                list[index] = list[index].withReverseOnSecondTap(checked)
                                onProfileChange(profile.copy(actions = list))
                            }
                        }
                    )
                }
                if (index != profile.actions.lastIndex) HorizontalDivider()
            }

            OutlinedButton(onClick = onAddAction, modifier = Modifier.fillMaxWidth()) { Text("+ 添加动作") }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = { onRun(RunMode.APPLY) },
                    enabled = !running && profile.actions.isNotEmpty()
                ) { Text("立即执行") }
                Button(
                    onClick = { onRun(RunMode.RESTORE) },
                    enabled = !running && profile.actions.isNotEmpty()
                ) { Text("立即恢复") }
                AnimatedVisibility(
                    visible = running,
                    enter = fadeIn(tween(QUICK_MS, easing = FastOutSlowInEasing)) +
                        expandHorizontally(tween(SOFT_MS, easing = FastOutSlowInEasing)),
                    exit = fadeOut(tween(QUICK_MS, easing = FastOutSlowInEasing)) +
                        shrinkHorizontally(tween(QUICK_MS, easing = FastOutSlowInEasing))
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("执行中…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

/**
 * 动作行的进场动画：首次出现时淡入。
 * 用动作内容作为 remember 的 key，所以单纯上下移动不会重播动画，
 * 只有真正新增动作时才播一次，150ms 以内结束。
 */
@Composable
private fun AnimatedActionRow(rowKey: String, content: @Composable () -> Unit) {
    var shown by remember(rowKey) { mutableStateOf(false) }
    LaunchedEffect(rowKey) { shown = true }
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(QUICK_MS, easing = FastOutSlowInEasing),
        label = "action-row-alpha"
    )
    Column(Modifier.alpha(alpha).animateContentSize(tween(SOFT_MS, easing = FastOutSlowInEasing))) { content() }
}

@Composable
private fun ActionRow(
    index: Int,
    action: Action,
    lastLog: OperationLog?,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit,
    onToggleReverse: (Boolean) -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${index + 1}. ${action.type.label}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Checkbox(
                checked = action.reverseOnSecondTap,
                onCheckedChange = onToggleReverse
            )
            TextButton(onClick = onMoveUp, enabled = canMoveUp) { Text("↑") }
            TextButton(onClick = onMoveDown, enabled = canMoveDown) { Text("↓") }
            TextButton(onClick = onDelete) { Text("删除") }
        }
        Text(
            action.componentClassName?.let { "${action.targetPackageName} / $it" }
                ?: action.targetPackageName,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        val logText = if (lastLog == null) "尚未执行"
        else "最近：${lastLog.timeText()} ${lastLog.resultText()} ${lastLog.message}"
        Crossfade(
            targetState = logText,
            animationSpec = tween(QUICK_MS, easing = FastOutSlowInEasing),
            label = "action-log"
        ) { text ->
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** 与 LogStore.latestByAction 的 key 规则保持一致。 */
private fun latestKey(action: Action): String {
    val target = action.componentClassName?.let { "${action.targetPackageName}/$it" }
        ?: action.targetPackageName
    return action.type.name + "|" + target
}

private val iconChoices = listOf(
    TileIcons.FREEZE to "雪花",
    TileIcons.RESTORE to "恢复",
    TileIcons.SHIELD to "盾牌"
)

/**
 * Android 13+ 通过 StatusBarManager.requestAddTileService 请求添加 3 个磁贴。
 * 低版本或厂商忽略请求时提示手动添加。
 */
private fun addTiles(context: Context, profiles: List<TileProfile>, onResult: (String) -> Unit) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        onResult("Android 12 及以下请手动添加：下拉控制中心 → 点编辑 → 把「冻结开关」磁贴拖入")
        return
    }
    val manager = context.getSystemService(StatusBarManager::class.java)
    if (manager == null) {
        onResult("当前系统不提供添加磁贴接口，请下拉控制中心 → 编辑 → 手动拖动磁贴")
        return
    }
    val handler = Handler(Looper.getMainLooper())
    val executor = Executor { command -> handler.post(command) }
    val results = mutableListOf<String>()
    var remaining = 3
    for (id in 1..3) {
        val profile = profiles.firstOrNull { it.id == id }
        val serviceClass = when (id) {
            1 -> Tile1Service::class.java
            2 -> Tile2Service::class.java
            else -> Tile3Service::class.java
        }
        val component = ComponentName(context.packageName, serviceClass.name)
        val appName = profile?.name?.take(18)?.ifBlank { "冻结 $id" } ?: "冻结 $id"
        val icon = Icon.createWithResource(context, tileIconRes(profile?.iconKey ?: TileIcons.FREEZE))
        try {
            manager.requestAddTileService(component, appName, icon, executor) { result ->
                val text = when (result) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "已添加"
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "已存在"
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "未添加"
                    else -> "失败($result)"
                }
                synchronized(results) { results.add("槽位$id:$text") }
                remaining--
                if (remaining == 0) {
                    synchronized(results) {
                        onResult(
                            "磁贴处理结果：${results.joinToString("，")}。" +
                                "若未添加，请下拉控制中心 → 编辑 → 手动拖动。"
                        )
                    }
                }
            }
        } catch (throwable: Throwable) {
            onResult("添加磁贴失败：${throwable.javaClass.simpleName}: ${throwable.message}。请手动添加。")
            return
        }
    }
}
