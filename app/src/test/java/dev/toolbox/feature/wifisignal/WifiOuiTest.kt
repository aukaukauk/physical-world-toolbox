package dev.toolbox.feature.wifisignal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiOuiTest {

    @Test
    fun `oui is the first three bytes`() {
        assertEquals(0xA42BB0, OuiMath.ouiOf("a4:2b:b0:12:34:56"))
        assertEquals(0xA42BB0, OuiMath.ouiOf("A4-2B-B0-12-34-56"))
        assertFalse(OuiMath.isLocal("a4:2b:b0:12:34:56"))
    }

    @Test
    fun `local bit is detected and can be removed`() {
        assertTrue(OuiMath.isLocal("a6:2b:b0:12:34:56"))
        assertEquals(0xA42BB0, OuiMath.withoutLocalBit(OuiMath.ouiOf("a6:2b:b0:12:34:56")!!))
    }

    @Test
    fun `malformed addresses give null`() {
        assertNull(OuiMath.ouiOf("a4:2b:b0:12:34"))
        assertNull(OuiMath.ouiOf("a4:2b:zz:12:34:56"))
        assertNull(OuiMath.ouiOf("a42:b:b0:12:34:56"))
        assertNull(OuiMath.ouiOf(""))
        assertNull(OuiMath.ouiOf(null))
        assertFalse(OuiMath.isLocal("not a mac"))
    }

    @Test
    fun `oui text is upper case with colons`() {
        assertEquals("A4:2B:B0", OuiMath.ouiText(0xA42BB0))
        assertEquals("00:10:18", OuiMath.ouiText(0x001018))
    }

    @Test
    fun `index finds hits misses and both ends`() {
        val index = parseOuiTable(sequenceOf("001018\tBroadcom", "A42BB0\tTP-Link", "FCFFFF\tLast"))
        assertEquals("Broadcom", index.vendor(0x001018))
        assertEquals("TP-Link", index.vendor(0xA42BB0))
        assertEquals("Last", index.vendor(0xFCFFFF))
        assertNull(index.vendor(0x000000))
        assertNull(index.vendor(0xA42BB1))
        assertNull(index.vendor(0xFFFFFF))
    }

    @Test
    fun `table parsing sorts and skips bad lines`() {
        val index = parseOuiTable(
            sequenceOf(
                "FCFFFF\tLast",
                "not a line",
                "12345\tShort",
                "GGGGGG\tNot hex",
                "001018\t   ",
                " a42bb0 \t TP-Link ",
                "001018\tBroadcom",
                "001018\tDuplicate",
                "",
            ),
        )
        assertEquals(3, index.size)
        assertEquals("TP-Link", index.vendor(0xA42BB0))
        assertEquals("Broadcom", index.vendor(0x001018))
        assertEquals("Last", index.vendor(0xFCFFFF))
    }

    @Test
    fun `empty index finds nothing`() {
        assertEquals(0, OuiIndex.EMPTY.size)
        assertNull(OuiIndex.EMPTY.vendor(0x001018))
        assertNull(OuiIndex.EMPTY.vendor(0))
    }
}
