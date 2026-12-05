package dev.toolbox.feature.tagemu

import dev.toolbox.core.nfc.NfcAvailability
import dev.toolbox.core.nfc.encodeNdefMessage
import dev.toolbox.core.nfc.hce.NDEF_MESSAGE_MAX_BYTES
import dev.toolbox.ui.haptics.HapticKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagEmuModelsTest {
    private fun ByteArray.text() = toHexString().uppercase()

    private fun ready(draft: EmuDraft): EmuDraft.Ready {
        assertTrue("expected Ready, got $draft", draft is EmuDraft.Ready)
        return draft as EmuDraft.Ready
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
        val d = ready(emuDraft(EmuKind.WIFI, EmuInputs(ssid = "Home", password = "password1")))
        val record = d.records.single()
        assertEquals(2, record.tnf)
        assertEquals("application/vnd.wfa.wsc", record.type.toString(Charsets.US_ASCII))
        assertEquals(encodeNdefMessage(d.records).size, d.sizeBytes)
        assertNull(d.summary)
    }

    @Test fun `open wifi ignores the password field`() {
        ready(emuDraft(EmuKind.WIFI, EmuInputs(ssid = "Cafe", password = "short", security = WifiSecurity.OPEN)))
    }

    @Test fun `wifi validation`() {
        assertEquals(EmuDraft.Empty, emuDraft(EmuKind.WIFI, EmuInputs()))
        assertEquals(EmuDraft.Invalid(EmuProblem.SSID_MISSING), emuDraft(EmuKind.WIFI, EmuInputs(password = "password1")))
        assertEquals(
            EmuDraft.Invalid(EmuProblem.SSID_TOO_LONG),
            emuDraft(EmuKind.WIFI, EmuInputs(ssid = "a".repeat(33), password = "password1")),
        )
        // 一个汉字 3 字节：11 个就是 33 字节
        assertEquals(
            EmuDraft.Invalid(EmuProblem.SSID_TOO_LONG),
            emuDraft(EmuKind.WIFI, EmuInputs(ssid = "网".repeat(11), password = "password1")),
        )
        ready(emuDraft(EmuKind.WIFI, EmuInputs(ssid = "a".repeat(32), password = "password1")))
        assertEquals(EmuDraft.Invalid(EmuProblem.PASSWORD_LENGTH), emuDraft(EmuKind.WIFI, EmuInputs(ssid = "Home", password = "1234567")))
        assertEquals(EmuDraft.Invalid(EmuProblem.PASSWORD_LENGTH), emuDraft(EmuKind.WIFI, EmuInputs(ssid = "Home", password = "a".repeat(64))))
        ready(emuDraft(EmuKind.WIFI, EmuInputs(ssid = "Home", password = "a".repeat(63))))
        assertEquals(EmuDraft.Invalid(EmuProblem.PASSWORD_CHARS), emuDraft(EmuKind.WIFI, EmuInputs(ssid = "Home", password = "密码密码密码密码")))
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
        assertEquals(EmuDraft.Empty, emuDraft(EmuKind.CONTACT, EmuInputs()))
        assertEquals(EmuDraft.Invalid(EmuProblem.NAME_MISSING), emuDraft(EmuKind.CONTACT, EmuInputs(phone = "123")))
        assertEquals(EmuDraft.Invalid(EmuProblem.CONTACT_MISSING), emuDraft(EmuKind.CONTACT, EmuInputs(name = "王")))
        val d = ready(emuDraft(EmuKind.CONTACT, EmuInputs(name = " 王 ", phone = "123")))
        val record = d.records.single()
        assertEquals(2, record.tnf)
        assertEquals("text/vcard", record.type.toString(Charsets.US_ASCII))
        assertEquals(vcard("王", "123", ""), record.payload.toString(Charsets.UTF_8))
    }

    @Test fun `uri gets https added and the summary shows it`() {
        val d = ready(emuDraft(EmuKind.URI, EmuInputs(uri = "example.com")))
        assertEquals("https://example.com", d.summary)
        assertEquals(16, d.sizeBytes)
        assertEquals("0010D1010C55046578616D706C652E636F6D", ndefFile(d.records).text())
        assertEquals(EmuDraft.Empty, emuDraft(EmuKind.URI, EmuInputs(uri = "  ")))
        assertEquals(EmuDraft.Invalid(EmuProblem.BAD_URI), emuDraft(EmuKind.URI, EmuInputs(uri = "exa mple.com")))
    }

    @Test fun `text up to the message limit and no further`() {
        assertEquals(EmuDraft.Empty, emuDraft(EmuKind.TEXT, EmuInputs(text = " \n")))
        // 长记录头 7 字节 + 语言标记 3 字节 + 正文
        val fits = ready(emuDraft(EmuKind.TEXT, EmuInputs(text = "a".repeat(2036))))
        assertEquals(NDEF_MESSAGE_MAX_BYTES, fits.sizeBytes)
        assertEquals(EmuDraft.Invalid(EmuProblem.TOO_LARGE), emuDraft(EmuKind.TEXT, EmuInputs(text = "a".repeat(2037))))
    }

    @Test fun `ndef file carries a two byte big endian length`() {
        val d = ready(emuDraft(EmuKind.TEXT, EmuInputs(text = "a".repeat(300))))
        val file = ndefFile(d.records)
        assertEquals(d.sizeBytes + 2, file.size)
        assertEquals(d.sizeBytes, ((file[0].toInt() and 0xFF) shl 8) or (file[1].toInt() and 0xFF))
        assertEquals(1, file[0].toInt())
    }

    @Test fun `availability order`() {
        assertEquals(EmuAvailability.NO_NFC, emuAvailability(NfcAvailability.UNSUPPORTED, supportsHce = true))
        assertEquals(EmuAvailability.NO_HCE, emuAvailability(NfcAvailability.DISABLED, supportsHce = false))
        assertEquals(EmuAvailability.NO_HCE, emuAvailability(NfcAvailability.READY, supportsHce = false))
        assertEquals(EmuAvailability.DISABLED, emuAvailability(NfcAvailability.DISABLED, supportsHce = true))
        assertEquals(EmuAvailability.READY, emuAvailability(NfcAvailability.READY, supportsHce = true))
    }

    @Test fun `a new read confirms, a reset is silent`() {
        assertEquals(HapticKind.CONFIRM, readHaptic(0, 1))
        assertEquals(HapticKind.CONFIRM, readHaptic(2, 3))
        assertNull(readHaptic(3, 0))
        assertNull(readHaptic(1, 1))
    }
}
