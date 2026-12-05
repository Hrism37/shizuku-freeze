package com.example.freeze.data

import android.content.Context
import com.example.freeze.util.TimeFormat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class LogDirection { APPLY, RESTORE, INFO }

enum class LogResult { DONE, SKIPPED, FAILED, REJECTED, IGNORED }

data class OperationLog(
    val id: Long,
    val timeMillis: Long,
    val slotId: Int,
    val direction: LogDirection,
    val actionType: String,
    val target: String,
    val result: LogResult,
    val message: String
) {
    fun timeText(): String = TimeFormat.format(timeMillis)

    fun resultText(): String = when (result) {
        LogResult.DONE -> "成功"
        LogResult.SKIPPED -> "无需变更"
        LogResult.FAILED -> "失败"
        LogResult.REJECTED -> "被拦截"
        LogResult.IGNORED -> "忽略"
    }
}

/**
 * 全量本地操作日志。SharedPreferences 存 JSON 数组，最多保留 [MAX_ENTRIES] 条。
 * 自用工具规模下不需要数据库。
 */
class LogStore(context: Context) {

    private val prefs = context.getSharedPreferences("freeze_logs", Context.MODE_PRIVATE)

    private val _logs = MutableStateFlow(load())
    val logs: StateFlow<List<OperationLog>> = _logs.asStateFlow()

    @Synchronized
    fun add(
        slotId: Int,
        direction: LogDirection,
        actionType: String,
        target: String,
        result: LogResult,
        message: String
    ) {
        val entry = OperationLog(
            id = System.nanoTime(),
            timeMillis = System.currentTimeMillis(),
            slotId = slotId,
            direction = direction,
            actionType = actionType,
            target = target,
            result = result,
            message = message.take(600)
        )
        val next = (listOf(entry) + _logs.value).take(MAX_ENTRIES)
        _logs.value = next
        persist(next)
    }

    @Synchronized
    fun clear() {
        _logs.value = emptyList()
        prefs.edit().remove(KEY).apply()
    }

    /** 界面上每条 Action 显示"最近一次执行结果"。key = type|target|component。 */
    fun latestByAction(): Map<String, OperationLog> {
        val map = LinkedHashMap<String, OperationLog>()
        for (log in _logs.value) {
            if (log.actionType == "INFO") continue
            val key = log.actionType + "|" + log.target
            if (!map.containsKey(key)) map[key] = log
        }
        return map
    }

    private fun load(): List<OperationLog> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val o = array.optJSONObject(i) ?: continue
                    add(
                        OperationLog(
                            id = o.optLong("id"),
                            timeMillis = o.optLong("time"),
                            slotId = o.optInt("slot"),
                            direction = runCatching {
                                LogDirection.valueOf(o.optString("direction"))
                            }.getOrDefault(LogDirection.INFO),
                            actionType = o.optString("actionType"),
                            target = o.optString("target"),
                            result = runCatching {
                                LogResult.valueOf(o.optString("result"))
                            }.getOrDefault(LogResult.FAILED),
                            message = o.optString("message")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persist(logs: List<OperationLog>) {
        val array = JSONArray()
        for (log in logs) {
            array.put(
                JSONObject().apply {
                    put("id", log.id)
                    put("time", log.timeMillis)
                    put("slot", log.slotId)
                    put("direction", log.direction.name)
                    put("actionType", log.actionType)
                    put("target", log.target)
                    put("result", log.result.name)
                    put("message", log.message)
                }
            )
        }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    companion object {
        private const val KEY = "logs_json"
        private const val MAX_ENTRIES = 300
    }
}
