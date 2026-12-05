package com.example.freeze.tile

import android.content.ComponentName
import android.service.quicksettings.TileService

/**
 * 三个槽位共用同一套磁贴生命周期逻辑。
 * 磁贴标题、图标、点击行为全部从本地配置读取，配置变更后调用 updateTile 刷新。
 */
abstract class BaseSlotTileService(private val slotId: Int) : TileService() {

    private fun componentName(): ComponentName = ComponentName(this, javaClass)

    override fun onStartListening() {
        super.onStartListening()
        TileSupport.refresh(this, slotId, componentName())
    }

    override fun onTileAdded() {
        super.onTileAdded()
        TileSupport.refresh(this, slotId, componentName())
    }

    override fun onClick() {
        super.onClick()
        TileSupport.onClick(this, slotId, componentName())
    }
}

class Tile1Service : BaseSlotTileService(1)
class Tile2Service : BaseSlotTileService(2)
class Tile3Service : BaseSlotTileService(3)
