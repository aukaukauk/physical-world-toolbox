package dev.toolbox.feature.nfc

import dev.toolbox.core.nfc.encodeNdefMessage
import dev.toolbox.core.nfc.hce.NDEF_MESSAGE_MAX_BYTES
import dev.toolbox.core.nfc.uriRecord
import dev.toolbox.ui.haptics.HapticKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagContentTest {
    @Test fun `very long input preserves validation order and avoids writing a partial draft`() {
        val over = "字".repeat(8192)
        val tooLarge = ContentDraft.Invalid(ContentProblem.TOO_LARGE)
        assertEquals(ContentDraft.Empty, contentDraft(ContentKind.TEXT, ContentInputs(text = " ".repeat(65536))))
        assertEquals(tooLarge, contentDraft(ContentKind.TEXT, ContentInputs(text = "x".repeat(65536))))
        assertEquals(tooLarge, contentDraft(ContentKind.CONTACT, ContentInputs(name = over, phone = "123")))
        assertEquals(ContentDraft.Invalid(ContentProblem.CONTACT_MISSING), contentDraft(ContentKind.CONTACT, ContentInputs(name = over)))
        assertEquals(ContentDraft.Invalid(ContentProblem.SSID_TOO_LONG), contentDraft(ContentKind.WIFI, ContentInputs(ssid = over)))
    }

    @Test fun `a second URL in a query, fragment or path does not supply a missing scheme`() {
        for (separator in listOf("/share?src=", "?next=", "#", "/")) {
            val suffix = "example.test" + separator + "https://other.test/a"
            val expected = "https://$suffix"
            assertEquals(expected, normalizeUri(suffix))
            assertEquals(expected, normalizeUri(expected))
            assertEquals(listOf(uriRecord(expected)), ready(contentDraft(ContentKind.URI, ContentInputs(uri = suffix))).records)
        }
        assertEquals("mailto:x@example.test?body=https://other.test", normalizeUri("mailto:x@example.test?body=https://other.test"))
        assertEquals("u://a/b", normalizeUri("u://a/b"))
    }

    private fun ByteArray.text() = toHexString().uppercase()

    private fun ready(draft: ContentDraft): ContentDraft.Ready {
        assertTrue("expected Ready, got $draft", draft is ContentDraft.Ready)
        return draft as ContentDraft.Ready
    }

    @Test fun `wifi with a wpa2 password`() {
        assertEquals(
            "100E0030102600010110450004486F6D65100300020020100F000200081027000970617373776F72643110200006FFFFFFFFFFFF1049000600372A000120",
            wifiPayload("Home", "password1", open = false).text(),
        )
    }

    @Test fun `an open network has open auth, no encryption and an empty key`() {
        val payload = wifiPayload("Home", "ignored", open = true).text()
        assertTrue(payload.contains("100300020001"))
        assertTrue(payload.contains("100F00020001"))
        assertTrue(payload.contains("10270000"))
        assertTrue(!payload.contains("69676E6F726564"))
    }

    @Test fun `wifi draft is a wsc mime record`() {
        val d = ready(contentDraft(ContentKind.WIFI, ContentInputs(ssid = "Home", password = "password1")))
        val record = d.records.single()
        assertEquals(2, record.tnf)
        assertEquals("application/vnd.wfa.wsc", record.type.toString(Charsets.US_ASCII))
        assertEquals(encodeNdefMessage(d.records).size, d.sizeBytes)
    }

    @Test fun `wifi without a password is an open network`() {
        val d = ready(contentDraft(ContentKind.WIFI, ContentInputs(ssid = "Cafe")))
        assertArrayEquals(wifiPayload("Cafe", "", open = true), d.records.single().payload)
    }

    @Test fun `wifi validation`() {
        assertEquals(ContentDraft.Empty, contentDraft(ContentKind.WIFI, ContentInputs()))
        assertEquals(ContentDraft.Invalid(ContentProblem.SSID_MISSING), contentDraft(ContentKind.WIFI, ContentInputs(password = "password1")))
        assertEquals(
            ContentDraft.Invalid(ContentProblem.SSID_TOO_LONG),
            contentDraft(ContentKind.WIFI, ContentInputs(ssid = "a".repeat(33), password = "password1")),
        )
        // 一个汉字 3 字节：11 个就是 33 字节
        assertEquals(
            ContentDraft.Invalid(ContentProblem.SSID_TOO_LONG),
            contentDraft(ContentKind.WIFI, ContentInputs(ssid = "网".repeat(11), password = "password1")),
        )
        ready(contentDraft(ContentKind.WIFI, ContentInputs(ssid = "a".repeat(32), password = "password1")))
        assertEquals(ContentDraft.Invalid(ContentProblem.PASSWORD_LENGTH), contentDraft(ContentKind.WIFI, ContentInputs(ssid = "Home", password = "1234567")))
        assertEquals(ContentDraft.Invalid(ContentProblem.PASSWORD_LENGTH), contentDraft(ContentKind.WIFI, ContentInputs(ssid = "Home", password = "a".repeat(64))))
        ready(contentDraft(ContentKind.WIFI, ContentInputs(ssid = "Home", password = "a".repeat(63))))
        assertEquals(ContentDraft.Invalid(ContentProblem.PASSWORD_CHARS), contentDraft(ContentKind.WIFI, ContentInputs(ssid = "Home", password = "密码密码密码密码")))
    }

    @Test fun `vcard escapes and skips empty lines`() {
        assertEquals(
            "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Li\\, Lei\\;\\\\x\\ny\r\nN:Li\\, Lei\\;\\\\x\\ny;;;;\r\nEMAIL:a@b.c\r\nEND:VCARD\r\n",
            vcard("Li, Lei;\\x\ny", "", "a@b.c"),
        )
        assertEquals("a\\nb", vcardEscape("a\r\nb"))
        assertEquals(
            "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:王\r\nN:王;;;;\r\nTEL:+86 10 1234\r\nEND:VCARD\r\n",
            vcard("王", "+86 10 1234", ""),
        )
    }

    @Test fun `contact validation and record`() {
        assertEquals(ContentDraft.Empty, contentDraft(ContentKind.CONTACT, ContentInputs()))
        assertEquals(ContentDraft.Invalid(ContentProblem.NAME_MISSING), contentDraft(ContentKind.CONTACT, ContentInputs(phone = "123")))
        assertEquals(ContentDraft.Invalid(ContentProblem.CONTACT_MISSING), contentDraft(ContentKind.CONTACT, ContentInputs(name = "王")))
        val d = ready(contentDraft(ContentKind.CONTACT, ContentInputs(name = " 王 ", phone = "123")))
        val record = d.records.single()
        assertEquals(2, record.tnf)
        assertEquals("text/vcard", record.type.toString(Charsets.US_ASCII))
        assertEquals(vcard("王", "123", ""), record.payload.toString(Charsets.UTF_8))
    }

    @Test fun `uri gets https added `() {
        val d = ready(contentDraft(ContentKind.URI, ContentInputs(uri = "example.com")))
        assertEquals(listOf(uriRecord("https://example.com")), d.records)
        assertEquals(16, d.sizeBytes)
        assertEquals("0010D1010C55046578616D706C652E636F6D", ndefFile(d.records).text())
        assertEquals(ContentDraft.Empty, contentDraft(ContentKind.URI, ContentInputs(uri = "  ")))
        assertEquals(ContentDraft.Invalid(ContentProblem.BAD_URI), contentDraft(ContentKind.URI, ContentInputs(uri = "exa mple.com")))
    }

    @Test fun `text up to the message limit and no further`() {
        assertEquals(ContentDraft.Empty, contentDraft(ContentKind.TEXT, ContentInputs(text = " \n")))
        // 长记录头 7 字节 + 语言标记 3 字节 + 正文
        val fits = ready(contentDraft(ContentKind.TEXT, ContentInputs(text = "a".repeat(2036))))
        assertEquals(NDEF_MESSAGE_MAX_BYTES, fits.sizeBytes)
        assertEquals(ContentDraft.Invalid(ContentProblem.TOO_LARGE), contentDraft(ContentKind.TEXT, ContentInputs(text = "a".repeat(2037))))
    }

    @Test fun `ndef file carries a two byte big endian length`() {
        val d = ready(contentDraft(ContentKind.TEXT, ContentInputs(text = "a".repeat(300))))
        val file = ndefFile(d.records)
        assertEquals(d.sizeBytes + 2, file.size)
        assertEquals(d.sizeBytes, ((file[0].toInt() and 0xFF) shl 8) or (file[1].toInt() and 0xFF))
        assertEquals(1, file[0].toInt())
    }

    @Test fun `the network name is read back from what this page writes`() {
        assertEquals("家里 5G", wifiSsid(wifiPayload("家里 5G", "password", open = false)))
        assertNull(wifiSsid(byteArrayOf(0x10, 0x0E, 0x00)))
        assertNull(wifiSsid(byteArrayOf()))
        // 长度比数据还长
        assertNull(wifiSsid(byteArrayOf(0x10, 0x0E, 0x00, 0x09, 0x10, 0x45)))
    }

    @Test fun `contact lines undo the escaping and skip the rest`() {
        assertEquals("张三, 李四\n10086\na@b.c", contactLines(vcard("张三, 李四", "10086", "a@b.c")))
        assertEquals("10010", contactLines("BEGIN:VCARD\r\nTEL;TYPE=CELL:10010\r\nEND:VCARD"))
        assertNull(contactLines("BEGIN:VCARD\r\nEND:VCARD"))
    }

    @Test fun `a new read confirms, a reset is silent`() {
        assertEquals(HapticKind.CONFIRM, readHaptic(0, 1))
        assertEquals(HapticKind.CONFIRM, readHaptic(2, 3))
        assertNull(readHaptic(3, 0))
        assertNull(readHaptic(1, 1))
    }
}
