package com.example.freeze.model

/**
 * 全量本地配置。schemaVersion 用于导入导出兼容；当前只有 1。
 */
data class AppConfig(
    val schemaVersion: Int = SCHEMA_VERSION,
    /** 首次进入的风险说明是否已确认。 */
    val riskAcknowledged: Boolean = false,
    val profiles: List<TileProfile>
) {
    fun profile(id: Int): TileProfile? = profiles.firstOrNull { it.id == id }

    fun withProfile(profile: TileProfile): AppConfig =
        copy(profiles = profiles.map { if (it.id == profile.id) profile else it })

    companion object {
        const val SCHEMA_VERSION = 1
    }
}
