package dev.toolbox.feature.inputtest

/** 一个键：键码、扫描码（0 表示没有）和系统名（键码未知时为空）。 */
data class KeyRecord(val code: Int, val scanCode: Int, val name: String)

/** 一条按键事件：[down] 为 true 是按下，false 是松开。[held] 是按下这个键时已经按着的键，先按的在前。 */
data class KeyLogEntry(val down: Boolean, val key: KeyRecord, val held: List<KeyRecord> = emptyList())

/**
 * 一台设备的按键统计。只在主线程用。
 *
 * - 键的身份：扫描码不为 0 时按扫描码，否则按键码。键码未知（`KEYCODE_UNKNOWN`）的几个键靠扫描码区分；
 *   方向键轴换算出来的方向键没有扫描码，按键码。
 * - [pressed]：现在按着的；[seen]：按第一次出现的顺序，最多 [maxSeen] 个；[maxSimultaneous]：同时按着最多几个；
 *   [log]：最近 [logSize] 条按下 / 松开，新的在前。
 * - 已经按着的键再来一次按下（长按的重复）不算；没记成按着的键松开不记（页面看不见时可能漏了按下）。
 */
class KeyTracker(private val maxSeen: Int = MAX_SEEN, private val logSize: Int = LOG_SIZE) {
    private val pressedKeys = LinkedHashMap<Long, KeyRecord>()
    private val seenKeys = LinkedHashMap<Long, KeyRecord>()
    private val logEntries = ArrayDeque<KeyLogEntry>()
    private val recentKeys = LinkedHashMap<Long, KeyRecord>()

    /** 按键快照的版本。方向键轴和实体键共用同一份记录。 */
    internal var revision = 0L
        private set

    var maxSimultaneous = 0
        private set

    val pressed: Collection<KeyRecord> get() = pressedKeys.values
    val seen: Collection<KeyRecord> get() = seenKeys.values

    /** 新的在前。 */
    val log: List<KeyLogEntry> get() = logEntries.toList()

    /** 最近按过的键，新的在前，同一个键只出现一次。 */
    val recent: List<KeyRecord> get() = recentKeys.values.reversed()

    fun down(code: Int, scanCode: Int, name: String) {
        val id = identity(code, scanCode)
        if (id in pressedKeys) return
        val key = KeyRecord(code, scanCode, name)
        val held = pressedKeys.values.toList()
        pressedKeys[id] = key
        if (id !in seenKeys && seenKeys.size < maxSeen) seenKeys[id] = key
        if (pressedKeys.size > maxSimultaneous) maxSimultaneous = pressedKeys.size
        recentKeys.remove(id)
        recentKeys[id] = key
        if (recentKeys.size > RECENT_SIZE) recentKeys.remove(recentKeys.keys.first())
        record(KeyLogEntry(down = true, key = key, held = held))
    }

    fun up(code: Int, scanCode: Int) {
        val key = pressedKeys.remove(identity(code, scanCode)) ?: return
        record(KeyLogEntry(down = false, key = key))
    }

    fun isPressed(code: Int): Boolean = pressedKeys.values.any { it.code == code }

    fun wasSeen(code: Int): Boolean = seenKeys.values.any { it.code == code }

    /** 页面看不见时调：松开事件可能丢，「正按着」一律清空。见过的键和最多同时按着的个数不动。 */
    fun clearPressed() {
        if (pressedKeys.isEmpty()) return
        revision++
        pressedKeys.clear()
    }

    /** 「清除按键记录」：忘掉按过的键、事件和最多同时按着的个数；还按着的键照旧算按着。 */
    fun clearHistory() {
        revision++
        seenKeys.clear()
        seenKeys.putAll(pressedKeys)
        logEntries.clear()
        recentKeys.clear()
        recentKeys.putAll(pressedKeys)
        maxSimultaneous = pressedKeys.size
    }

    private fun record(entry: KeyLogEntry) {
        revision++
        logEntries.addFirst(entry)
        while (logEntries.size > logSize) logEntries.removeLast()
    }

    companion object {
        /** 按过的键最多记几个：全尺寸键盘（104 / 108 键）加上多媒体键也放得下，挨个按一遍不会有键漏记。 */
        const val MAX_SEEN = 160
        const val LOG_SIZE = 12

        /** 「最近按键」只排一行，多了也放不下。 */
        const val RECENT_SIZE = 10

        private fun identity(code: Int, scanCode: Int): Long =
            if (scanCode != 0) (1L shl 32) or (scanCode.toLong() and 0xFFFF_FFFFL) else code.toLong()
    }
}
