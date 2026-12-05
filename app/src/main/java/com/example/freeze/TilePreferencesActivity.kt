package com.example.freeze

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.example.freeze.tile.Tile1Service
import com.example.freeze.tile.Tile2Service
import com.example.freeze.tile.Tile3Service

/**
 * 系统长按快捷开关时通过 ACTION_QS_TILE_PREFERENCES 打开本页（受
 * BIND_QUICK_SETTINGS_TILE 保护）。
 *
 * 系统会通过 Intent.EXTRA_COMPONENT_NAME 告知是哪个 TileService 触发的，
 * 这里把对应槽位号转发给 MainActivity，让配置界面定位到该槽位。
 */
class TilePreferencesActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val component = readComponentName()
        val slotId = when (component?.className) {
            Tile1Service::class.java.name -> 1
            Tile2Service::class.java.name -> 2
            Tile3Service::class.java.name -> 3
            else -> null
        }
        val forward = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (slotId != null) putExtra(EXTRA_SLOT_ID, slotId)
        }
        startActivity(forward)
        finish()
    }

    @Suppress("DEPRECATION")
    private fun readComponentName(): ComponentName? {
        val intent = intent
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_COMPONENT_NAME)
        }
    }

    companion object {
        const val EXTRA_SLOT_ID = "extra_slot_id"
    }
}
