package dev.toolbox.feature.noiserng

/**
 * 一次计算的每一步，页面照着画。数字和硬币留的是真的；密码和密钥只留 [standIn]。
 *
 * @property stages 依次倒进 0、1、2……个源以后的哈希，顺序是 [NoiseSource]，最后一个就是哈希。
 * @property key 密钥：哈希异或系统随机数。
 */
class FusionTrace(val stages: List<Bits256>, val key: Bits256) {
    val hash: Bits256 get() = stages.last()

    /**
     * 画面上的替身：哪些源倒进去过还是真的，每一步的位和密钥都换成 [random] 另外给的，和真的毫无关系。
     * 只盖一份掩码不行：头一个源没数据时，盖过的第一步就是掩码本身。
     */
    fun standIn(random: () -> Bits256): FusionTrace {
        val drawn = ArrayList<Bits256>(stages.size)
        drawn += stages.first()
        for (i in 1 until stages.size) drawn += if (stages[i] == stages[i - 1]) drawn.last() else random()
        return FusionTrace(drawn, random())
    }
}

/** 密钥 = Toeplitz(种子, 各块) ⊕ 系统随机数。 */
object Fusion {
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
        val fresh = ByteArray(Bits256.BYTES)
        secureBytes(fresh)
        val key = stages.last() xor Bits256.of(fresh)
        fresh.fill(0)
        return FusionTrace(stages, key)
    }
}
