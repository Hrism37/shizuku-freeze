package com.example.freeze

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.freeze.ui.AppRoot
import com.example.freeze.ui.FreezeTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val slotId = intent.slotId()
        setContent {
            FreezeTheme {
                AppRoot(
                    gateway = AppGraph.gateway,
                    configStore = AppGraph.configStore,
                    logStore = AppGraph.logStore,
                    catalog = AppGraph.catalog,
                    runner = AppGraph.runner,
                    initialSlotId = slotId
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 从长按磁贴再次进来时，带槽位号则重建界面定位到对应槽位。
        if (intent.slotId() != null) recreate()
    }

    private fun Intent.slotId(): Int? =
        getIntExtra(TilePreferencesActivity.EXTRA_SLOT_ID, 0).takeIf { it in 1..3 }
}
