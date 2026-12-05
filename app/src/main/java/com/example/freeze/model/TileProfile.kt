package com.example.freeze.model

/** 槽位磁贴的图标选择；三套内置图标见 tile/TileIcons.kt。 */
object TileIcons {
    const val FREEZE = "freeze"
    const val RESTORE = "restore"
    const val SHIELD = "shield"

    fun normalize(key: String?): String = when (key) {
        RESTORE -> RESTORE
        SHIELD -> SHIELD
        else -> FREEZE
    }
}

/**
 * 一个磁贴槽位绑定的动作组合。
 * id 固定 1..3，与三个 TileService 一一对应。
 */
data class TileProfile(
    val id: Int,
    val name: String,
    val enabled: Boolean = true,
    /** 图标 key：freeze / restore / shield，运行时映射到 VectorDrawable。 */
    val iconKey: String = TileIcons.FREEZE,
    val actions: List<Action> = emptyList()
) {
    companion object {
        const val MAX_NAME_LENGTH = 18

        fun sanitizeName(raw: String, fallback: String): String {
            val trimmed = raw.trim().take(MAX_NAME_LENGTH)
            return trimmed.ifEmpty { fallback }
        }
    }
}
