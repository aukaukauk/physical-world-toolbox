package dev.toolbox.feature.noiserng

/**
 * 哈希输入里的一格：[source] 的第 [index] 块，长度和位置都固定。没采满、没通过检测的块按全零算，位置照样留着
 * （证明里的 `place` 和 `Action.mix`）。
 *
 * @property offset 从输入的第几位开始。
 * @property afterPress 只收按下「生成」以后的数据；别的块页面一打开就开始攒。
 */
class BlockSlot internal constructor(val source: NoiseSource, val index: Int, val offset: Int, val afterPress: Boolean) {
    val bytes: Int get() = source.blockBytes
}

/** 全部块的固定位置，按源的顺序一块接一块。 */
object BlockLayout {
    val slots: List<BlockSlot> = buildList {
        var offset = 0
        for (source in NoiseSource.entries) {
            repeat(source.blocks) { i ->
                add(BlockSlot(source, i, offset, afterPress = source.fast && i == source.blocks - 1))
                offset += source.blockBytes * 8
            }
        }
    }

    /** 输入一共多少位（证明里的 `n`）。 */
    val inputBits: Int = slots.last().let { it.offset + it.bytes * 8 }

    /** 种子要多少字节：`256 + n` 位。 */
    val seedBytes: Int = (ToeplitzHash.OUT_BITS + inputBits) / 8

    fun of(source: NoiseSource): List<BlockSlot> = slots.filter { it.source == source }
}
