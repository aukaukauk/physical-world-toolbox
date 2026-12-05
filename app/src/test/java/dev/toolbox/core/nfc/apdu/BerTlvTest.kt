package dev.toolbox.core.nfc.apdu

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BerTlvTest {
    private fun hex(s: String) = s.hexToByteArray()

    @Test fun `single and two byte tags with their values`() {
        val tlvs = parseTlvs(hex("5A0212349F360200255F2A020156"))
        assertEquals(listOf(0x5A, 0x9F36, 0x5F2A), tlvs.map { it.tag })
        assertArrayEquals(hex("1234"), tlvs[0].value)
        assertArrayEquals(hex("0025"), tlvs.first(0x9F36)!!.value)
        assertArrayEquals(hex("9F36020025"), tlvs[1].raw)
        assertFalse(tlvs[0].constructed)
    }

    @Test fun `three byte tag`() {
        val tlv = parseTlvs(hex("DF810101AA")).single()
        assertEquals(0xDF8101, tlv.tag)
        assertArrayEquals(hex("AA"), tlv.value)
    }

    @Test fun `81 and 82 length forms`() {
        val long = "AB".repeat(0x90)
        val tlv = parseTlvs(hex("508190$long")).single()
        assertEquals(0x90, tlv.length)
        val longer = "CD".repeat(0x0123)
        val tlv2 = parseTlvs(hex("50820123$longer")).single()
        assertEquals(0x0123, tlv2.length)
    }

    @Test fun `nested templates are found deep`() {
        val fci = hex("6F1B8407A0000003331010A510500B554E494F4E504159204442870101")
        val outer = parseTlvs(fci).single()
        assertTrue(outer.constructed)
        assertEquals(listOf(0x84, 0xA5), outer.children().map { it.tag })
        assertArrayEquals("UNIONPAY DB".toByteArray(), findDeep(fci, 0x50))
        assertArrayEquals(hex("01"), findDeep(fci, 0x87))
        assertNull(findDeep(fci, 0x9F38))
    }

    @Test fun `padding bytes between objects are skipped`() {
        val tlvs = parseTlvs(hex("00005A01120000FFFF5F280201560000"))
        assertEquals(listOf(0x5A, 0x5F28), tlvs.map { it.tag })
    }

    @Test fun `findAllDeep keeps document order`() {
        val dir = hex("A510BF0C0D61054F03A0000161044F02A002")
        val aids = findAllDeep(dir, 0x4F).map { it.value.toHexString().uppercase() }
        assertEquals(listOf("A00001", "A002"), aids)
    }

    @Test fun `out of bounds throws`() {
        for (bad in listOf("5A0512", "9F", "5A", "5A83010203", "5A8101", "5A81", "DF81818181")) {
            try {
                parseTlvs(hex(bad))
                fail("没有抛：$bad")
            } catch (_: TlvFormatException) {
            }
        }
    }

    @Test fun `findDeep treats malformed data as missing`() {
        assertNull(findDeep(hex("5A05"), 0x5A))
    }

    @Test fun `data object list pairs tags with lengths`() {
        assertEquals(
            listOf(0x9F66 to 4, 0x9F02 to 6, 0x9F37 to 4, 0x5F2A to 2, 0x9A to 3),
            parseDol(hex("9F66049F02069F37045F2A029A03")),
        )
        try {
            parseDol(hex("9F66"))
            fail("没写长度应当抛")
        } catch (_: TlvFormatException) {
        }
    }
}
