package dev.toolbox.feature.noiserng

/** 密钥 = Toeplitz(种子, 各块) ⊕ 系统随机数。 */
object Fusion {
    /**
     * @param blocks 进哈希的块；没列出来的按全零算。
     * @param secureBytes 系统安全随机数。最后才取：前面的数据都定了，没有东西能照着它来凑。
     */
    fun run(hash: ToeplitzHash, blocks: Map<BlockSlot, ByteArray>, secureBytes: (ByteArray) -> Unit): Bits256 {
        val hashed = BlockLayout.slots.fold(Bits256.ZERO) { acc, slot ->
            blocks[slot]?.let { acc xor hash.hash(it, slot.offset) } ?: acc
        }
        val fresh = ByteArray(Bits256.BYTES)
        secureBytes(fresh)
        val key = hashed xor Bits256.of(fresh)
        fresh.fill(0)
        return key
    }
}
