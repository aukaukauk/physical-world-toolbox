package dev.toolbox.core.nfc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NdefMessageTest {
    @Test
    fun sizeAndFileHeaderMatchAllFieldsAndPayloadWidths() {
        for (payload in listOf(0, 1, 254, 255, 256, 257, 2047, 32768)) {
            for (id in listOf(0, 1, 255)) {
                val record = NdefRecordData(2, byteArrayOf(65), ByteArray(id) { it.toByte() }, ByteArray(payload) { (it * 13).toByte() })
                val rows = listOf(textRecord("ok"), record, NdefRecordData(0, byteArrayOf(), byteArrayOf(), byteArrayOf()))
                val expected = 9 + 2 + 1 + (if (payload <= 255) 1 else 4) + (if (id == 0) 0 else 1 + id) + payload + 3
                val message = encodeNdefMessage(rows)
                val file = encodeNdefFile(rows)
                assertEquals(expected, validateNdefRecords(rows))
                assertEquals(expected, message.size)
                assertEquals(rows, parseNdefMessage(message))
                assertArrayEquals(byteArrayOf((expected ushr 8).toByte(), expected.toByte()) + message, file)
            }
        }
        val tooLarge = listOf(NdefRecordData(5, byteArrayOf(), byteArrayOf(), ByteArray(65535)))
        assertEquals(65541, encodeNdefMessage(tooLarge).size)
        assertThrows(NdefFormatException::class.java) { encodeNdefFile(tooLarge) }
    }

    @Test
    fun normalizeOnlyStandaloneBreaksAndKeepEveryOtherByte() {
        val alphabet = listOf("a", "甲", "\r", "\n", "🌤", "\uD800", "\uDC00")
        val random = kotlin.random.Random(27043)
        for (language in listOf("zh", "en-US", "es-419")) repeat(512) {
            val text = buildString { repeat(random.nextInt(90)) { append(alphabet.random(random)) } }
            val target = text.replace("\r\n", "\n").replace('\r', '\n').replace("\n", "\r\n")
            val bytes = byteArrayOf(language.length.toByte()) + language.toByteArray(Charsets.US_ASCII) + target.toByteArray()
            assertArrayEquals(bytes, textRecord(text, language).payload)
        }
    }

    private fun hex(value: String): ByteArray =
        value.filterNot(Char::isWhitespace).chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun uriAndTextMatchForumExamples() {
        // NFC Forum URI RTD 1.0 附录 A.1 表 4、Text RTD 1.0 附录 A 表 4。
        val uri = hex("D1 01 08 55 01 6E 66 63 2E 63 6F 6D")
        val text = hex("D1 01 10 54 02 65 6E 48 65 6C 6C 6F 2C 20 77 6F 72 6C 64 21")
        val u = uriRecord("http://www.nfc.com")
        val t = textRecord("Hello, world!", "en")
        assertEquals(listOf(u), parseNdefMessage(uri))
        assertEquals(listOf(t), parseNdefMessage(text))
        assertArrayEquals(uri, encodeNdefMessage(listOf(u)))
        assertArrayEquals(text, encodeNdefMessage(listOf(t)))
    }

    @Test
    fun combinesThreeChunksAndRetainsFirstTypeAndId() {
        // 按 NDEF 1.0 §2.3.3 组合三个块；末块之后还有另一条逻辑记录。
        val bytes = hex("B9 01 03 01 54 A5 02 65 6E  36 00 01 41  16 00 01 42  50 00 00")
        val (text, empty) = parseNdefMessage(bytes)
        assertArrayEquals(hex("A5"), text.id)
        assertEquals(NdefContent.Text("en", "AB"), text.decode())
        assertEquals(0, empty.tnf)
        assertArrayEquals(hex("99 01 05 01 54 A5 02 65 6E 41 42  50 00 00"), encodeNdefMessage(listOf(text, empty)))
    }

    @Test
    fun readsLongLengthsAndOptionalZeroLengthId() {
        // NDEF 1.0 §3.2 允许短载荷用长长度表示，也允许显式的零长度标识。
        val input = hex("C9 01 00 00 00 02 00 55 05 31")
        val record = parseNdefMessage(input).single()
        assertEquals(NdefContent.Uri("tel:1"), record.decode())
        assertArrayEquals(hex("D1 01 02 55 05 31"), encodeNdefMessage(listOf(record)))
        assertEquals(listOf(NdefRecordData(0, byteArrayOf(), byteArrayOf(), byteArrayOf())), parseNdefMessage(hex("D8 00 00 00")))
    }

    @Test
    fun encodes255And256BytePayloadsWithDifferentLengthFields() {
        val payload = ByteArray(256) { it.toByte() }
        val short = NdefRecordData(5, byteArrayOf(), byteArrayOf(), payload.copyOf(255))
        val long = short.copy(id = byteArrayOf(9), payload = payload)
        val raw = encodeNdefMessage(listOf(short, long))
        assertArrayEquals(hex("95 00 FF"), raw.copyOfRange(0, 3))
        assertArrayEquals(hex("4D 00 00 00 01 00 01 09"), raw.copyOfRange(258, 266))
        val parsed = parseNdefMessage(raw)
        assertEquals(listOf(short, long), parsed)
        assertEquals(long.hashCode(), parsed.last().hashCode())
    }

    @Test
    fun malformedMessagesAlwaysRaiseTheProtocolException() {
        val invalid = listOf(
            "", "D1", "D1 01", "51 01 01 55 04", "90 00 00", "90 00 00 D0 00 00", "D0 00 00 00",
            "C5 00 FF FF FF FF", "CD 00 7F FF FF FF FF", "D9 01 00 02 55 01", "D0 00 01 00",
            "D5 01 00 54", "D1 00 00", "D6 00 01 41", "F1 01 01 54 41", "B0 00 00 56 00 00",
            "B1 01 00 54", "B1 01 00 54 50 00 00", "B1 01 00 54 5E 00 00 00",
            "B1 01 00 54 56 01 00 54", "B1 01 00 54 D6 00 00",
        )
        for (value in invalid) {
            assertThrows(value, NdefFormatException::class.java) { parseNdefMessage(hex(value)) }
        }
    }

    @Test
    fun readerPreservesUnknownReservedTypeButEncoderDoesNotGenerateIt() {
        val reserved = parseNdefMessage(hex("D7 00 01 2A")).single()
        assertEquals(7, reserved.tnf)
        assertEquals(NdefContent.Unknown(reserved), reserved.decode())
        assertThrows(NdefFormatException::class.java) { encodeNdefMessage(listOf(reserved)) }
    }

    @Test
    fun encoderRejectsFieldsThatCannotBeRepresented() {
        val unknown = NdefRecordData(5, byteArrayOf(), byteArrayOf(), byteArrayOf())
        val invalid = listOf(
            unknown.copy(tnf = -1), unknown.copy(tnf = 6), unknown.copy(tnf = 8),
            unknown.copy(tnf = 0, id = byteArrayOf(1)), unknown.copy(type = byteArrayOf(1)),
            unknown.copy(tnf = 1, type = ByteArray(256)), unknown.copy(id = ByteArray(256)),
        )
        assertThrows(NdefFormatException::class.java) { encodeNdefMessage(emptyList()) }
        for (record in invalid) {
            assertThrows(NdefFormatException::class.java) { encodeNdefMessage(listOf(record)) }
        }
    }

    @Test
    fun utf16HandlesBothByteOrdersAndDefaultsToBigEndian() {
        // Text RTD 1.0 §3.2.1、§3.4。有 BOM 时服从字节序，无 BOM 时按大端。
        for (body in listOf("FE FF 4E 2D", "FF FE 2D 4E", "4E 2D")) {
            val record = textRecord("").copy(payload = hex("82 7A 68 $body"))
            assertEquals(NdefContent.Text("zh", "中"), record.decode())
        }
        // 第 6 位保留，读取时忽略。
        assertEquals(NdefContent.Text("en", ""), textRecord("").copy(payload = hex("42 65 6E")).decode())
        assertEquals(NdefContent.Text("zh", "第一行\r\n第二行"), textRecord("第一行\n第二行").decode())
        assertThrows(IllegalArgumentException::class.java) { textRecord("文", "中文") }
        assertThrows(IllegalArgumentException::class.java) { textRecord("文", "en-" + "abcdefgh-".repeat(7) + "ef") }
    }

    @Test
    fun uriCodesRoundTripAgainstTheAbbreviationTable() {
        // URI RTD 1.0 §3.2.2 表 3。用重叠前缀区分最长匹配与首次匹配。
        val prefixes = listOf(
            "", "http://www.", "https://www.", "http://", "https://", "tel:", "mailto:",
            "ftp://anonymous:anonymous@", "ftp://ftp.", "ftps://", "sftp://", "smb://", "nfs://", "ftp://",
            "dav://", "news:", "telnet://", "imap:", "rtsp://", "urn:", "pop:", "sip:", "sips:", "tftp:",
            "btspp://", "btl2cap://", "btgoep://", "tcpobex://", "irdaobex://", "file://", "urn:epc:id:",
            "urn:epc:tag:", "urn:epc:pat:", "urn:epc:raw:", "urn:epc:", "urn:nfc:",
        )
        prefixes.forEachIndexed { code, prefix ->
            val suffix = if (code == 0) "example:文" else "example"
            val value = prefix + suffix
            val record = uriRecord(value)
            assertArrayEquals(byteArrayOf(code.toByte()) + suffix.toByteArray(), record.payload)
            assertEquals(NdefContent.Uri(value), record.decode())
        }
        val reserved = uriRecord("tel:1").copy(payload = hex("FF") + "tel:1".toByteArray())
        assertEquals(NdefContent.Uri("tel:1"), reserved.decode())
        assertThrows(IllegalArgumentException::class.java) { uriRecord("tel:1\n2") }
    }

    @Test
    fun uriValuesRequireAbsoluteSyntaxAndPreserveIriText() {
        // URI RTD 1.0 §3.2.3、NDEF 1.0 §3.2.6。绝对 URI 类型的标识保存在类型字段。
        val prototype = uriRecord("tel:1")
        val invalid = listOf("", "relative/path", "//example.org/path", "https://a b", "demo:bad%2", "https://a/%xx")
        for (value in invalid) {
            val raw = value.toByteArray()
            val uri = prototype.copy(payload = byteArrayOf(0) + raw)
            val absolute = prototype.copy(tnf = 3, type = raw)
            assertEquals(value, NdefContent.Unknown(uri), uri.decode())
            assertEquals(value, NdefContent.Unknown(absolute), absolute.decode())
            assertThrows(value, IllegalArgumentException::class.java) { uriRecord(value) }
        }
        val invalidCompressed = prototype.copy(payload = byteArrayOf(4) + "a/%".toByteArray())
        assertEquals(NdefContent.Unknown(invalidCompressed), invalidCompressed.decode())
        for (value in listOf("https://例子.测试/资料%20页?q=一", "custom+tool:示例%2F一")) {
            assertEquals(NdefContent.Uri(value), uriRecord(value).decode())
            assertEquals(NdefContent.Uri(value), prototype.copy(tnf = 3, type = value.toByteArray()).decode())
        }
    }

    @Test
    fun smartPosterDecodesTheForumExampleAndMultilingualTitles() {
        // Smart Poster RTD 1.0 附录 A.1 表 4 的完整消息。
        val bytes = hex("D1 02 12 53 70 D1 01 0E 55 01") + "nfc-forum.org".toByteArray()
        val poster = parseNdefMessage(bytes).single()
        val url = "http://www.nfc-forum.org"
        assertEquals(NdefContent.SmartPoster(url, emptyList()), poster.decode())
        val children = listOf(textRecord("海报"), uriRecord(url), textRecord("Poster", "en"), poster)
        assertEquals(
            NdefContent.SmartPoster(url, listOf(NdefContent.Text("zh", "海报"), NdefContent.Text("en", "Poster"))),
            poster.copy(payload = encodeNdefMessage(children)).decode(),
        )
        assertEquals(
            NdefContent.SmartPoster(null, listOf(NdefContent.Text("en", "Title"))),
            poster.copy(payload = encodeNdefMessage(listOf(textRecord("Title", "en")))).decode(),
        )
    }

    @Test
    fun ambiguousPosterIsPreservedAsAnUnknownRecord() {
        // Smart Poster RTD 1.0 §3.2.1：一张海报只有一个 URI，同一语言不能重复出现。
        val uri = uriRecord("urn:nfc:test")
        val invalidChildren = listOf(
            listOf(uri, uriRecord("tel:1")),
            listOf(textRecord("Title", "en-US"), uri, textRecord("Second", "EN-us")),
            listOf(uri.copy(payload = byteArrayOf(0) + "relative".toByteArray())),
        )
        for (children in invalidChildren) {
            val poster = uri.copy(type = "Sp".toByteArray(), payload = encodeNdefMessage(children))
            assertEquals(NdefContent.Unknown(poster), poster.decode())
        }
    }

    @Test
    fun decodesBinaryMimeAbsoluteUriAndExternalRecords() {
        val mime = NdefRecordData(2, "image/png".toByteArray(), byteArrayOf(), hex("89 50 4E 47"))
        val decodedMime = NdefContent.Mime("image/png", hex("89 50 4E 47"))
        assertEquals(decodedMime, mime.decode())
        assertEquals(decodedMime.hashCode(), mime.decode().hashCode())
        val absolute = mime.copy(tnf = 3, type = "https://example.org".toByteArray())
        assertEquals(NdefContent.Uri("https://example.org"), absolute.decode())
        val external = mime.copy(tnf = 4, type = "example.org:demo".toByteArray())
        val decodedExternal = NdefContent.External("example.org:demo", hex("89 50 4E 47"))
        assertEquals(decodedExternal, external.decode())
        assertEquals(decodedExternal.hashCode(), external.decode().hashCode())
        val app = external.copy(type = "android.com:pkg".toByteArray(), payload = "org.example".toByteArray())
        assertEquals(NdefContent.AndroidApp("org.example"), app.decode())
    }

    @Test
    fun unknownOrMalformedContentsAreKeptAsRawRecords() {
        val text = textRecord("")
        val uri = uriRecord("tel:1")
        val invalid = listOf(
            text.copy(type = "Other".toByteArray()), text.copy(payload = hex("")), text.copy(payload = hex("05 65")),
            text.copy(payload = hex("00 41")), text.copy(payload = hex("02 FF 00")), text.copy(payload = hex("02 65 6E FF")),
            text.copy(payload = hex("82 65 6E 00")), uri.copy(payload = hex("04 FF")), uri.copy(payload = hex("00 09")),
            uri.copy(payload = byteArrayOf()), text.copy(type = "Sp".toByteArray(), payload = hex("D1")),
        )
        for (record in invalid) assertEquals(NdefContent.Unknown(record), record.decode())
    }
}
