package dev.toolbox.feature.sound

import android.content.Context
import androidx.core.content.edit
import dev.toolbox.core.source.audio.MicAudioSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 校准的纯计算：偏移的范围和取整、由参照读数算偏移、参照读数的输入范围。不碰 Android，有单元测试。
 *
 * 校准的意思：标称灵敏度（CDD）只是规范给的中心值，各机型实际差几 dB。和一台可信的声级计
 * （例如 Apple Watch 的「噪声」）在同一处、同一段稳定的声音里对比，差多少就补多少。
 */
object CalibrationMath {
    /** 用户偏移的上下限（dB）。差得比这还多，多半是摆放不对（距离不同、挡住了麦克风），不是灵敏度。 */
    const val MAX_OFFSET_DB = 15f

    /** 微调一步（dB）。 */
    const val FINE_STEP_DB = 0.5f

    /** 「对比」时测多久的 LAeq（秒，只算有声音信号的采样）。 */
    const val COMPARE_SECONDS = 5.0

    /** 参照读数能输入的范围（dB）。 */
    const val MIN_REFERENCE_DB = 20f
    const val MAX_REFERENCE_DB = 140f

    /** 参照读数步进器的两档步长。 */
    const val REFERENCE_COARSE_STEP_DB = 1f
    const val REFERENCE_FINE_STEP_DB = 0.1f

    /** 偏移取到 0.1 dB、夹在 ±[MAX_OFFSET_DB]。非有限值当 0（不校准）。 */
    fun clampOffset(db: Float): Float {
        if (!db.isFinite()) return 0f
        return roundToTenth(db.coerceIn(-MAX_OFFSET_DB, MAX_OFFSET_DB))
    }

    /**
     * 由参照读数算用户偏移：参照 − 测得，夹在 ±[MAX_OFFSET_DB]。
     *
     * @param measuredDb 同一段时间里这台手机的 LAeq，**只按标称灵敏度换算、不含用户偏移**。
     *   这样算出来的是新的偏移本身，和之前校准过几次、偏移是多少无关。
     */
    fun offsetFromReference(referenceDb: Float, measuredDb: Float): Float = clampOffset(referenceDb - measuredDb)

    /** 参照和测得差得超过上限，偏移会被夹住（界面提醒检查摆放）。 */
    fun exceedsLimit(referenceDb: Float, measuredDb: Float): Boolean =
        abs(referenceDb - measuredDb) > MAX_OFFSET_DB + 0.05f

    /** 输入框里的文字 → 参照读数；不是数、超出范围时为 null。逗号当小数点（有的输入法给逗号）。 */
    fun parseReference(text: String): Float? =
        text.trim().replace(',', '.').toFloatOrNull()
            ?.takeIf { it.isFinite() && it >= MIN_REFERENCE_DB && it <= MAX_REFERENCE_DB }
            ?.let(::roundToTenth)

    /**
     * 输入框里只留数字和一个小数点（逗号换成点），整数最多 3 位、小数最多 1 位。
     * 范围不在这里管（打字时会经过「1」「14」这样不在范围里的中间状态），由 [parseReference] 判断。
     */
    fun sanitizeReferenceInput(text: String): String {
        val out = StringBuilder()
        var dot = false
        var whole = 0
        var fraction = 0
        for (c in text) {
            when {
                c in '0'..'9' && !dot && whole < 3 -> {
                    out.append(c)
                    whole++
                }
                c in '0'..'9' && dot && fraction < 1 -> {
                    out.append(c)
                    fraction++
                }
                (c == '.' || c == ',') && !dot -> {
                    out.append('.')
                    dot = true
                }
            }
        }
        return out.toString()
    }

    /** 参照读数加减一步，取到 0.1 dB，夹在输入范围里。 */
    fun stepReference(value: Float, delta: Float): Float =
        roundToTenth((value + delta).coerceIn(MIN_REFERENCE_DB, MAX_REFERENCE_DB))

    /** 测得的读数当作参照输入框的初始值：取到 0.1 dB，夹在输入范围里。 */
    fun initialReference(measuredDb: Float): Float =
        if (measuredDb.isFinite()) stepReference(measuredDb, 0f) else MIN_REFERENCE_DB

    /** 取到 0.1。用整数运算，免得 0.1 的二进制误差一步步累积（17.5 − 0.5 × 3 仍是 16.0）。 */
    fun roundToTenth(x: Float): Float = (x * 10f).roundToInt() / 10f
}

/**
 * 用户校准偏移的存储：每个音源一个数（dB）。两个音源的灵敏度不同（标称差约 17.6 dB），
 * 一个音源校准出来的偏移不能用到另一个上：例如「未处理」打不开、退回「语音识别」时，要用「语音识别」自己的偏移。
 */
interface SoundCalibrationStore {
    /** 读出全部音源的偏移；没存过的音源不在表里（等于 0）。可能读磁盘，不要在主线程上调。 */
    fun load(): Map<MicAudioSource, Float>

    /** 存一个音源的偏移；0 表示恢复默认。 */
    fun save(source: MicAudioSource, offsetDb: Float)
}

/** 存在本机的 SharedPreferences 里，清除 app 数据时一起清掉。 */
class PreferencesCalibrationStore(context: Context) : SoundCalibrationStore {
    private val appContext = context.applicationContext

    // 第一次用到时才打开文件：load() 在后台线程上调，之后 save() 不再等磁盘
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override fun load(): Map<MicAudioSource, Float> = buildMap {
        for (source in MicAudioSource.entries) {
            val key = key(source)
            if (prefs.contains(key)) put(source, prefs.getFloat(key, 0f))
        }
    }

    // apply()：内存里立刻生效，写盘在后台
    override fun save(source: MicAudioSource, offsetDb: Float) = prefs.edit {
        if (offsetDb == 0f) remove(key(source)) else putFloat(key(source), offsetDb)
    }

    private fun key(source: MicAudioSource) = "offset_db.${source.name}"

    private companion object {
        const val PREFS_NAME = "sound_calibration"
    }
}

/**
 * 校准偏移的当前值，按音源分别记。改了立即生效（[offsets] 是 StateFlow，分析线程每帧读一次），同时写进 [store]。
 *
 * [load] 之前偏移都当 0；页面等 [loaded] 之后才开始测量，所以读数不会先跳一下未校准的值。
 */
class SoundCalibration(private val store: SoundCalibrationStore) {
    private val offsetsFlow = MutableStateFlow<Map<MicAudioSource, Float>>(emptyMap())
    private val loadedFlow = MutableStateFlow(false)

    /** 每个音源的用户偏移；没校准的音源不在表里。 */
    val offsets: StateFlow<Map<MicAudioSource, Float>> = offsetsFlow.asStateFlow()

    /** 存的偏移已经读出来了。 */
    val loaded: StateFlow<Boolean> = loadedFlow.asStateFlow()

    /** 从 [store] 读出存的偏移（可能读磁盘，在后台线程上调）。读之前已经改过的音源以改过的为准。 */
    fun load() {
        val stored = store.load()
            .mapValues { CalibrationMath.clampOffset(it.value) }
            .filterValues { it != 0f }
        offsetsFlow.update { stored + it }
        loadedFlow.value = true
    }

    /** [source] 的用户偏移（dB），没校准为 0。 */
    fun offset(source: MicAudioSource): Float = offsetsFlow.value[source] ?: 0f

    /** 设成 [offsetDb]（取到 0.1、夹在 ±15），返回实际设的值。 */
    fun set(source: MicAudioSource, offsetDb: Float): Float {
        val value = CalibrationMath.clampOffset(offsetDb)
        offsetsFlow.update { it.with(source, value) }
        store.save(source, value)
        return value
    }

    /** 在当前偏移上加 [deltaDb]（微调），返回新值。 */
    fun nudge(source: MicAudioSource, deltaDb: Float): Float {
        var value = 0f
        offsetsFlow.update {
            value = CalibrationMath.clampOffset((it[source] ?: 0f) + deltaDb)
            it.with(source, value)
        }
        store.save(source, value)
        return value
    }

    /** 恢复默认：偏移回到 0，读数只按标称灵敏度换算。 */
    fun reset(source: MicAudioSource): Float = set(source, 0f)

    /**
     * 按参照读数校准：偏移 = 参照 − 测得（夹在 ±15）。
     *
     * @param nominalDb 对比那几秒的 LAeq，只按标称灵敏度换算（[CompareStep.Entry.nominalDb]）。
     */
    fun calibrate(source: MicAudioSource, referenceDb: Float, nominalDb: Float): Float =
        set(source, CalibrationMath.offsetFromReference(referenceDb, nominalDb))

    private fun Map<MicAudioSource, Float>.with(source: MicAudioSource, value: Float) =
        if (value == 0f) this - source else this + (source to value)
}

/**
 * 「对比」用的 LAeq：把每帧 A 计权采样的平方和攒起来，满 [seconds] 秒的有效采样就结束。
 * 数字静音的帧没有采样，不算时间（进度停住，界面同时会提示没有声音信号）。
 *
 * 换了音源或采样率时从头开始：两个音源的灵敏度不同，前后不能混在一起平均。
 * 不是线程安全的，只在分析线程上调用 [add]。
 */
class LeqCapture(private val seconds: Double = CalibrationMath.COMPARE_SECONDS) {
    /** 攒的是哪个音源的；还没有数据时为 null。 */
    var source: MicAudioSource? = null
        private set

    private var sampleRate = 0
    private var target = 0L
    private var energy = 0.0

    /** 已经攒了多少个有效采样。 */
    var samples = 0L
        private set

    /**
     * 加入一帧。
     *
     * @param sumOfSquares 这一帧 A 计权采样的平方和（[SoundAnalyzer.lastFrameSumOfSquares]）。
     * @param frameSamples 这一帧的有效采样数；数字静音为 0，不计。
     */
    fun add(sumOfSquares: Double, frameSamples: Int, sampleRateHz: Int, frameSource: MicAudioSource) {
        if (frameSamples <= 0 || sampleRateHz <= 0 || !sumOfSquares.isFinite() || isComplete) return
        if (frameSource != source || sampleRateHz != sampleRate) {
            source = frameSource
            sampleRate = sampleRateHz
            target = ceil(seconds * sampleRateHz).toLong()
            energy = 0.0
            samples = 0L
        }
        energy += sumOfSquares
        samples += frameSamples
    }

    /** 攒够了。最后一帧可能多出不到一帧（20 ms），不截断。 */
    val isComplete: Boolean get() = target > 0 && samples >= target

    /** 进度 0..1。 */
    val progress: Float
        get() = if (target <= 0) 0f else (samples.toDouble() / target).coerceIn(0.0, 1.0).toFloat()

    /** 还剩几秒（向上取整），倒计时显示用。 */
    val secondsLeft: Int
        get() = if (target <= 0) ceil(seconds).toInt() else ceil((target - samples).coerceAtLeast(0L).toDouble() / sampleRate).toInt()

    /** LAeq 的均方（满幅方波 = 1）；没有数据为 NaN。 */
    val leqMeanSquare: Double get() = if (samples == 0L) Double.NaN else energy / samples

    /** LAeq，dBFS（A 计权，不加任何偏移）；没有数据为 NaN。 */
    val leqDbfs: Float get() = leqMeanSquare.let { if (it.isNaN()) Float.NaN else SoundMath.meanSquareToDbfs(it) }
}

/** 校准卡里「对比」进行到哪一步。 */
sealed interface CompareStep {
    /** 没在对比：显示说明和「对比」按钮。 */
    data object Idle : CompareStep

    /** 正在测 LAeq。[id] 区分前后两次对比，取消后迟到的进度不会把界面拉回来。 */
    data class Measuring(val id: Long, val progress: Float, val secondsLeft: Int) : CompareStep

    /**
     * 测完了，等用户输入参照读数。
     *
     * @property leqDbfs 这几秒的 LAeq（dBFS，A 计权）。
     */
    data class Entry(val source: MicAudioSource, val leqDbfs: Float) : CompareStep {
        /** 只按标称灵敏度换算的 LAeq（不含用户偏移），算新偏移用。 */
        val nominalDb: Float get() = leqDbfs + SoundMath.splOffset(source)
    }
}

/**
 * 「对比」的流程：界面线程 [start] / [cancel] / [finish]，分析线程每帧 [onFrame]。
 *
 * 两边只通过 [capture]（原子引用）和 [step]（StateFlow 的原子 update）交接：
 * 分析线程只在「还是同一次对比」时才推进 [step]，取消之后迟到的一帧不会把界面拉回「测量中」。
 */
internal class CompareController(private val seconds: Double = CalibrationMath.COMPARE_SECONDS) {
    private class Active(val id: Long, val capture: LeqCapture)

    private val ids = AtomicLong(0L)
    private val capture = AtomicReference<Active?>(null)
    private val stepFlow = MutableStateFlow<CompareStep>(CompareStep.Idle)

    val step: StateFlow<CompareStep> = stepFlow.asStateFlow()

    /** 开始测：之前没测完的作废。 */
    fun start() {
        val active = Active(ids.incrementAndGet(), LeqCapture(seconds))
        capture.set(active)
        stepFlow.value = CompareStep.Measuring(active.id, 0f, ceil(seconds).toInt())
    }

    /** 取消（关掉校准卡、点「取消」）：回到说明。 */
    fun cancel() {
        capture.set(null)
        stepFlow.value = CompareStep.Idle
    }

    /** 用户输入了参照读数、校准完：回到说明。 */
    fun finish() = cancel()

    /** 分析线程上，每帧调用一次（数字静音的帧 [samples] 为 0）。 */
    fun onFrame(sumOfSquares: Double, samples: Int, sampleRateHz: Int, source: MicAudioSource) {
        val active = capture.get() ?: return
        val c = active.capture
        c.add(sumOfSquares, samples, sampleRateHz, source)
        val next = if (c.isComplete) {
            capture.compareAndSet(active, null)
            CompareStep.Entry(c.source ?: source, c.leqDbfs)
        } else {
            CompareStep.Measuring(active.id, c.progress, c.secondsLeft)
        }
        stepFlow.update { current ->
            if (current is CompareStep.Measuring && current.id == active.id) next else current
        }
    }
}
