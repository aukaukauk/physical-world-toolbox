package dev.toolbox.feature.irlibrary

import dev.toolbox.core.ir.IrCode
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProtocol

// 把一个遥控器写回文字：改了键名、删了键、存进一个自己填的键以后，存着的原文换成重新写出来的这一份。
//
// 写成 Flipper 的 .ir（Filetype: IR signals file，Version: 1），Flipper 能直接读。
// IRDB 码表来的键在 .ir 里没有对应的写法，写成本应用自己认的 `type: irdb` 一段（Flipper 读到时会跳过这一段），
// 这样改一个从 .csv 导入的文件也不会丢键、不会改变发法。

/** 写出来的文件头。 */
private const val FILE_HEADER = "Filetype: IR signals file\nVersion: 1\n"

/** 原始码的占空比：Flipper 写原始码时一律写这个值，发送时不看它。 */
private const val RAW_DUTY_CYCLE = "0.330000"

/** 把 [signals] 按顺序写成 .ir 文字。读回来（[parseRemoteFile]）和写之前一样。 */
fun encodeRemoteFile(signals: List<LibrarySignal>): String = buildString(
    FILE_HEADER.length + signals.sumOf { 104 + it.name.length + ((it.body as? SignalBody.Raw)?.timingsMicros?.size ?: 0) * 4 },
) {
    append(FILE_HEADER)
    for (s in signals) {
        append("#\n")
        append("name: ").append(s.name).append('\n')
        when (val body = s.body) {
            is SignalBody.Parsed -> {
                append("type: parsed\n")
                append("protocol: ").append(body.protocol).append('\n')
                append("address: ").appendLeBytes(body.address).append('\n')
                append("command: ").appendLeBytes(body.command).append('\n')
            }
            is SignalBody.Raw -> {
                append("type: raw\n")
                append("frequency: ").append(body.carrierHz).append('\n')
                append("duty_cycle: ").append(RAW_DUTY_CYCLE).append('\n')
                append("data: ")
                for (i in body.timingsMicros.indices) {
                    if (i > 0) append(' ')
                    append(body.timingsMicros[i])
                }
                append('\n')
            }
            is SignalBody.Irdb -> {
                append("type: irdb\n")
                append("protocol: ").append(body.protocol).append('\n')
                append("device: ").append(body.device).append('\n')
                append("subdevice: ").append(body.subdevice).append('\n')
                append("function: ").append(body.function).append('\n')
            }
        }
    }
}

/** 0x87EE →「EE 87 00 00」：无符号 32 位数写成四个两位十六进制字节，低字节在前（[parseLeBytes] 的反向）。 */
fun formatLeBytes(value: Long): String = buildString(11) { appendLeBytes(value) }

private const val HEX = "0123456789ABCDEF"

private fun StringBuilder.appendLeBytes(value: Long): StringBuilder {
    for (shift in 0..24 step 8) {
        if (shift != 0) append(' ')
        val byte = value.toInt() ushr shift
        append(HEX[(byte ushr 4) and 15])
        append(HEX[byte and 15])
    }
    return this
}

/** 键名：去掉换行和首尾空白，最多 [MAX_SIGNAL_NAME] 个字符；什么都不剩时为 null。 */
fun cleanSignalName(text: String): String? =
    text.replace('\r', ' ').replace('\n', ' ').trim().take(MAX_SIGNAL_NAME).trim().takeIf { it.isNotEmpty() }

/**
 * 自己填的码写进文件时用的写法：Flipper 的协议名，地址和命令照 Flipper 的存法。
 * 读回来按 [flipperWire] 编出的波形和「手动」发的一样。
 */
fun IrCode.toSignalBody(): SignalBody.Parsed {
    val a = address.toLong()
    val c = command.toLong()
    return when (protocol) {
        IrProtocol.NEC -> SignalBody.Parsed("NEC", a, c)
        // Flipper 的 NECext 命令是 16 位：低字节是命令，高字节是它的反码
        IrProtocol.NEC_EXTENDED -> SignalBody.Parsed("NECext", a and 0xFFFF, (c and 0xFF) or ((c.inv() and 0xFF) shl 8))
        IrProtocol.SAMSUNG32 -> SignalBody.Parsed("Samsung32", a, c)
        IrProtocol.SONY12 -> SignalBody.Parsed("SIRC", a, c)
        IrProtocol.SONY15 -> SignalBody.Parsed("SIRC15", a, c)
        IrProtocol.SONY20 -> SignalBody.Parsed("SIRC20", a, c)
        // 命令用到第 7 位时是 RC5X，Flipper 只存低 6 位
        IrProtocol.RC5 -> if (c > 0x3F) SignalBody.Parsed("RC5X", a, c and 0x3F) else SignalBody.Parsed("RC5", a, c)
        IrProtocol.RC6_MODE0 -> SignalBody.Parsed("RC6", a, c)
    }
}

/** Pronto 码解析出的波形写成原始码。太长（超过 [MAX_RAW_TIMINGS] 段）或有非正的时长时为 null。 */
fun IrPattern.toSignalBody(): SignalBody.Raw? {
    val timings = timingsMicros
    if (timings.isEmpty() || timings.size > MAX_RAW_TIMINGS || timings.any { it <= 0 } || carrierHz <= 0) return null
    return SignalBody.Raw(carrierHz, timings.toList())
}
