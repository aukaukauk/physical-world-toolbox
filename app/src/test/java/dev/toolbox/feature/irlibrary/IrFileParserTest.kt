package dev.toolbox.feature.irlibrary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IrFileParserTest {

    /** Flipper 文档里那种三键文件：一个 NECext、一个 25 段的原始码、一个 SIRC。 */
    private val threeButtons = listOf(
        "Filetype: IR signals file",
        "Version: 1",
        "# ",
        "name: Button_1",
        "type: parsed",
        "protocol: NECext",
        "address: EE 87 00 00",
        "command: 5D A0 00 00",
        "# ",
        "name: Button_2",
        "type: raw",
        "frequency: 38000",
        "duty_cycle: 0.330000",
        "data: 504 3432 502 483 500 484 510 502 502 482 501 485 509 1452 504 1458 509 1452 504 481 501 474 509 3420 503",
        "# ",
        "name: Button_3",
        "type: parsed",
        "protocol: SIRC",
        "address: 01 00 00 00",
        "command: 15 00 00 00",
    )

    private fun ok(text: String): ParsedRemote {
        val result = parseRemoteFile(text)
        assertTrue("应当能读：$result", result is ParseResult.Ok)
        return (result as ParseResult.Ok).remote
    }

    private fun failed(text: String): ImportError {
        val result = parseRemoteFile(text)
        assertTrue("应当读不了：$result", result is ParseResult.Failed)
        return (result as ParseResult.Failed).error
    }

    private fun parsedSignal(name: String, protocol: String = "NEC", address: String = "04 00 00 00", command: String = "08 00 00 00") =
        listOf("name: $name", "type: parsed", "protocol: $protocol", "address: $address", "command: $command")

    @Test
    fun `reads the three-button example from the Flipper docs`() {
        val remote = ok(threeButtons.joinToString("\n"))
        assertEquals(RemoteFileFormat.FLIPPER, remote.format)
        assertEquals(listOf("Button_1", "Button_2", "Button_3"), remote.signals.map { it.name })
        assertEquals(SignalBody.Parsed("NECext", 0x87EE, 0xA05D), remote.signals[0].body)
        val raw = remote.signals[1].body as SignalBody.Raw
        assertEquals(38_000, raw.carrierHz)
        assertEquals(25, raw.timingsMicros.size)
        assertEquals(504, raw.timingsMicros.first())
        assertEquals(SignalBody.Parsed("SIRC", 0x01, 0x15), remote.signals[2].body)
        assertTrue(remote.skippedAt.isEmpty())
        assertFalse(remote.truncated)
    }

    @Test
    fun `byte order mark, CRLF line ends and extra comments change nothing`() {
        val plain = ok(threeButtons.joinToString("\n"))
        val withComments = threeButtons.flatMap { if (it.startsWith("name:")) listOf("# 一段注释", it) else listOf(it) }
        val windows = ok("﻿" + withComments.joinToString("\r\n") + "\r\n")
        assertEquals(plain.signals, windows.signals)
    }

    @Test
    fun `library files are accepted and other Flipper files are not`() {
        val library = ok((listOf("Filetype: IR library file", "Version: 1") + parsedSignal("Power")).joinToString("\n"))
        assertEquals(1, library.signals.size)
        assertEquals(
            ImportError.NOT_RECOGNISED,
            failed((listOf("Filetype: Flipper SubGhz Key File", "Version: 1") + parsedSignal("Power")).joinToString("\n")),
        )
        assertEquals(ImportError.NOT_RECOGNISED, failed("hello\nworld"))
    }

    @Test
    fun `broken signals are skipped with the line of their name`() {
        val lines = mutableListOf("Filetype: IR signals file", "Version: 1")
        lines += parsedSignal("Good_1")
        val missingCommand = lines.size + 1
        lines += listOf("name: NoCommand", "type: parsed", "protocol: NEC", "address: 04 00 00 00")
        val threeBytes = lines.size + 1
        lines += parsedSignal("ThreeBytes", address = "04 00 00")
        val zero = lines.size + 1
        lines += listOf("name: Zero", "type: raw", "frequency: 38000", "data: 500 0 500")
        val tooMany = lines.size + 1
        lines += listOf("name: TooMany", "type: raw", "frequency: 38000", "data: " + List(1025) { "500" }.joinToString(" "))
        lines += parsedSignal("Good_2")
        lines += listOf("name: MaxRaw", "type: raw", "frequency: 38000", "data: " + List(1024) { "500" }.joinToString(" "))
        val remote = ok(lines.joinToString("\n"))
        assertEquals(listOf("Good_1", "Good_2", "MaxRaw"), remote.signals.map { it.name })
        assertEquals(listOf(missingCommand, threeBytes, zero, tooMany), remote.skippedAt)
    }

    @Test
    fun `only the first 200 signals are kept`() {
        val lines = mutableListOf("Filetype: IR signals file", "Version: 1")
        repeat(201) { lines += parsedSignal("Key_$it") }
        val remote = ok(lines.joinToString("\n"))
        assertEquals(200, remote.signals.size)
        assertEquals("Key_199", remote.signals.last().name)
        assertTrue(remote.truncated)
    }

    @Test
    fun `empty text and a header without signals are reported`() {
        assertEquals(ImportError.EMPTY, failed(""))
        assertEquals(ImportError.EMPTY, failed("  \n\r\n  "))
        assertEquals(ImportError.NO_SIGNALS, failed("Filetype: IR signals file\nVersion: 1\n"))
        assertEquals(ImportError.NO_SIGNALS, failed("functionname,protocol,device,subdevice,function\n"))
    }

    @Test
    fun `two files pasted together keep the signals of both`() {
        val lines = listOf("Filetype: IR signals file", "Version: 1") + parsedSignal("TV_Power") +
            listOf("Filetype: IR signals file", "Version: 1") + parsedSignal("Amp_Power", protocol = "Samsung32", address = "07 00 00 00")
        val remote = ok(lines.joinToString("\n"))
        assertEquals(listOf("TV_Power", "Amp_Power"), remote.signals.map { it.name })
        assertEquals(SignalBody.Parsed("Samsung32", 0x07, 0x08), remote.signals[1].body)
    }

    @Test
    fun `long names are cut to 40 characters and duplicates are kept`() {
        val long = "x".repeat(60)
        val lines = listOf("Filetype: IR signals file", "Version: 1") + parsedSignal(long) + parsedSignal("Power") + parsedSignal("Power")
        val remote = ok(lines.joinToString("\n"))
        assertEquals(40, remote.signals[0].name.length)
        assertEquals(listOf("Power", "Power"), remote.signals.drop(1).map { it.name })
    }

    @Test
    fun `reads IRDB csv rows and skips broken ones`() {
        val text = listOf(
            "FunctionName,Protocol,Device,Subdevice,Function",
            "POWER,NECx2,7,7,2",
            "KEY 1,Sony12,1,-1,0",
            "\"VOL, UP\",NEC1,4,-1,2",
            "X,NEC1,4,-1",
            "X,NEC1,a,-1,2",
        ).joinToString("\n")
        val remote = ok(text)
        assertEquals(RemoteFileFormat.IRDB, remote.format)
        assertEquals(
            listOf(
                LibrarySignal("POWER", SignalBody.Irdb("NECx2", 7, 7, 2)),
                LibrarySignal("KEY 1", SignalBody.Irdb("Sony12", 1, -1, 0)),
                LibrarySignal("VOL, UP", SignalBody.Irdb("NEC1", 4, -1, 2)),
            ),
            remote.signals,
        )
        assertEquals(listOf(5, 6), remote.skippedAt)
    }

    @Test
    fun `comments before the IRDB header are not read as rows`() {
        val text = listOf(
            "# exported from irdb",
            "",
            "functionname,protocol,device,subdevice,function",
            "POWER,NEC1,4,-1,8",
        ).joinToString("\n")
        val remote = ok(text)
        assertEquals(RemoteFileFormat.IRDB, remote.format)
        assertEquals(listOf(LibrarySignal("POWER", SignalBody.Irdb("NEC1", 4, -1, 8))), remote.signals)
        assertEquals(emptyList<Int>(), remote.skippedAt)
    }

    @Test
    fun `IRDB rows stop at 200`() {
        val text = (listOf("functionname,protocol,device,subdevice,function") + List(205) { "K$it,NEC1,4,-1,$it" }).joinToString("\n")
        val remote = ok(text)
        assertEquals(200, remote.signals.size)
        assertTrue(remote.truncated)
    }

    @Test
    fun `raw duration accepts decimal digits and separators and rejects overflow or an isolated sign`() {
        val start = "Filetype: IR signals file\nname: 测试\ntype: raw\nfrequency: 38000\ndata: "
        val valid = ok(start + "  +1\t１２３\u000B2147483647\r\n")
        assertEquals(SignalBody.Raw(38_000, listOf(1, 123, Int.MAX_VALUE)), valid.signals.single().body)
        for (bad in listOf("+", "4 +", "40 0", "-5", "2147483648", "1 3.3", "1000000000000000000000000")) {
            assertEquals(ImportError.NO_SIGNALS, failed(start + bad))
        }
    }

    @Test
    fun `last field wins without moving line numbers when the data line is too long`() {
        val start = "\uFEFF  # 顶部注释\n\n Filetype: IR signals file\r\nname: 灯\n   \nname: 键\n"
        val text = start + "frequency: 38000\ndata: " + "1 ".repeat(250_000) + "\ndata: 97 31\ntype: raw"
        val file = ok(text)
        assertEquals(listOf(4), file.skippedAt)
        assertEquals(SignalBody.Raw(38_000, listOf(97, 31)), file.signals.single().body)
    }

    @Test
    fun `address bytes are read low byte first as an unsigned number`() {
        assertEquals(0x87EEL, parseLeBytes("EE 87 00 00"))
        assertEquals(0xFFFFFFFFL, parseLeBytes("FF FF FF FF"))
        assertEquals(null, parseLeBytes("EE 87 00"))
        assertEquals(null, parseLeBytes("EE 87 00 0G"))
        assertEquals(null, parseLeBytes("E 87 00 00"))
        assertEquals(0xff01abL, parseLeBytes("  ab\t01  ff  00\r"))
        assertEquals(null, parseLeBytes("00 00 00 00 01"))
        assertEquals(null, parseLeBytes("00 00 00 ０３"))
        assertEquals(null, parseLeBytes("00 00 0000"))
    }
}
