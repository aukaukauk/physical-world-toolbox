package dev.toolbox.feature.noiserng

import java.security.MessageDigest

/**
 * 熵池：计入窗口的每个符号送一个字节 `(通道号 << 4) | 符号` 进 SHA-256 增量摘要，同时记上它的计入额
 * （千分之一位，整数记账，不用浮点累加）。攒够 [NoiseParams.POOL_CREDIT_MILLI] 就可以 [finish] 出一个池摘要。
 *
 * 各源还没出块的计入额分开记：某个源中途检测没通过时 [revoke] 只撤它的那部分。已经混进摘要的字节不撤
 * （混进去的东西不会让输出变差，只是不再算它的熵）。
 *
 * `MessageDigest` 不是线程安全的：只在引擎线程上用。
 */
class EntropyPool {
    private val digest = MessageDigest.getInstance("SHA-256")
    private val pending = LongArray(NoiseSource.entries.size)

    /** 池子里已经记上、还没出块的计入额（千分之一位）。 */
    var creditMilli: Long = 0
        private set

    /** 攒够一块了。 */
    val ready: Boolean get() = creditMilli >= NoiseParams.POOL_CREDIT_MILLI

    /** 送进一个符号字节，记上 [creditMilli]（千分之一位）。 */
    fun absorb(byte: Int, creditMilli: Int, source: NoiseSource) {
        digest.update(byte.toByte())
        this.creditMilli += creditMilli
        pending[source.ordinal] += creditMilli
    }

    /** 撤掉 [source] 还没出块的计入额，返回撤了多少（千分之一位）。 */
    fun revoke(source: NoiseSource): Long {
        val c = pending[source.ordinal]
        pending[source.ordinal] = 0
        creditMilli -= c
        return c
    }

    /** [source] 还没出块的计入额（千分之一位）。 */
    fun pendingOf(source: NoiseSource): Long = pending[source.ordinal]

    /** 出池摘要（32 字节），池子随之清空。调用方用完要清零。 */
    fun finish(): ByteArray {
        val d = digest.digest()
        creditMilli = 0
        pending.fill(0)
        return d
    }

    /** 丢掉池子里的一切。 */
    fun wipe() {
        digest.reset()
        creditMilli = 0
        pending.fill(0)
    }
}

/**
 * 从一个池摘要派生两份互不相干的块：`SHA-256(标签 ‖ 0x00 ‖ 池摘要 ‖ u64be(块序号))`。
 * 输出块进输出缓冲；显示块只给位图「SHA-256 后」用，看到它推不出输出块。块和块之间不传状态。
 */
object NoiseBlocks {
    const val OUT = "noiserng-out"
    const val VIS = "noiserng-vis"

    fun derive(label: String, poolDigest: ByteArray, index: Long): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(label.toByteArray(Charsets.US_ASCII))
        md.update(0.toByte())
        md.update(poolDigest)
        val counter = ByteArray(8)
        for (i in 0 until 8) counter[i] = (index ushr (56 - 8 * i)).toByte()
        md.update(counter)
        return md.digest()
    }
}

/** 按位取随机数的地方。 */
interface BitSource {
    /** 现在能取多少位。 */
    val availableBits: Int

    /** 取 [bits] 位（0..63），高位在前拼成一个数；不够时返回 null、什么也不取。 */
    fun take(bits: Int): Long?
}

/**
 * 输出缓冲：环形字节数组，按字节高位在前逐位取，取过的位立刻清零。满了新块直接丢掉（清零），不覆盖旧的。
 * 每一位只给出一次。
 */
class BitBuffer(capacityBytes: Int = NoiseParams.BUFFER_BYTES) : BitSource {
    private val data = ByteArray(capacityBytes)
    private var head = 0

    /** 队首那个字节已经取了几位（0..7）。 */
    private var used = 0

    /** 存着的字节数，含队首取了一部分的那个。 */
    private var bytes = 0

    override val availableBits: Int get() = bytes * 8 - used

    /** 再放不下一整块了。 */
    val full: Boolean get() = bytes + NoiseParams.BLOCK_BYTES > data.size

    /** 放进一块；放不下时丢掉并返回 false。[block] 无论如何都被清零。 */
    fun offer(block: ByteArray): Boolean {
        if (bytes + block.size > data.size) {
            block.fill(0)
            return false
        }
        var tail = (head + bytes) % data.size
        for (b in block) {
            data[tail] = b
            tail = (tail + 1) % data.size
        }
        bytes += block.size
        block.fill(0)
        return true
    }

    override fun take(bits: Int): Long? {
        require(bits in 0..63) { "一次最多取 63 位" }
        if (bits > availableBits) return null
        var v = 0L
        repeat(bits) {
            val mask = 0x80 ushr used
            val byte = data[head].toInt()
            v = (v shl 1) or (if (byte and mask != 0) 1L else 0L)
            data[head] = (byte and mask.inv()).toByte()
            used++
            if (used == 8) {
                head = (head + 1) % data.size
                bytes--
                used = 0
            }
        }
        return v
    }

    /** 全部清零。 */
    fun wipe() {
        data.fill(0)
        head = 0
        used = 0
        bytes = 0
    }

    /** 缓冲区原样的副本：测试用来确认取过的位已经清零。 */
    internal fun rawCopy(): ByteArray = data.copyOf()
}
