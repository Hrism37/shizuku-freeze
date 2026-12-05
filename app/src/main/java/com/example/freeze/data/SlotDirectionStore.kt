package com.example.freeze.data

import android.content.Context

/**
 * 记录每个槽位"上一次成功执行的方向"。
 *
 * 为什么需要它：磁贴的 AUTO 模式原先只看回读状态（evaluate 的 allSatisfied）来决定
 * 这次该"生效"还是"恢复"。但回读并不总是可靠——通知监听/无障碍的状态查询只要有一条
 * 读不准就返回 Unknown，allSatisfied 立刻变 false，于是无论点多少次都判定为"还没生效"，
 * 永远执行 APPLY，表现就是"再次点击无法恢复"。
 *
 * 因此把方向记下来：只要上一次确实成功执行过 APPLY，下一次点击就是 RESTORE，
 * 与回读结果解耦。回读仅在"没有历史记录"时作为兜底判据。
 */
class SlotDirectionStore(context: Context) {

    private val prefs = context.getSharedPreferences("freeze_slot_direction", Context.MODE_PRIVATE)

    enum class Direction { APPLY, RESTORE }

    fun last(slotId: Int): Direction? {
        val raw = prefs.getString(key(slotId), null) ?: return null
        return runCatching { Direction.valueOf(raw) }.getOrNull()
    }

    fun put(slotId: Int, direction: Direction) {
        prefs.edit().putString(key(slotId), direction.name).apply()
    }

    fun clear(slotId: Int) {
        prefs.edit().remove(key(slotId)).apply()
    }

    private fun key(slotId: Int): String = "slot_$slotId"
}
