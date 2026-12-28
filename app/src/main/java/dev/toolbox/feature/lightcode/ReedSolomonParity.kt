package dev.toolbox.feature.lightcode

/**
 * GF(4096) 上 Reed-Solomon 码的校验符号，结果和 ZXing 的 `ReedSolomonEncoder(GenericGF.AZTEC_DATA_12)` 逐位相同。
 *
 * 每秒要编几十帧，一帧近千个数据符号。ZXing 每消去一个符号就新建两个和整帧一样长的数组，光是回收就占去不少时间；
 * 这里在同一个数组里就地做多项式除法，域上的乘法查对数表。建好以后只读，可以多线程同时用。
 */
internal class ReedSolomonParity(private val count: Int) {
    /** 生成元的幂；写两遍，两个对数相加后不用再取模。 */
    private val exp = IntArray(2 * ORDER)
    private val log = IntArray(ORDER + 1)

    /** 生成多项式各项系数的对数，从次高项到常数项；最高项恒为 1。 */
    private val generator = IntArray(count)

    init {
        var x = 1
        for (i in 0 until ORDER) {
            exp[i] = x
            exp[i + ORDER] = x
            log[x] = i
            x = x shl 1
            if (x > ORDER) x = x xor POLYNOMIAL
        }
        // (x − α)(x − α²)…，系数从高次到低次排
        val g = IntArray(count + 1)
        g[0] = 1
        for (root in 1..count) {
            for (i in root downTo 1) if (g[i - 1] != 0) g[i] = g[i] xor exp[log[g[i - 1]] + root]
        }
        for (i in 0 until count) {
            check(g[i + 1] != 0) { "zero coefficient" }
            generator[i] = log[g[i + 1]]
        }
    }

    /** [words] 的前面是数据符号，后 [count] 个写成校验符号。 */
    fun fill(words: IntArray) {
        val data = words.size - count
        val rest = words.copyOf()
        rest.fill(0, data)
        for (i in 0 until data) {
            val lead = rest[i]
            if (lead == 0) continue
            val l = log[lead]
            for (j in 0 until count) rest[i + 1 + j] = rest[i + 1 + j] xor exp[l + generator[j]]
        }
        rest.copyInto(words, data, data)
    }

    private companion object {
        /** 非零元素的个数，也是最大的符号。 */
        const val ORDER = 4095

        /** x¹² + x⁶ + x⁵ + x³ + 1 */
        const val POLYNOMIAL = 0x1069
    }
}
