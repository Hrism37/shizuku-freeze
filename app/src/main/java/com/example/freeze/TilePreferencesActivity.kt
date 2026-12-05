package com.example.freeze

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * 系统长按快捷开关时通过 ACTION_QS_TILE_PREFERENCES 打开本页（受
 * BIND_QUICK_SETTINGS_TILE 保护），再转发给正常的配置界面。
 */
class TilePreferencesActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val forward = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtras(intent)
        }
        startActivity(forward)
        finish()
    }
}
