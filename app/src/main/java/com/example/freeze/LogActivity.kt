package com.example.freeze

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.freeze.ui.FreezeTheme
import com.example.freeze.ui.LogScreen

class LogActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            FreezeTheme {
                LogScreen(onBack = { finish() })
            }
        }
    }
}
