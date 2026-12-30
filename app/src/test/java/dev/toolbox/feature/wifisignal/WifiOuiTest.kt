package dev.toolbox.feature.wifisignal

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiOuiTest {

    @Test
    fun `packed parsing preserves split semantics for separators signs and non ascii digits`() {
        val sample = "A4:2B-B0:12:34:56"
        fun original(value: String): List<Int>? {
            val parts = value.trim().split(':', '-')
            if (parts.size != 6 || parts.any { it.length != 2 }) return null
            return parts.map { it.toIntOrNull(16) ?: return null }
        }
        for (i in sample.indices) for (c in "gG:1AaB+ -0Ｆ５\t\u0000") {
            val v = "   " + sample.replaceRange(i, i + 1, c.toString()) + "\n"
            assertEquals(original(v), OuiMath.bytesOf(v)?.toList())
        }
        assertTrue(sameDevice(sample, "02-2b:b0-12-34-ff"))
        assertFalse(sameDevice(sample, "02-2b:b0-12-35-ff"))
        assertFalse(sameDevice(sample, "02-2b:b0-12-34-fZ"))
    }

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
        val index = OuiIndex("001018\tBroadcom\nA42BB0\tTP-Link\nFCFFFF\tLast\n".toByteArray())
        assertEquals("Broadcom", index.vendor(0x001018))
        assertEquals("TP-Link", index.vendor(0xA42BB0))
        assertEquals("Last", index.vendor(0xFCFFFF))
        assertNull(index.vendor(0x000000))
        assertNull(index.vendor(0xA42BB1))
        assertNull(index.vendor(0xFFFFFF))
    }

    /** 随应用带着的那份：格式对，前缀从小到大、不重复，每一家都查得到，没有「Private」这种没名字的。 */
    @Test
    fun `the bundled table is complete and in order`() {
        val bytes = File("src/main/assets/$OUI_ASSET").readBytes()
        val index = OuiIndex(bytes)
        val lines = String(bytes).removeSuffix("\n").split('\n')
        assertTrue(lines.size > 30_000)
        assertEquals('\n'.code.toByte(), bytes.last())
        val line = Regex("[0-9A-F]{6}\t\\S[^\t\r]*")
        assertEquals(emptyList<String>(), lines.filterNot(line::matches))
        val prefixes = lines.map { it.substring(0, 6).toInt(16) }
        assertEquals(prefixes.toSortedSet().toList(), prefixes)
        lines.forEachIndexed { i, text -> assertEquals(text.substring(7), index.vendor(prefixes[i])) }
        val known = prefixes.toHashSet()
        for (oui in 0..0xFFFFFF step 97) if (oui !in known) assertNull(index.vendor(oui))
        assertTrue(lines.none { it.substring(7).equals("Private", ignoreCase = true) })
        // 登记表里有几家的 & 写成了 &amp;，转的时候要还原
        assertEquals(emptyList<String>(), lines.filter { Regex("&#?\\w+;").containsMatchIn(it) })
        assertEquals("R&M AG", index.vendor(0x344F5C))
        assertEquals("Broadcom", index.vendor(0x001018))
    }

    @Test
    fun `an empty table finds nothing`() {
        val empty = OuiIndex(ByteArray(0))
        assertNull(empty.vendor(0x001018))
        assertNull(empty.vendor(0))
    }
}
