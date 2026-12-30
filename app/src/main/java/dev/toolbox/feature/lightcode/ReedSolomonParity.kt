package dev.toolbox.feature.lightcode

/** GF(4096)（本原多项式 x¹² + x⁶ + x⁵ + x³ + 1）的对数、反对数表，编码和解码共用。 */
internal object Gf4096 {
    /** 非零元素的个数，也是最大的符号。 */
    const val ORDER = 4095

    /** x¹² + x⁶ + x⁵ + x³ + 1 */
    private const val POLYNOMIAL = 0x1069

    /** 生成元的幂；写两遍，两个对数相加后不用再取模。 */
    val exp = IntArray(2 * ORDER)
    val log = IntArray(ORDER + 1)

    init {
        var x = 1
        for (i in 0 until ORDER) {
            exp[i] = x
            exp[i + ORDER] = x
            log[x] = i
            x = x shl 1
            if (x > ORDER) x = x xor POLYNOMIAL
        }
    }
}

/**
 * GF(4096) 上 Reed-Solomon 码的校验符号，结果和 ZXing 的 `ReedSolomonEncoder(GenericGF.AZTEC_DATA_12)` 逐位相同。
 *
 * 每秒要编几十帧，一帧近千个数据符号。ZXing 每消去一个符号就新建两个和整帧一样长的数组，光是回收就占去不少时间；
 * 这里在同一个数组里就地做多项式除法，域上的乘法查对数表。建好以后只读，可以多线程同时用。
 */
internal class ReedSolomonParity(private val count: Int) {
    private val exp = Gf4096.exp
    private val log = Gf4096.log

    /** 生成多项式各项系数的对数，从次高项到常数项；最高项恒为 1。 */
    private val generator = IntArray(count)

    init {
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
    fun fill(words: IntArray, rest: IntArray = IntArray(words.size)) {
        val data = words.size - count
        calculate(words, rest)
        rest.copyInto(words, data, data)
    }

    /**
     * 每个接收器独用，复用整帧的余数和出现误码才要用的短数组。无误码时只做一次和发送端相同的长除法。
     * 有误码时在长度为校验项数的余数上算伴随式，和对整帧代入生成多项式的根等价。
     */
    inner class Reader(size: Int) {
        private val rest = IntArray(size)
        private val candidate by lazy(LazyThreadSafetyMode.NONE) { IntArray(size) }
        private val errors by lazy(LazyThreadSafetyMode.NONE) { Errors() }

        /** 成功时把修正后的符号写回 [words]。失败时不改输入。 */
        fun correct(words: IntArray): Boolean {
            require(words.size == rest.size && words.size in (count + 1)..Gf4096.ORDER)
            val data = words.size - count
            calculate(words, rest)
            var bad = 0
            for (i in data until words.size) {
                rest[i] = rest[i] xor words[i]
                bad = bad or rest[i]
            }
            if (bad == 0) return true
            // 只在有误码时准备候选帧。全部校验符号通过后再替换，纠错失败不留下改到一半的帧。
            val corrected = words.copyInto(candidate)
            if (!errors.correct(corrected, rest, data)) return false
            calculate(corrected, rest)
            for (i in data until words.size) if (rest[i] != corrected[i]) return false
            corrected.copyInto(words)
            return true
        }
    }

    /** 常规 RS 纠错。以下多项式的常数项在下标 0，和传输帧上最高次项在前的顺序相反。 */
    private inner class Errors {
        private val syndrome = IntArray(count)
        private val locator = IntArray(count + 1)
        private val previous = IntArray(count + 1)
        private val saved = IntArray(count + 1)
        private val evaluator = IntArray(count / 2)

        fun correct(words: IntArray, rest: IntArray, data: Int): Boolean {
            // 按多项式的项横着扫各个取值点，相邻点的指数相差幂次，内层不必连续查两张表。
            syndrome.fill(0)
            for (i in data until rest.size) {
                if (rest[i] == 0) continue
                val step = rest.lastIndex - i
                var power = log[rest[i]] + step
                for (j in syndrome.indices) {
                    syndrome[j] = syndrome[j] xor exp[power]
                    power += step
                    if (power >= Gf4096.ORDER) power -= Gf4096.ORDER
                }
            }
            val degree = locate()
            if (degree !in 1..count / 2) return false
            // 错值多项式取伴随式与定位多项式乘积的最低 degree 项。
            for (i in 0 until degree) {
                var c = syndrome[i]
                for (j in 1..i) c = c xor times(locator[j], syndrome[i - j])
                evaluator[i] = c
            }
            // 只遍历这一帧确有的点位。在定位多项式的根处用 Forney 公式求错值。
            // 余数已经用完，借其位置存放各点的定位多项式值。
            rest.fill(1)
            for (i in 1..degree) {
                if (locator[i] == 0) continue
                var power = log[locator[i]]
                for (j in rest.indices) {
                    rest[j] = rest[j] xor exp[power]
                    power -= i
                    if (power < 0) power += Gf4096.ORDER
                }
            }
            var found = 0
            for (position in words.indices) {
                if (rest[position] != 0) continue
                val inverse = Gf4096.ORDER - position
                var numerator = 0
                var derivative = 0
                for (i in degree - 1 downTo 0) {
                    numerator = evaluator[i] xor timesPower(numerator, inverse)
                    // 特征为 2，偶数次项的导数为零。
                    derivative = timesPower(derivative, inverse)
                    if ((i and 1) == 0) derivative = derivative xor locator[i + 1]
                }
                if (derivative == 0) return false
                val at = words.lastIndex - position
                words[at] = words[at] xor timesPower(numerator, Gf4096.ORDER - log[derivative])
                if (++found == degree) return true
            }
            return false
        }

        /** Berlekamp–Massey 递推得到定位多项式。次数超过本码纠错上限时提前失败。 */
        private fun locate(): Int {
            locator.fill(0)
            locator[0] = 1
            previous.fill(0)
            previous[0] = 1
            var degree = 0
            var oldDegree = 0
            var shift = 1
            var last = 1
            for (i in syndrome.indices) {
                var delta = syndrome[i]
                for (j in 1..degree) delta = delta xor times(locator[j], syndrome[i - j])
                if (delta != 0) {
                    val longer = degree * 2 <= i
                    if (longer) locator.copyInto(saved, endIndex = degree + 1)
                    val scale = (log[delta] + Gf4096.ORDER - log[last]) % Gf4096.ORDER
                    for (j in 0..oldDegree) locator[j + shift] = locator[j + shift] xor timesPower(previous[j], scale)
                    if (longer) {
                        saved.copyInto(previous, endIndex = degree + 1)
                        oldDegree = degree
                        degree = i + 1 - degree
                        if (degree > count / 2) return degree
                        last = delta
                        shift = 0
                    }
                }
                shift++
            }
            return degree
        }
    }

    private fun times(a: Int, b: Int) = if (a == 0 || b == 0) 0 else exp[log[a] + log[b]]
    private fun timesPower(a: Int, power: Int) = if (a == 0) 0 else exp[log[a] + power]

    private fun calculate(words: IntArray, rest: IntArray) {
        val data = words.size - count
        words.copyInto(rest, 0, 0, data)
        rest.fill(0, data)
        for (i in 0 until data) {
            val lead = rest[i]
            if (lead == 0) continue
            val l = log[lead]
            var j = 0
            // 四个独立的查表同时走，不需要常驻一张覆盖 4096 种符号的大表。
            while (j <= count - 4) {
                val offset = i + 1 + j
                rest[offset] = rest[offset] xor exp[l + generator[j]]
                rest[offset + 1] = rest[offset + 1] xor exp[l + generator[j + 1]]
                rest[offset + 2] = rest[offset + 2] xor exp[l + generator[j + 2]]
                rest[offset + 3] = rest[offset + 3] xor exp[l + generator[j + 3]]
                j += 4
            }
            while (j < count) {
                rest[i + 1 + j] = rest[i + 1 + j] xor exp[l + generator[j]]
                j++
            }
        }
    }
}
