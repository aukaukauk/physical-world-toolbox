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
    /** 生成多项式各项系数的对数，从次高项到常数项；最高项恒为 1。 */
    private val generator = IntArray(count)

    init {
        val exp = Gf4096.exp
        val log = Gf4096.log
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
        val exp = Gf4096.exp
        val log = Gf4096.log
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
}

/**
 * GF(4096) 上 Reed-Solomon 码的就地纠错，改得回来的和 ZXing 的 `ReedSolomonDecoder(GenericGF.AZTEC_DATA_12)` 结果相同。
 *
 * 相机每帧要解一两次。ZXing 每一步都新建多项式，找错误位置时把 4095 个元素全试一遍；这里工作数组建一次反复用，
 * 只试码字里有的位置，错得太多的帧（换码时拍到一半新一半旧）在第 2 步就能放弃。
 *
 * 工作数组是共用的，只能在一个线程上用。
 */
internal class ReedSolomonDecoder4096(private val count: Int) {
    private val maxErrors = count / 2
    private val syndromes = IntArray(count)
    private val cInit = IntArray(count + 1)
    private val bInit = IntArray(count + 1)
    private val tInit = IntArray(count + 1)
    private val omega = IntArray(maxErrors + 1)
    private val oddLog = IntArray(maxErrors + 1)
    private val oddDeg = IntArray(maxErrors + 1)
    private val evenLog = IntArray(maxErrors + 1)
    private val evenDeg = IntArray(maxErrors + 1)
    private val errPos = IntArray(maxErrors + 1)
    private val errOdd = IntArray(maxErrors + 1)

    /** 就地纠错；错误超过 [count]/2 无法纠正时返回 false（此时 [words] 未被改动）。 */
    fun decode(words: IntArray): Boolean {
        val n = words.size
        require(n in (count + 1)..Gf4096.ORDER) { "bad codeword length: $n" }
        val exp = Gf4096.exp
        val log = Gf4096.log
        val order = Gf4096.ORDER

        // 1. 伴随式（4 路展开，减少 words 重复读取且无取模）
        var anyError = false
        var r = 1
        while (r + 3 <= count) {
            val r0 = r
            val r1 = r + 1
            val r2 = r + 2
            val r3 = r + 3
            var s0 = words[0]
            var s1 = s0
            var s2 = s0
            var s3 = s0
            for (i in 1 until n) {
                val w = words[i]
                s0 = if (s0 == 0) w else exp[log[s0] + r0] xor w
                s1 = if (s1 == 0) w else exp[log[s1] + r1] xor w
                s2 = if (s2 == 0) w else exp[log[s2] + r2] xor w
                s3 = if (s3 == 0) w else exp[log[s3] + r3] xor w
            }
            syndromes[r0 - 1] = s0
            syndromes[r1 - 1] = s1
            syndromes[r2 - 1] = s2
            syndromes[r3 - 1] = s3
            if ((s0 or s1 or s2 or s3) != 0) anyError = true
            r += 4
        }
        while (r <= count) {
            var s = words[0]
            for (i in 1 until n) {
                val w = words[i]
                s = if (s == 0) w else exp[log[s] + r] xor w
            }
            syndromes[r - 1] = s
            if (s != 0) anyError = true
            r++
        }
        if (!anyError) return true

        // 2. Berlekamp-Massey 求错误位置多项式 Λ(z)（l 单调不减，超出 maxErrors 立即判失败）
        var cBuf = cInit
        var bBuf = bInit
        var tBuf = tInit
        cBuf.fill(0, 0, count + 1)
        bBuf.fill(0, 0, count + 1)
        cBuf[0] = 1
        bBuf[0] = 1
        var l = 0
        var bLen = 0
        var m = 1
        var bDiscrep = 1
        for (k in 0 until count) {
            var d = syndromes[k]
            for (i in 1..l) {
                val ci = cBuf[i]
                val sk = syndromes[k - i]
                if (ci != 0 && sk != 0) d = d xor exp[log[ci] + log[sk]]
            }
            if (d == 0) {
                m++
                continue
            }
            var logFactor = log[d] - log[bDiscrep]
            if (logFactor < 0) logFactor += order
            if (2 * l <= k) {
                val nextL = k + 1 - l
                if (nextL > maxErrors) return false
                System.arraycopy(cBuf, 0, tBuf, 0, l + 1)
                for (i in 0..bLen) {
                    val bi = bBuf[i]
                    if (bi != 0) cBuf[i + m] = cBuf[i + m] xor exp[logFactor + log[bi]]
                }
                val swap = bBuf
                bBuf = tBuf
                tBuf = swap
                bLen = l
                l = nextL
                bDiscrep = d
                m = 1
            } else {
                for (i in 0..bLen) {
                    val bi = bBuf[i]
                    if (bi != 0) cBuf[i + m] = cBuf[i + m] xor exp[logFactor + log[bi]]
                }
                m++
            }
        }
        if (l == 0 || l > maxErrors || cBuf[l] == 0) return false

        // 3. 增量钱搜索：只在码字的 n 个位置（α^{-(n-1)} … α^0）求值，奇偶项分开便于 Forney 直接取导数
        val z0 = order - (n - 1)
        var oddCount = 0
        var evenCount = 0
        for (i in 1..l) {
            val ci = cBuf[i]
            if (ci == 0) continue
            val initLog = (log[ci] + (i * z0) % order) % order
            if ((i and 1) != 0) {
                oddLog[oddCount] = initLog
                oddDeg[oddCount] = i
                oddCount++
            } else {
                evenLog[evenCount] = initLog
                evenDeg[evenCount] = i
                evenCount++
            }
        }
        var found = 0
        for (pos in 0 until n) {
            var sumOdd = 0
            for (k in 0 until oddCount) {
                val v = oddLog[k]
                sumOdd = sumOdd xor exp[v]
                val next = v + oddDeg[k]
                oddLog[k] = if (next >= order) next - order else next
            }
            var sumEven = 1
            for (k in 0 until evenCount) {
                val v = evenLog[k]
                sumEven = sumEven xor exp[v]
                val next = v + evenDeg[k]
                evenLog[k] = if (next >= order) next - order else next
            }
            if (sumOdd == sumEven) {
                if (sumOdd == 0) return false
                errPos[found] = pos
                errOdd[found] = sumOdd
                found++
                if (found == l) break
            }
        }
        if (found != l) return false

        // 4. Forney 公式（特征 2、generatorBase = 1）：Ω(z) = S(z)·Λ(z) mod z^l，e_r = Ω(X_r⁻¹) / (X_r · sumOdd)
        for (i in 0 until l) {
            var acc = syndromes[i]
            for (j in 1..i) {
                val cj = cBuf[j]
                val s = syndromes[i - j]
                if (cj != 0 && s != 0) acc = acc xor exp[log[cj] + log[s]]
            }
            omega[i] = acc
        }
        for (k in 0 until l) {
            val pos = errPos[k]
            val p = n - 1 - pos
            val invLog = if (p == 0) 0 else order - p
            var num = omega[l - 1]
            for (i in l - 2 downTo 0) {
                num = if (num == 0) omega[i] else exp[log[num] + invLog] xor omega[i]
            }
            if (num != 0) {
                var eLog = log[num] - p - log[errOdd[k]]
                while (eLog < 0) eLog += order
                words[pos] = words[pos] xor exp[eLog]
            }
        }
        return true
    }
}
