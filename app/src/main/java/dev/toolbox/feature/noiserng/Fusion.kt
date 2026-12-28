package dev.toolbox.feature.noiserng

/**
 * 一次计算的每一步，页面照着画。数字和硬币才留；密码和密钥算完就丢，格子上不能画出它们。
 *
 * @property stages 依次倒进 0、1、2……个源以后的哈希，顺序是 [NoiseSource]，最后一个就是哈希。
 * @property key 密钥：哈希异或系统随机数。
 * @property flips 输入改 1 位时密钥会翻哪几位，随机挑的几个位置。
 */
class FusionTrace(val stages: List<Bits256>, val key: Bits256, val flips: List<Bits256>) {
    val hash: Bits256 get() = stages.last()
}

/** 密钥 = Toeplitz(种子, 各块) ⊕ 系统随机数。 */
object Fusion {
    /** 「改 1 位输入」备几个位置，点一次换一个。 */
    const val FLIPS = 8

    /**
     * @param blocks 进哈希的块；没列出来的按全零算。
     * @param secureBytes 系统安全随机数。最后才取：前面的数据都定了，没有东西能照着它来凑。
     */
    fun run(hash: ToeplitzHash, blocks: Map<BlockSlot, ByteArray>, secureBytes: (ByteArray) -> Unit): FusionTrace {
        val stages = ArrayList<Bits256>(NoiseSource.entries.size + 1)
        stages += Bits256.ZERO
        for (source in NoiseSource.entries) {
            stages += BlockLayout.of(source).fold(stages.last()) { acc, slot ->
                blocks[slot]?.let { acc xor hash.hash(it, slot.offset) } ?: acc
            }
        }
        val fresh = ByteArray(Bits256.BYTES + FLIPS * Int.SIZE_BYTES)
        secureBytes(fresh)
        val key = stages.last() xor Bits256.of(fresh)
        val flips = List(FLIPS) { i ->
            var v = 0
            for (k in 0 until Int.SIZE_BYTES) v = (v shl 8) or (fresh[Bits256.BYTES + i * Int.SIZE_BYTES + k].toInt() and 0xFF)
            hash.column(Math.floorMod(v, BlockLayout.inputBits))
        }
        fresh.fill(0)
        return FusionTrace(stages, key, flips)
    }
}
