package dev.toolbox.core.ir

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.ConsumerIrManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 系统消费红外适配器。没有发射器或系统未公布频段时，可用频段为空。 */
class IrTransmitter(context: Context) {
    private val manager = if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_CONSUMER_IR)) {
        context.getSystemService(ConsumerIrManager::class.java)
    } else {
        null
    }

    val hasEmitter: Boolean get() = manager?.hasIrEmitter() == true

    val carrierRanges: List<IntRange>
        get() = if (hasEmitter) {
            manager?.carrierFrequencies?.map { it.minFrequency..it.maxFrequency }.orEmpty()
        } else {
            emptyList()
        }

    fun supports(pattern: IrPattern): Boolean = carrierRanges.any { pattern.carrierHz in it }

    /** 在 IO 线程校验并发射整个脉冲序列，返回时本次发射已结束。 */
    suspend fun transmit(pattern: IrPattern) {
        val signal = pattern.copy(timingsMicros = pattern.timingsMicros.copyOf())
        withContext(Dispatchers.IO) {
            val problems = signal.validate()
            require(problems.isEmpty()) { problems.joinToString("；") }
            val emitter = checkNotNull(manager?.takeIf { it.hasIrEmitter() }) { "设备没有红外发射器" }
            require(supports(signal)) { "红外发射器未报告对该载波频率的支持" }
            emitter.transmit(signal.carrierHz, signal.timingsMicros)
        }
    }
}
