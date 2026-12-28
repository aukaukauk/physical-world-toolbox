package dev.toolbox.core.nfc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TagSummaryTest {
    @Test
    fun uidPreservesOrderLeadingZerosAndUnsignedBytes() {
        assertEquals("04:A2:00:FF", byteArrayOf(4, 0xa2.toByte(), 0, -1).tagHex(":"))
        assertEquals("4400", byteArrayOf(0x44, 0).tagHex())
        assertEquals("", byteArrayOf().tagHex(":"))
    }

    @Test
    fun everyByteReadsAsTwoUpperCaseDigits() {
        val all = ByteArray(256) { it.toByte() }
        val expected = all.map { "%02X".format(Locale.ROOT, it.toInt() and 0xff) }
        assertEquals(expected.joinToString(""), all.tagHex())
        assertEquals(expected.joinToString(" "), all.tagHex(" "))
    }

    @Test
    fun identifiesEachNtagFromItsCompleteVersion() {
        // NXP NTAG213/215/216 数据手册第 10.1 节表 28：GET_VERSION 的全部八字节（无 CRC）。
        fun response(storage: Int) = byteArrayOf(0, 4, 4, 2, 1, 0, storage.toByte(), 3)
        assertEquals("NTAG213", versionModel(response(0x0f)))
        assertEquals("NTAG215", versionModel(response(0x11)))
        assertEquals("NTAG216", versionModel(response(0x13)))
        assertNull(versionModel(response(0x12)))
        for (index in listOf(0, 1, 2, 3, 4, 5, 7)) {
            assertNull(versionModel(response(0x11).apply { this[index] = 0x7f }))
        }
        assertNull(versionModel(byteArrayOf(0)))
        assertNull(versionModel(response(0x0f) + 0))
    }

    @Test
    fun identifiesBothUltralightEv1CapacitanceOptions() {
        // NXP MF0ULX1 数据手册第 10.1 节表 15：容量代码与 17 pF / 50 pF 子类型。
        for (subtype in listOf<Byte>(1, 2)) {
            assertEquals("MIFARE Ultralight EV1 (48 B)", versionModel(byteArrayOf(0, 4, 3, subtype, 1, 0, 0x0b, 3)))
            assertEquals("MIFARE Ultralight EV1 (128 B)", versionModel(byteArrayOf(0, 4, 3, subtype, 1, 0, 0x0e, 3)))
        }
    }

    @Test
    fun usesActivationValuesOnlyAsFamilyHints() {
        // NXP AN10833 Rev. 3.9 表 3、4，ATQA 低字节先传输；Classic、Plus 的 SAK 可以相同。
        val type2 = byteArrayOf(0x44, 0)
        assertTrue(mayBeType2(0x00, type2))
        assertFalse(mayBeType2(0x08, type2))
        assertFalse(mayBeType2(0x00, byteArrayOf(0, 0x44)))
        assertFalse(mayBeType2(0x00, null))
        val typeA = listOf("NfcA")
        assertEquals("NFC-A（可能为 Type 2 标签）", tagFamilyLabel(typeA, 0, type2))
        for (sak in listOf(0x08, 0x18)) {
            assertEquals("MIFARE Classic / Plus 兼容卡", tagFamilyLabel(typeA, sak, byteArrayOf(4, 0)))
        }
        assertEquals("ISO 14443-4 (CPU 卡)", tagFamilyLabel(typeA, 0x60, null))
        assertEquals("ISO 14443-3 A", tagFamilyLabel(typeA, 0x24, null))
        assertEquals("ISO 14443-3 A", tagFamilyLabel(typeA, null, type2))
    }

    @Test
    fun usesProtocolNamesForOtherTechnologies() {
        assertEquals("ISO 14443-4 (CPU 卡)", tagFamilyLabel(listOf("NfcB", "IsoDep"), null, null))
        assertEquals("ISO 14443-3 B", tagFamilyLabel(listOf("NfcB"), null, null))
        assertEquals("FeliCa", tagFamilyLabel(listOf("NfcF", "Ndef"), null, null))
        assertEquals("ISO 15693 (NFC-V)", tagFamilyLabel(listOf("NfcV"), null, null))
        assertEquals("NFC 条码", tagFamilyLabel(listOf("NfcBarcode"), null, null))
        assertEquals("未知 NFC 标签", tagFamilyLabel(emptyList(), null, null))
    }

    @Test
    fun labelsPlatformReportedClassicGeometry() {
        // Android MifareClassic 的 SIZE_MINI、SIZE_1K、SIZE_2K、SIZE_4K 以字节表示。
        assertEquals("MIFARE Classic Mini", classicLabel("MIFARE Classic", 320))
        assertEquals("MIFARE Classic 1K", classicLabel("MIFARE Classic", 1024))
        assertEquals("MIFARE Plus 2K", classicLabel("MIFARE Plus", 2048))
        assertEquals("MIFARE Classic 4K", classicLabel("MIFARE Classic", 4096))
        assertEquals("MIFARE Pro", classicLabel("MIFARE Pro", 0))
    }
}
