package dev.toolbox.feature.beacon

import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiserState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class BeaconModelTest {

    private val draft = BeaconDraft(
        uuid = "01234567-89AB-CDEF-0123-456789ABCDEF",
        major = "258",
        minor = "65534",
        namespace = "00112233445566778899",
        instance = "AABBCCDDEEFF",
        payload = "01 02 03 04",
    )

    private fun problem(d: BeaconDraft): BeaconProblem? = (planBeacon(d) as? BeaconPlan.Invalid)?.problem

    @Test
    fun `valid drafts plan the expected sizes`() {
        assertEquals(27, (planBeacon(draft) as BeaconPlan.Ready).size)
        assertEquals(28, (planBeacon(draft.copy(format = BeaconFormat.EDDYSTONE)) as BeaconPlan.Ready).size)
        val custom = planBeacon(draft.copy(format = BeaconFormat.CUSTOM)) as BeaconPlan.Ready
        assertEquals(8, custom.size)
        assertEquals("07 FF FF FF 01 02 03 04", custom.bytes.hex())
    }

    @Test
    fun `iBeacon fields are checked`() {
        assertEquals(BeaconProblem.MAJOR_RANGE, problem(draft.copy(major = "65536")))
        assertEquals(BeaconProblem.MAJOR_RANGE, problem(draft.copy(major = "")))
        assertEquals(BeaconProblem.MINOR_RANGE, problem(draft.copy(minor = "70000")))
        assertEquals(BeaconProblem.UUID_FORMAT, problem(draft.copy(uuid = "01234567-89AB-CDEF-0123-456789ABCDE")))
        assertEquals(null, problem(draft.copy(major = "0", minor = "65535")))
    }

    @Test
    fun `Eddystone fields are checked`() {
        val e = draft.copy(format = BeaconFormat.EDDYSTONE)
        assertEquals(BeaconProblem.NAMESPACE_FORMAT, problem(e.copy(namespace = "001122")))
        assertEquals(BeaconProblem.INSTANCE_FORMAT, problem(e.copy(instance = "AABBCCDDEE")))
    }

    @Test
    fun `custom company ids are checked and blocked`() {
        val c = draft.copy(format = BeaconFormat.CUSTOM)
        assertEquals(BeaconProblem.BLOCKED_COMPANY, problem(c.copy(companyId = "004C")))
        assertEquals(BeaconProblem.BLOCKED_COMPANY, problem(c.copy(companyId = "0006")))
        assertEquals(null, problem(c.copy(companyId = "FFFF")))
        assertEquals(null, problem(c.copy(companyId = "0059")))
        assertEquals(BeaconProblem.COMPANY_FORMAT, problem(c.copy(companyId = "FFF")))
    }

    @Test
    fun `custom payload must be paired hex and fit`() {
        val c = draft.copy(format = BeaconFormat.CUSTOM)
        assertEquals(BeaconProblem.PAYLOAD_HEX, problem(c.copy(payload = "0G")))
        assertEquals(BeaconProblem.PAYLOAD_HEX, problem(c.copy(payload = "012")))
        val full = "AB ".repeat(27).trim()
        assertEquals(31, (planBeacon(c.copy(payload = full)) as BeaconPlan.Ready).size)
        val over = planBeacon(c.copy(payload = "AB".repeat(28))) as BeaconPlan.Invalid
        assertEquals(BeaconProblem.PAYLOAD_TOO_LONG, over.problem)
        assertEquals(1, over.overBy)
        // 空格不算
        assertEquals(
            (planBeacon(c.copy(payload = "0102")) as BeaconPlan.Ready).bytes,
            (planBeacon(c.copy(payload = " 01  02 ")) as BeaconPlan.Ready).bytes,
        )
        // 没有数据也能发：只剩公司编号
        assertEquals(4, (planBeacon(c.copy(payload = "")) as BeaconPlan.Ready).size)
    }

    @Test
    fun `input filters keep only allowed characters`() {
        assertEquals("01AB-CD", filterUuidInput("01ab-cdxz"))
        assertEquals(36, filterUuidInput("A".repeat(50)).length)
        assertEquals("12345", filterUInt16Input("12a345678"))
        assertEquals("FFFF", filterHexInput("0xffff", 4))
        assertEquals("ABCD", filterHexInput("abcdef", 4))
        assertEquals("004C", filterHexInput(" 0x00 4c", 4))
        assertEquals("01 AB", filterPayloadInput("01 ab!"))
        assertEquals(PAYLOAD_INPUT_MAX_CHARS, filterPayloadInput("A".repeat(200)).length)
    }

    @Test
    fun `payload filter drops pasted 0x prefixes with their zero`() {
        assertEquals("01 02", filterPayloadInput("0x01 0x02"))
        assertEquals("01020304", filterPayloadInput("0x01020304"))
        assertEquals("01 0A", filterPayloadInput("0x01, 0X0a"))
        assertEquals("0102", filterPayloadInput("0x01,0x02"))
        // 前面是十六进制数字时这个 0 是数据，只去掉 x
        assertEquals("10", filterPayloadInput("10x"))
        assertEquals("A0 01", filterPayloadInput("A0x 01"))
        // 粘贴的 C 数组写法发出去的字节和直接写「01 02」一样
        val c = draft.copy(format = BeaconFormat.CUSTOM)
        assertEquals(planBeacon(c.copy(payload = "01 02")), planBeacon(c.copy(payload = filterPayloadInput("0x01 0x02"))))
    }

    @Test
    fun `parsing numbers`() {
        assertEquals(65535, parseUInt16("65535"))
        assertEquals(null, parseUInt16("65536"))
        assertEquals(null, parseUInt16("-1"))
        assertEquals(0xFFFF, parseCompanyId("0xFFFF"))
        assertEquals(0x0059, parseCompanyId("0059"))
        assertEquals(null, parseCompanyId("59"))
    }

    @Test
    fun `elapsed and signed power formatting`() {
        assertEquals("00:00", formatElapsed(0))
        assertEquals("01:23", formatElapsed(83))
        assertEquals("1:02:05", formatElapsed(3725))
        assertEquals("−7", formatSignedDbm(-7))
        assertEquals("+1", formatSignedDbm(1))
        assertEquals("0", formatSignedDbm(0))
    }

    @Test
    fun `fresh drafts are valid in every format and differ between phones`() {
        val a = freshBeaconDraft(Random(1))
        val b = freshBeaconDraft(Random(2))
        for (format in BeaconFormat.entries) {
            assertTrue(format.name, planBeacon(a.copy(format = format)) is BeaconPlan.Ready)
        }
        assertNotEquals(a.uuid, b.uuid)
        assertNotEquals(a.payload, b.payload)
        assertEquals("FFFF", a.companyId)
        assertEquals(4, parseHex(a.payload)!!.size)
    }

    @Test
    fun `random uuid is a version 4 uuid`() {
        val u = randomBeaconUuid(Random(7))
        assertEquals(36, u.length)
        assertEquals('4', u[14])
        assertTrue(u[19] in "89AB")
    }

    private fun ui(
        present: Boolean = true,
        bluetoothOn: Boolean = true,
        d: BeaconDraft = draft,
        advertiser: AdvertiserState = AdvertiserState.Idle,
        loaded: Boolean = true,
    ) = BeaconUiState(present, bluetoothOn, d, planBeacon(d), advertiser, loaded = loaded)

    @Test
    fun `panel order is absent, permission, bluetooth, chip, main`() {
        assertEquals(BeaconPanel.ABSENT, beaconPanel(ui(present = false, bluetoothOn = false), permissionReady = false))
        assertEquals(BeaconPanel.PROMPT, beaconPanel(ui(bluetoothOn = false), permissionReady = false))
        assertEquals(BeaconPanel.BLUETOOTH_OFF, beaconPanel(ui(bluetoothOn = false), permissionReady = true))
        assertEquals(
            BeaconPanel.NO_ADVERTISER,
            beaconPanel(ui(advertiser = AdvertiserState.Failed(AdvertiseFailure.UNSUPPORTED, 5)), permissionReady = true),
        )
        assertEquals(BeaconPanel.MAIN, beaconPanel(ui(), permissionReady = true))
        assertEquals(
            BeaconPanel.MAIN,
            beaconPanel(ui(advertiser = AdvertiserState.Failed(AdvertiseFailure.TOO_MANY, 2)), permissionReady = true),
        )
    }

    @Test
    fun `cards show only beside the main panel once the draft is loaded`() {
        assertTrue(beaconShowsCards(BeaconPanel.MAIN, loaded = true))
        assertFalse(beaconShowsCards(BeaconPanel.MAIN, loaded = false))
        // 没权限时格式页签不在，卡片也不出
        assertFalse(beaconShowsCards(BeaconPanel.PROMPT, loaded = true))
        assertFalse(beaconShowsCards(BeaconPanel.ABSENT, loaded = true))
        assertFalse(beaconShowsCards(BeaconPanel.BLUETOOTH_OFF, loaded = true))
        assertFalse(beaconShowsCards(BeaconPanel.NO_ADVERTISER, loaded = true))
    }

    @Test
    fun `start button needs permission, bluetooth, a loaded valid draft`() {
        assertTrue(beaconToggleEnabled(ui(), permissionReady = true))
        assertFalse(beaconToggleEnabled(ui(), permissionReady = false))
        assertFalse(beaconToggleEnabled(ui(bluetoothOn = false), permissionReady = true))
        assertFalse(beaconToggleEnabled(ui(loaded = false), permissionReady = true))
        assertFalse(beaconToggleEnabled(ui(d = draft.copy(major = "")), permissionReady = true))
        assertFalse(
            beaconToggleEnabled(ui(advertiser = AdvertiserState.Failed(AdvertiseFailure.UNSUPPORTED, 5)), permissionReady = true),
        )
        // 进行中总能点「停止」
        assertTrue(beaconToggleEnabled(ui(advertiser = AdvertiserState.Starting), permissionReady = false))
        // 失败、被系统停了以后可以重发
        assertTrue(beaconToggleEnabled(ui(advertiser = AdvertiserState.Paused), permissionReady = true))
    }

    @Test
    fun `status line is read out on changes except while the elapsed time ticks`() {
        assertFalse(beaconStatusLive(AdvertiserState.Advertising(sinceMillis = 0L, txPowerDbm = -7)))
        assertTrue(beaconStatusLive(AdvertiserState.Idle))
        assertTrue(beaconStatusLive(AdvertiserState.Starting))
        assertTrue(beaconStatusLive(AdvertiserState.Paused))
        assertTrue(beaconStatusLive(AdvertiserState.Failed(AdvertiseFailure.TOO_MANY, 2)))
    }
}
