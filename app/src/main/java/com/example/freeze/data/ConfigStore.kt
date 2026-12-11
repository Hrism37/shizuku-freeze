package com.example.freeze.data

import android.content.Context
import com.example.freeze.model.AccessibilityDisableAction
import com.example.freeze.model.AccessibilityEnableAction
import com.example.freeze.model.Action
import com.example.freeze.model.AppConfig
import com.example.freeze.model.FreezeAppAction
import com.example.freeze.model.GrantNotificationListenerAction
import com.example.freeze.model.PresetProfiles
import com.example.freeze.model.RevokeNotificationListenerAction
import com.example.freeze.model.TileIcons
import com.example.freeze.model.TileProfile
import com.example.freeze.model.UnfreezeAppAction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * 本地配置存储（SharedPreferences + JSON）。
 * 导入/导出与内部持久化共用同一份序列化实现，保证格式一致、含 schemaVersion。
 */
class ConfigStore(context: Context) {

    private val prefs = context.getSharedPreferences("freeze_config", Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(loadOrDefault())
    val config: StateFlow<AppConfig> = _config.asStateFlow()

    fun profile(slotId: Int): TileProfile? = _config.value.profile(slotId)

    fun setRiskAcknowledged() {
        update { it.copy(riskAcknowledged = true) }
    }

    fun upsertProfile(profile: TileProfile) {
        update { it.withProfile(profile) }
    }

    /** 导出 JSON 文本（含版本号，供备份/剪贴板/文件）。 */
    fun exportJson(): String = toJson(_config.value)

    /**
     * 导入 JSON。返回 Result.success 表示已保存；失败时保持原配置不变。
     */
    fun importJson(text: String): Result<AppConfig> = runCatching {
        val config = fromJson(text)
        _config.value = config
        persist(config)
        config
    }

    @Synchronized
    private fun update(transform: (AppConfig) -> AppConfig) {
        val next = transform(_config.value)
        _config.value = next
        persist(next)
    }

    private fun persist(config: AppConfig) {
        prefs.edit().putString(KEY, toJson(config)).apply()
    }

    private fun loadOrDefault(): AppConfig {
        val raw = prefs.getString(KEY, null)
        if (raw == null) return PresetProfiles.defaultConfig()
        return runCatching { fromJson(raw) }.getOrElse { PresetProfiles.defaultConfig() }
    }

    companion object {
        private const val KEY = "config_json"

        fun toJson(config: AppConfig): String {
            val root = JSONObject()
            root.put("schemaVersion", config.schemaVersion)
            root.put("riskAcknowledged", config.riskAcknowledged)
            val profiles = JSONArray()
            for (profile in config.profiles) {
                profiles.put(profileToJson(profile))
            }
            root.put("profiles", profiles)
            return root.toString(2)
        }

        /**
         * 解析并做基本校验。调用方保证异常会转成 Result.failure。
         */
        fun fromJson(text: String): AppConfig {
            val root = JSONObject(text)
            val version = root.optInt("schemaVersion", AppConfig.SCHEMA_VERSION)
            require(version == AppConfig.SCHEMA_VERSION) {
                "配置版本 $version 不受支持（当前只支持 ${AppConfig.SCHEMA_VERSION}）"
            }
            val profilesJson = root.optJSONArray("profiles") ?: JSONArray()
            val parsed = ArrayList<TileProfile>()
            for (i in 0 until profilesJson.length()) {
                val o = profilesJson.optJSONObject(i) ?: continue
                val id = o.optInt("id", -1)
                if (id !in 1..3) continue
                val fallback = "冻结 $id"
                val name = TileProfile.sanitizeName(o.optString("name", fallback), fallback)
                val actions = ArrayList<Action>()
                val actionsJson = o.optJSONArray("actions") ?: JSONArray()
                for (j in 0 until actionsJson.length()) {
                    actionsJson.optJSONObject(j)?.let { actionFromJson(it) }?.let { actions.add(it) }
                }
                parsed.add(
                    TileProfile(
                        id = id,
                        name = name,
                        enabled = o.optBoolean("enabled", true),
                        iconKey = TileIcons.normalize(o.optString("iconKey")),
                        // 缺省 true：老配置导入后行为不变
                        autoRestoreOnSecondTap = o.optBoolean("autoRestoreOnSecondTap", true),
                        actions = actions
                    )
                )
            }
            // 保证三个槽位都存在，避免导入残缺配置后磁贴空白。
            val byId = parsed.associateBy { it.id }
            val complete = (1..3).map { id ->
                byId[id] ?: PresetProfiles.blankProfile(id, "冻结 $id", TileIcons.FREEZE)
            }
            return AppConfig(
                schemaVersion = AppConfig.SCHEMA_VERSION,
                riskAcknowledged = root.optBoolean("riskAcknowledged", false),
                profiles = complete
            )
        }

        private fun profileToJson(profile: TileProfile): JSONObject = JSONObject().apply {
            put("id", profile.id)
            put("name", profile.name)
            put("enabled", profile.enabled)
            put("iconKey", profile.iconKey)
            put("autoRestoreOnSecondTap", profile.autoRestoreOnSecondTap)
            val actions = JSONArray()
            for (action in profile.actions) actions.put(actionToJson(action))
            put("actions", actions)
        }

        private fun actionToJson(action: Action): JSONObject = JSONObject().apply {
            put("type", action.type.name)
            put("packageName", action.targetPackageName)
            action.componentClassName?.let { put("component", it) }
            if (action.note.isNotBlank()) put("note", action.note)
            if (action is FreezeAppAction) put("systemAppConfirmed", action.systemAppConfirmed)
            put("reverseOnSecondTap", action.reverseOnSecondTap)
        }

        private fun actionFromJson(o: JSONObject): Action? {
            val type = o.optString("type")
            val packageName = o.optString("packageName")
            val component = o.optString("component").ifBlank { null }
            val note = o.optString("note")
            val reverseOnSecondTap = o.optBoolean("reverseOnSecondTap", true)
            if (packageName.isBlank()) return null
            return when (type) {
                "FREEZE_APP" -> FreezeAppAction(
                    targetPackageName = packageName,
                    note = note,
                    systemAppConfirmed = o.optBoolean("systemAppConfirmed", false),
                    reverseOnSecondTap = reverseOnSecondTap
                )
                "UNFREEZE_APP" -> UnfreezeAppAction(packageName, note, reverseOnSecondTap)
                "NOTIF_LISTENER_REVOKE" ->
                    component?.let { RevokeNotificationListenerAction(packageName, it, note, reverseOnSecondTap) }
                "NOTIF_LISTENER_GRANT" ->
                    component?.let { GrantNotificationListenerAction(packageName, it, note, reverseOnSecondTap) }
                "ACCESSIBILITY_ENABLE" ->
                    component?.let { AccessibilityEnableAction(packageName, it, note, reverseOnSecondTap) }
                "ACCESSIBILITY_DISABLE" ->
                    component?.let { AccessibilityDisableAction(packageName, it, note, reverseOnSecondTap) }
                else -> null
            }
        }
    }
}
