package dev.toolbox.core.ir

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.ConsumerIrManager
import dev.toolbox.core.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 系统消费红外适配器。没有发射器或系统未公布频段时，可用频段为空。
 *
 * 有没有发射头、能发哪些频率是这台手机定死的，每问一次系统都要等红外服务回话：问到了就记住，几个页面和每次发射都用它。
 */
class IrTransmitter(context: Context) {
    private val manager = if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_CONSUMER_IR)) {
        context.getSystemService(ConsumerIrManager::class.java)
    } else {
        null
    }

    val hasEmitter: Boolean
        get() {
            if (!emitterFound) emitterFound = manager?.hasIrEmitter() == true
            return emitterFound
        }

    val carrierRanges: List<IntRange>
        get() {
            if (!hasEmitter) return emptyList()
            if (knownRanges.isEmpty()) knownRanges = manager?.carrierFrequencies?.map { it.minFrequency..it.maxFrequency }.orEmpty()
            return knownRanges
        }

    fun supports(pattern: IrPattern): Boolean = carrierRanges.any { pattern.carrierHz in it }

    /** 在 IO 线程校验并发射整个脉冲序列，返回时本次发射已结束。 */
    suspend fun transmit(pattern: IrPattern) {
        val signal = pattern.copy(timingsMicros = pattern.timingsMicros.copyOf())
        withContext(Dispatchers.IO) {
            val problems = signal.validate()
            require(problems.isEmpty()) { problems.joinToString(tr("；", "; ")) }
            val emitter = checkNotNull(manager?.takeIf { hasEmitter }) { tr("设备没有红外发射器", "no IR emitter on this phone") }
            require(supports(signal)) { tr("红外发射器未报告对该载波频率的支持", "the IR emitter does not report support for this carrier frequency") }
            emitter.transmit(signal.carrierHz, signal.timingsMicros)
        }
    }

    private companion object {
        /** 只记「有」：没问到时下次再问。 */
        @Volatile
        var emitterFound = false

        /** 空的是还没问到。 */
        @Volatile
        var knownRanges: List<IntRange> = emptyList()
    }
}
