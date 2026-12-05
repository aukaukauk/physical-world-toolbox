package dev.toolbox.feature.blescan.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppleContinuityTest {

    /** 耳机消息：类型 0x07、长度 0x19，内容 25 字节。 */
    private fun proximity(model: IntArray, status: Int, battery: Int, chargeAndCase: Int) =
        intArrayOf(0x07, 0x19, 0x01, *model, status, battery, chargeAndCase, 0x01, 0x00, 0x00, *zeros(16))

    private fun facts(t: BleTranslation) = t.facts.associate { it.label to it.value }

    @Test
    fun `airpods pro with left in the low nibble`() {
        val t = appleTranslations(bytes(*proximity(intArrayOf(0x0E, 0x20), 0x2B, 0x99, 0x8F))).single()
        assertEquals(BleKind.AIRPODS, t.kind)
        assertEquals("AirPods Pro", t.title)
        assertEquals(BleOrigin.APPLE, t.origin)
        val f = facts(t)
        assertEquals(FactValue.Level(90, false), f[FactLabel.LEFT])
        assertEquals(FactValue.Level(90, false), f[FactLabel.RIGHT])
        assertEquals(FactValue.Level(null, false), f[FactLabel.CASE])
        // 行里只写左右耳
        assertEquals(listOf(FactLabel.LEFT, FactLabel.RIGHT), t.facts.filter { it.inRow }.map { it.label })
    }

    @Test
    fun `left and right swap when the status bit is clear, charge bits too`() {
        // 状态 0x0B：那一位为 0，左耳在高半字节；充电位 0x20 原本是右耳，对调后是左耳
        val t = appleTranslations(bytes(*proximity(intArrayOf(0x0E, 0x20), 0x0B, 0x58, 0x25))).single()
        val f = facts(t)
        assertEquals(FactValue.Level(50, true), f[FactLabel.LEFT])
        assertEquals(FactValue.Level(80, false), f[FactLabel.RIGHT])
        assertEquals(FactValue.Level(50, false), f[FactLabel.CASE])
    }

    @Test
    fun `charge bits follow left in the low nibble`() {
        val t = appleTranslations(bytes(*proximity(intArrayOf(0x0E, 0x20), 0x2B, 0x99, 0x7A))).single()
        val f = facts(t)
        assertEquals(FactValue.Level(90, true), f[FactLabel.LEFT])
        assertEquals(FactValue.Level(90, true), f[FactLabel.RIGHT])
        assertEquals(FactValue.Level(100, true), f[FactLabel.CASE])
    }

    @Test
    fun `unknown nibble is null`() {
        val t = appleTranslations(bytes(*proximity(intArrayOf(0x0E, 0x20), 0x2B, 0xF9, 0x0F))).single()
        assertEquals(FactValue.Level(null, false), facts(t)[FactLabel.RIGHT])
        assertEquals(90, nibbleLevel(9))
        assertEquals(0, nibbleLevel(0))
        assertEquals(100, nibbleLevel(10))
        assertNull(nibbleLevel(11))
        assertNull(nibbleLevel(15))
    }

    @Test
    fun `unknown model keeps a generic name with the model code`() {
        val t = appleTranslations(bytes(*proximity(intArrayOf(0xFF, 0xFF), 0x2B, 0x99, 0x8F))).single()
        assertEquals(BleKind.AIRPODS, t.kind)
        assertTrue(t.title, t.title.contains("FFFF"))
    }

    @Test
    fun `single unit headphones have one battery level`() {
        val t = appleTranslations(bytes(*proximity(intArrayOf(0x0A, 0x20), 0x2B, 0x97, 0x8F))).single()
        assertEquals("AirPods Max", t.title)
        assertEquals(listOf(FactLabel.BATTERY), t.facts.map { it.label })
        assertEquals(FactValue.Level(70, false), t.facts.single().value)
    }

    @Test
    fun `other message types become one apple device without activity state`() {
        val data = intArrayOf(0x10, 0x05, 0x01, 0x18, 0x2C, 0x5A, 0x11, 0x0C, 0x0E, *zeros(14))
        val t = appleTranslations(bytes(*data)).single()
        assertEquals(BleKind.APPLE_DEVICE, t.kind)
        assertEquals(listOf(FactLabel.ADVERT_TYPE), t.facts.map { it.label })
        assertEquals(FactValue.Text("Nearby Info · Handoff"), t.facts.single().value)
    }

    @Test
    fun `ibeacon inside apple data`() {
        val data = intArrayOf(0x02, 0x15, *IntArray(16) { it }, 0x00, 0x01, 0x00, 0x2A, 0xC5)
        val t = appleTranslations(bytes(*data)).single()
        assertEquals(BleKind.IBEACON, t.kind)
        val f = facts(t)
        assertEquals(FactValue.Text("00010203-0405-0607-0809-0A0B0C0D0E0F"), f[FactLabel.UUID])
        assertEquals(FactValue.Text("1"), f[FactLabel.MAJOR])
        assertEquals(FactValue.Text("42"), f[FactLabel.MINOR])
        assertEquals(FactValue.Quantity(-59.0, 0, FactUnit.DBM), f[FactLabel.MEASURED_POWER])
    }

    @Test
    fun `find my alone is left to the tracker check`() {
        assertTrue(appleTranslations(bytes(0x12, 0x02, 0x24, 0x00)).isEmpty())
    }

    @Test
    fun `a length past the end stops without throwing and keeps what came before`() {
        val messages = continuityMessages(bytes(0x10, 0x02, 0xAA, 0xBB, 0x0C, 0x09, 0x01))
        assertEquals(1, messages.size)
        assertEquals(0x10, messages[0].first)
        assertEquals(bytes(0xAA, 0xBB), messages[0].second)
        assertTrue(continuityMessages(bytes()).isEmpty())
        assertTrue(continuityMessages(bytes(0x07)).isEmpty())
        // 截断的耳机消息：拆不出来，也不抛
        assertTrue(appleTranslations(bytes(0x07, 0x19, 0x01, 0x0E)).isEmpty())
        // 长度够拆出来、但内容不够 6 字节的耳机消息
        assertTrue(appleTranslations(bytes(0x07, 0x03, 0x01, 0x0E, 0x20)).isEmpty())
    }
}
