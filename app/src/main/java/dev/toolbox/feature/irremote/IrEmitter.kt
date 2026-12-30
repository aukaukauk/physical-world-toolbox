package dev.toolbox.feature.irremote

import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrTransmitter

/** 页面用到的红外发射头。真机上是 [IrTransmitter]，测试里传假的。 */
interface IrEmitter {
    val hasEmitter: Boolean
    val carrierRanges: List<IntRange>

    /** 阻塞到这一段发完；系统拒绝时抛 [RuntimeException]。 */
    suspend fun transmit(pattern: IrPattern)
}

/** 系统的消费红外：有没有发射头、频段只在构造时读一次，「本机不支持」第一帧就是真的。 */
class SystemIrEmitter(private val transmitter: IrTransmitter) : IrEmitter {
    override val hasEmitter: Boolean = transmitter.hasEmitter
    override val carrierRanges: List<IntRange> = transmitter.carrierRanges
    override suspend fun transmit(pattern: IrPattern) = transmitter.transmit(pattern)
}
