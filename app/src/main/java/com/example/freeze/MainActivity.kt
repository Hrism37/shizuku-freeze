package com.example.freeze

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.freeze.shell.GatewayState
import com.example.freeze.ui.FreezeTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            FreezeTheme {
                SelfTestScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelfTestScreen() {
    val gateway = AppGraph.gateway
    val state by gateway.state.collectAsStateWithLifecycle()
    var output by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) { gateway.refresh() }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Shizuku 通道自检") }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Shizuku 状态", style = MaterialTheme.typography.titleMedium)
            Text(state.describe(), style = MaterialTheme.typography.bodyLarge)

            Button(
                onClick = { gateway.requestPermissionIfPossible() },
                enabled = state is GatewayState.PermissionDenied,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("请求 Shizuku 授权")
            }

            Button(
                onClick = {
                    running = true
                    scope.launch {
                        val id = gateway.exec("id")
                        val pm = gateway.exec("pm list packages -d --user 0 | head -10")
                        output = buildString {
                            appendLine("== id  exit=${id.exitCode} timeout=${id.timedOut}")
                            appendLine(id.stdout.trim())
                            if (id.stderr.isNotBlank()) appendLine("stderr: ${id.stderr.trim()}")
                            appendLine()
                            appendLine("== pm list packages -d  exit=${pm.exitCode} timeout=${pm.timedOut}")
                            appendLine(pm.stdout.trim())
                            if (pm.stderr.isNotBlank()) appendLine("stderr: ${pm.stderr.trim()}")
                        }
                        running = false
                        gateway.refresh()
                    }
                },
                enabled = !running,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (running) "执行中…" else "以 shell 身份运行自检")
            }

            Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = output.ifEmpty { "点上面的按钮，以 shell 身份执行 id / pm 命令。" },
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
    }
}

private fun GatewayState.describe(): String = when (this) {
    is GatewayState.NotInstalled -> "未检测到 Shizuku/Sui，请先安装并激活 Shizuku"
    is GatewayState.NotRunning -> "Shizuku 未运行（无线调试重启后需在 Shizuku 里重新激活）"
    is GatewayState.PermissionDenied -> "Shizuku 已运行，但本应用尚未获得授权"
    is GatewayState.Ready -> "已连接（Shizuku API v$version）"
}
