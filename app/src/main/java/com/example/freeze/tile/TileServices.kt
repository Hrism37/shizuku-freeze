package com.example.freeze.tile

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.example.freeze.R

/**
 * 三个槽位共用同一套磁贴生命周期逻辑；阶段三接入配置与执行引擎，
 * 现在先保证清单声明、label/状态刷新链路可编译、可部署验证。
 */
abstract class BaseSlotTileService(private val slotId: Int) : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        tile.label = getString(labelRes())
        tile.state = Tile.STATE_INACTIVE
        tile.updateTile()
    }

    override fun onClick() {
        Toast.makeText(this, getString(R.string.tile_stub_click), Toast.LENGTH_SHORT).show()
    }

    protected fun slot(): Int = slotId

    protected abstract fun labelRes(): Int

    protected abstract fun iconRes(): Int
}

class Tile1Service : BaseSlotTileService(1) {
    override fun labelRes(): Int = R.string.tile1_default_label
    override fun iconRes(): Int = R.drawable.ic_tile_freeze
}

class Tile2Service : BaseSlotTileService(2) {
    override fun labelRes(): Int = R.string.tile2_default_label
    override fun iconRes(): Int = R.drawable.ic_tile_restore
}

class Tile3Service : BaseSlotTileService(3) {
    override fun labelRes(): Int = R.string.tile3_default_label
    override fun iconRes(): Int = R.drawable.ic_tile_shield
}
