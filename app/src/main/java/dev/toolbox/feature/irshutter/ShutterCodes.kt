package dev.toolbox.feature.irshutter

import dev.toolbox.core.ir.IrCode
import dev.toolbox.core.ir.IrEncoder
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProtocol

/** 内置快门码的相机品牌。顺序和 `R.array.irshutter_brands`、`R.array.irshutter_remotes` 一致。 */
enum class CameraBrand { SONY, CANON, NIKON, PENTAX, OLYMPUS }

/** 遥控器上的指令。顺序和 `R.array.irshutter_commands` 一致。 */
enum class ShutterCommand { SHUTTER, DELAY_2S, VIDEO }

/**
 * 各家原装红外遥控器的快门码（纯数据）。时长单位微秒，亮灭交替、从亮开始，每次返回新数组。
 *
 * 数值是协议事实，各取两处公开资料互相核对：
 * - [Flipper-IRDB](https://github.com/Lucaslhm/Flipper-IRDB) 的 `Cameras/` 目录（CC0）：
 *   索尼 SIRC20 地址 `3A 1E`、命令 `2D` / `37` / `48`；奥林巴斯 NECext 地址 `86 3B`、命令 `01`；
 *   佳能、尼康、宾得是原始时序的实录。
 * - [IrpProtocols.xml](https://github.com/bengtmartensson/IrpTransmogrifier/blob/master/src/main/resources/IrpProtocols.xml)
 *   的 `Canon` 条目：`{33k,1}<16p,-240p|16p,-175p>(F:1)2`，两个 16 周期的短脉冲，靠中间的间隔区分快门和 2 秒延时。
 * - 尼康、宾得、奥林巴斯另和 Arduino 的 multiCameraIrControl 库里的数值对过（只取数值）。
 *
 * 佳能的载波各处是 32.6–33 kHz，取 32 700；尼康有 38.4 和 40 kHz 两种说法，取 38 400（都在接收头通带内）。
 */
object ShutterCodes {
    /** 索尼相机遥控的 SIRC20 地址：设备号 0x1A（低 5 位）、子设备号 0xF1（高 8 位）。 */
    const val SONY_ADDRESS = 0x1E3A

    /** 奥林巴斯 RM-1 的 NEC 扩展地址（低字节 0x86 先发）。 */
    const val OLYMPUS_ADDRESS = 0x3B86

    const val CANON_CARRIER_HZ = 32_700
    const val NIKON_CARRIER_HZ = 38_400
    const val PENTAX_CARRIER_HZ = 38_000

    /** 这个品牌的遥控器有哪些指令（第一个总是快门）。 */
    fun commands(brand: CameraBrand): List<ShutterCommand> = when (brand) {
        CameraBrand.SONY -> listOf(ShutterCommand.SHUTTER, ShutterCommand.DELAY_2S, ShutterCommand.VIDEO)
        CameraBrand.CANON -> listOf(ShutterCommand.SHUTTER, ShutterCommand.DELAY_2S)
        CameraBrand.NIKON, CameraBrand.PENTAX, CameraBrand.OLYMPUS -> listOf(ShutterCommand.SHUTTER)
    }

    /** 一条指令的波形。[command] 不在 [commands] 里时抛 [IllegalArgumentException]。 */
    fun pattern(brand: CameraBrand, command: ShutterCommand): IrPattern {
        require(command in commands(brand)) { "$brand 没有 $command 指令" }
        return when (brand) {
            // 编码器一次发 3 帧（帧起点相隔 45 ms），共 135 ms
            CameraBrand.SONY -> IrEncoder.encode(IrCode(IrProtocol.SONY20, SONY_ADDRESS, sonyCommand(command)))
            CameraBrand.CANON -> IrPattern(
                CANON_CARRIER_HZ,
                if (command == ShutterCommand.DELAY_2S) intArrayOf(489, 5_360, 489) else intArrayOf(489, 7_330, 489),
            )
            // 同一组发两遍，中间隔 63.2 ms，共 135.58 ms
            CameraBrand.NIKON -> IrPattern(NIKON_CARRIER_HZ, NIKON_BURST + intArrayOf(63_200) + NIKON_BURST)
            // 一个 13 ms 的长脉冲，后面 7 个 1 ms 的脉冲
            CameraBrand.PENTAX -> IrPattern(
                PENTAX_CARRIER_HZ,
                intArrayOf(13_000, 3_000) + IntArray(13) { 1_000 },
            )
            CameraBrand.OLYMPUS -> IrEncoder.encode(IrCode(IrProtocol.NEC_EXTENDED, OLYMPUS_ADDRESS, 0x01))
        }
    }

    private fun sonyCommand(command: ShutterCommand): Int = when (command) {
        ShutterCommand.SHUTTER -> 0x2D
        ShutterCommand.DELAY_2S -> 0x37
        ShutterCommand.VIDEO -> 0x48
    }

    private val NIKON_BURST: IntArray get() = intArrayOf(2_000, 27_830, 390, 1_580, 410, 3_580, 400)
}
