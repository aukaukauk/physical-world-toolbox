package dev.toolbox.feature.dice

import dev.toolbox.feature.noiserng.DrawRequest
import dev.toolbox.feature.noiserng.NoiseEngine
import dev.toolbox.feature.noiserng.NoiseInput
import dev.toolbox.feature.noiserng.NoiseSource
import dev.toolbox.feature.noiserng.SensorInput
import dev.toolbox.feature.noiserng.ToeplitzHash
import java.math.BigInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 一把用的 256 位密钥，每颗从里面取一个数：取余得到点数，商留给下一颗，和「随机数」里抽几个整数是同一个办法。
 * 盘里放满百面骰也只用掉 80 位，取余的偏差小到不用管。
 */
internal class DiceKey(private var rest: BigInteger) {
    /** `0 until bound` 里均匀取一个。 */
    fun next(bound: Int): Int {
        val (quotient, face) = rest.divideAndRemainder(BigInteger.valueOf(bound.toLong()))
        rest = quotient
        return face.toInt()
    }

    companion object {
        /** 要整把密钥：32 个字节正好 256 位。 */
        val REQUEST = DrawRequest.Hex(32)

        /** 引擎给的 32 个字节拼回一个整数，一种字节对一个数。 */
        fun of(bytes: List<Long>): BigInteger = bytes.fold(BigInteger.ZERO) { sum, b -> sum.shiftLeft(8) + BigInteger.valueOf(b) }
    }
}

/**
 * 骰子的随机数：和「随机数」用同一个引擎，运动传感器的噪声过一遍哈希，再异或系统安全随机数。
 *
 * 每掷一把现采一次，要一秒上下，骰子就滚这么久。传感器的噪声一直不够时，引擎到点也会给，那一把只靠系统随机数。
 * 不用相机和麦克风：掷骰子不该问人要权限。
 *
 * @param seed 公开种子，第一次采够时在后台读。
 * @param secureBytes 系统安全随机数。
 */
internal class DiceRandom(
    private val sensors: Map<NoiseSource, SensorInput>,
    seed: () -> ByteArray,
    secureBytes: (ByteArray) -> Unit,
    private val clock: () -> Long,
) {
    /** 引擎只在这上面碰，不用锁。 */
    private val engineContext = Dispatchers.Default.limitedParallelism(1, "dice-random")

    /** 刚采好、还没送出去的，只在 [engineContext] 上碰。 */
    private var made: BigInteger? = null

    private val engine = NoiseEngine(
        sources = sensors.mapValues { it.value.resolution } + (NoiseSource.CLOCK to 0f),
        hash = { ToeplitzHash(seed()) },
        secureBytes = secureBytes,
        onDraw = { state -> if (state.pending == null) made = state.history.firstOrNull()?.let { DiceKey.of(it.values) } },
    )

    /** 收集着的时候读传感器；[draw] 要的密钥采好了从这里出来。 */
    val keys: Flow<BigInteger> = merge<NoiseInput>(
        flow {
            while (true) {
                // 传感器都停了，引擎也要按时看一眼时间
                emit(NoiseInput.Tick)
                delay(TICK_MILLIS)
            }
        },
        *sensors.map { (source, input) -> input.readings.map { NoiseInput.Sensor(source, it.values, it.timestampNanos) } }.toTypedArray(),
    )
        .onStart { engine.restart(clock()) }
        .transform { input ->
            engine.accept(input, clock())
            made?.let {
                made = null
                emit(it)
            }
        }
        .flowOn(engineContext)

    /** 要一把密钥。上一把还在采的话，就是它了。 */
    suspend fun draw() = withContext(engineContext) {
        engine.draw(DiceKey.REQUEST, clock())
        Unit
    }

    /** 离开时清零。 */
    fun wipe() {
        CoroutineScope(engineContext).launch {
            engine.wipe()
            made = null
        }
    }

    private companion object {
        const val TICK_MILLIS = 50L
    }
}
