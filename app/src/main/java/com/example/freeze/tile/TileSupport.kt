package com.example.freeze.tile

import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.example.freeze.AppGraph
import com.example.freeze.R
import com.example.freeze.engine.RunMode
import com.example.freeze.engine.SlotPhase
import com.example.freeze.model.TileIcons
import com.example.freeze.shell.GatewayState
import com.example.freeze.shell.describeGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 图标 key -> 内置 VectorDrawable。图标由配置决定，运行时通过 Tile.setIcon 更新。 */
fun tileIconRes(iconKey: String): Int = when (TileIcons.normalize(iconKey)) {
    TileIcons.RESTORE -> R.drawable.ic_tile_restore
    TileIcons.SHIELD -> R.drawable.ic_tile_shield
    else -> R.drawable.ic_tile_freeze
}

/**
 * 磁贴与执行引擎之间的桥。
 *
 * 约束（对应需求）：
 * - onClick 只做轻量读取 + 启动协程，尽快返回；
 * - 执行前检查 Shizuku；未就绪则不执行动作，磁贴置 STATE_UNAVAILABLE；
 * - 执行完成后用回读状态刷新磁贴。
 */
object TileSupport {

    fun refresh(service: TileService, slotId: Int, component: ComponentName) {
        val profile = AppGraph.configStore.profile(slotId)
        val tile = service.qsTile
        val gateway = AppGraph.gateway.state.value
        if (tile != null) {
            tile.label = profile?.name?.take(18) ?: "冻结 $slotId"
            tile.state = when {
                gateway !is GatewayState.Ready -> Tile.STATE_UNAVAILABLE
                profile == null || profile.actions.isEmpty() -> Tile.STATE_INACTIVE
                else -> Tile.STATE_INACTIVE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && profile != null) {
                tile.icon = Icon.createWithResource(service, tileIconRes(profile.iconKey))
            }
            tile.updateTile()
        }

        AppGraph.appScope.launch {
            val snapshot = runCatching { AppGraph.runner.snapshot(slotId) }.getOrNull() ?: return@launch
            withContext(Dispatchers.Main) {
                val liveTile = service.qsTile ?: run {
                    // 服务可能已被系统回收，让系统稍后重新回调 onStartListening。
                    runCatching { TileService.requestListeningState(service.applicationContext, component) }
                    return@withContext
                }
                liveTile.label = snapshot.profileName.take(18)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    liveTile.icon = Icon.createWithResource(
                        service,
                        tileIconRes(AppGraph.configStore.profile(slotId)?.iconKey ?: TileIcons.FREEZE)
                    )
                }
                liveTile.state = when {
                    !snapshot.gatewayReady -> Tile.STATE_UNAVAILABLE
                    snapshot.phase is SlotPhase.Applied -> Tile.STATE_ACTIVE
                    else -> Tile.STATE_INACTIVE
                }
                liveTile.updateTile()
            }
        }
    }

    fun onClick(service: TileService, slotId: Int, component: ComponentName) {
        val context = service.applicationContext
        val profile = AppGraph.configStore.profile(slotId)
        if (profile == null) {
            showToast(context, "槽位 $slotId 配置不存在")
            return
        }
        if (!profile.enabled) {
            showToast(context, "「${profile.name}」已停用，请先到应用内启用")
            return
        }
        if (profile.actions.isEmpty()) {
            showToast(context, "「${profile.name}」还没有配置动作")
            return
        }

        val gateway = AppGraph.gateway.state.value
        if (gateway !is GatewayState.Ready) {
            // 未就绪：不执行任何动作，直接给出可读提示并把磁贴置灰。
            runCatching {
                service.qsTile?.apply {
                    state = Tile.STATE_UNAVAILABLE
                    updateTile()
                }
            }
            showToast(context, describeGateway(gateway))
            AppGraph.appScope.launch { runCatching { AppGraph.gateway.refresh() } }
            return
        }

        // 只启动协程，立即返回；同一槽位并发由引擎的 tryLock 忽略。
        AppGraph.appScope.launch {
            val report = runCatching { AppGraph.runner.run(slotId, RunMode.AUTO) }
                .getOrElse { throwable ->
                    showToast(context, "执行异常: ${throwable.javaClass.simpleName}: ${throwable.message}")
                    runCatching { TileService.requestListeningState(context, component) }
                    return@launch
                }
            showToast(context, report.summary())
            runCatching { TileService.requestListeningState(context, component) }
        }
    }

    private fun showToast(context: Context, message: String) {
        AppGraph.appScope.launch {
            withContext(Dispatchers.Main) {
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
    }
}
