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
    /**
     * 再次点击磁贴时是否自动执行反向动作（恢复）。
     *
     * true（默认）：点一次生效，再点一次恢复，行为与最初需求一致；
     * false：每次点击都只执行"生效"，需要恢复请到应用内点「立即恢复」。
     *
     * 这个开关是给"一个磁贴只想当单向开关用"的场景准备的，避免误触把刚冻结的
     * 应用又放出来。默认 true 保持老用户的行为不变（导入旧配置时缺省即为 true）。
     */
    val autoRestoreOnSecondTap: Boolean = true,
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
