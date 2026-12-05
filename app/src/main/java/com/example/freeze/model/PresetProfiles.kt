package com.example.freeze.model

/**
 * 默认配置与"预置组合"数据结构。
 *
 * 按需求：默认组合只用占位（空 actions），不猜任何厂商应用包名。
 * 以后想预置真实组合时，在 [presetTemplates] 里按示例填写即可，
 * 不会被默认配置启用（避免用户设备上冻结不存在的包）。
 */
object PresetProfiles {

    fun defaultConfig(): AppConfig = AppConfig(
        riskAcknowledged = false,
        profiles = listOf(
            blankProfile(1, "冻结 1", TileIcons.FREEZE),
            blankProfile(2, "冻结 2", TileIcons.RESTORE),
            blankProfile(3, "冻结 3", TileIcons.SHIELD)
        )
    )

    fun blankProfile(id: Int, name: String, iconKey: String): TileProfile = TileProfile(
        id = id,
        name = TileProfile.sanitizeName(name, "冻结 $id"),
        enabled = true,
        iconKey = TileIcons.normalize(iconKey),
        actions = emptyList()
    )

    /**
     * 预置组合模板：仅供后续手填真实目标，默认不写入配置。
     *
     * 示例（不要直接启用）：
     * listOf(
     *     FreezeAppAction(targetPackageName = "com.example.target1"),
     *     RevokeNotificationListenerAction(
     *         targetPackageName = "com.example.target2",
     *         componentClassName = "com.example.target2.NotificationListener"
     *     )
     * )
     */
    data class PresetTemplate(
        val name: String,
        val description: String,
        val actions: List<Action>
    )

    fun presetTemplates(): List<PresetTemplate> = emptyList()
}
