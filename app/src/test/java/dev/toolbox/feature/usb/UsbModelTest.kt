package dev.toolbox.feature.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbModelTest {

    private val bulkOut = EndpointDescriptor(0x02, 0x02, 64, 0)
    private val bulkIn = EndpointDescriptor(0x82, 0x02, 64, 0)
    private val notify = EndpointDescriptor(0x81, 0x03, 8, 16)

    private val acmInterfaces = listOf(
        UsbInterfaceInfo(0, 0, 0x02, 0x02, 0x01, endpoints = listOf(notify)),
        UsbInterfaceInfo(1, 0, 0x0A, 0x00, 0x00, endpoints = listOf(bulkOut, bulkIn)),
    )

    private fun snapshot(
        deviceClass: Int = 0xEF,
        interfaces: List<UsbInterfaceInfo> = acmInterfaces,
        vendorId: Int = 0x2E8A,
        productId: Int = 0x000A,
        permission: Boolean = true,
        product: String? = "Pico",
        manufacturer: String? = "Raspberry Pi",
        maxPower: Int? = 500,
        name: String = "/dev/bus/usb/001/002",
    ) = UsbDeviceSnapshot(
        name = name,
        vendorId = vendorId,
        productId = productId,
        deviceClass = deviceClass,
        manufacturer = manufacturer,
        product = product,
        configurations = listOfNotNull(maxPower?.let { UsbConfigInfo(it, selfPowered = false, remoteWakeup = false) }),
        interfaces = interfaces,
        hasPermission = permission,
    )

    @Test
    fun countsInterfacesAndEndpointsWithoutAlternateSettings() {
        val s = snapshot(
            interfaces = listOf(
                UsbInterfaceInfo(0, 0, 0x0E, 0x01, 0, endpoints = listOf(notify)),
                UsbInterfaceInfo(1, 0, 0x0E, 0x02, 0),
                UsbInterfaceInfo(1, 1, 0x0E, 0x02, 0, endpoints = listOf(EndpointDescriptor(0x82, 0x05, 0x1400, 1))),
                UsbInterfaceInfo(1, 2, 0x0E, 0x02, 0, endpoints = listOf(EndpointDescriptor(0x82, 0x05, 0x0C00, 1))),
            ),
        )
        assertEquals(2, s.interfaceCount)
        assertEquals(2, s.endpointCount)
    }

    @Test
    fun primaryClassPrefersFunctionInterfaces() {
        assertEquals(0xFF, UsbClassify.primaryClass(snapshot(deviceClass = 0xFF)))
        assertEquals(0x02, UsbClassify.primaryClass(snapshot(deviceClass = 0x00, interfaces = acmInterfaces.reversed())))
        assertEquals(0x0A, UsbClassify.primaryClass(snapshot(deviceClass = 0x00, interfaces = listOf(acmInterfaces[1]))))
        assertEquals(0x00, UsbClassify.primaryClass(snapshot(deviceClass = 0x00, interfaces = emptyList())))
        val camera = listOf(UsbInterfaceInfo(0, 0, 0x0E, 0x01, 0), UsbInterfaceInfo(2, 0, 0x01, 0x01, 0))
        assertEquals(0x0E, UsbClassify.primaryClass(snapshot(deviceClass = 0xEF, interfaces = camera)))
        assertTrue(UsbClassify.isVideo(snapshot(interfaces = camera)))
        assertFalse(UsbClassify.isVideo(snapshot()))
    }

    @Test
    fun displayNameFallsBackToManufacturer() {
        assertEquals("Pico", UsbClassify.displayName(snapshot()))
        assertEquals("Raspberry Pi", UsbClassify.displayName(snapshot(product = " ")))
        assertNull(UsbClassify.displayName(snapshot(product = null, manufacturer = null)))
    }

    @Test
    fun classTableLookup() {
        assertEquals(UsbClass.VIDEO, UsbClass.of(0x0E))
        assertEquals(UsbClass.VENDOR, UsbClass.of(0x1FF))
        assertEquals(UsbClass.MISCELLANEOUS, UsbClass.of(0xEF))
        assertNull(UsbClass.of(0x04))
        assertEquals(UsbClass.entries.size, UsbClass.entries.map { it.code }.distinct().size)
    }

    private fun superSpeedDetails(maxPowerRaw: Int) = UsbDetails(
        descriptors = ParsedDescriptors(
            device = DeviceDescriptor(usbVersion = 0x0320, maxPacketSize0 = 9, deviceVersion = 0x3100),
            configurations = listOf(ConfigurationDescriptor(maxPowerRaw)),
            skipped = 0,
            truncated = false,
            byteCount = 62,
        ),
    )

    @Test
    fun maxPowerUsesSuperSpeedUnitsWhenKnown() {
        assertEquals(500, UsbClassify.maxPowerMilliAmps(snapshot(), null))
        // 系统按 2 mA 一档算成 224，超高速设备其实是 8 mA 一档
        assertEquals(896, UsbClassify.maxPowerMilliAmps(snapshot(maxPower = 224), superSpeedDetails(112)))
        assertNull(UsbClassify.maxPowerMilliAmps(snapshot(maxPower = null), null))
        // 还没授权、只有系统给的端点：批量端点 1024 字节就是超高速，系统给的 224 是按 2 mA 算的
        val bulk = UsbInterfaceInfo(0, 0, 0x08, 0x06, 0x50, endpoints = listOf(EndpointDescriptor(0x81, 0x02, 1024, 0)))
        assertEquals(896, UsbClassify.maxPowerMilliAmps(snapshot(maxPower = 224, interfaces = listOf(bulk)), null))
    }

    @Test
    fun formatsByteCounts() {
        assertEquals("0\u00A0B", UsbFormat.bytes(0))
        assertEquals("9999\u00A0B", UsbFormat.bytes(9_999))
        assertEquals("9.8\u00A0KB", UsbFormat.bytes(10_000))
        assertEquals("1024.0\u00A0KB", UsbFormat.bytes(1_048_576))
        assertEquals("10.0\u00A0MB", UsbFormat.bytes(10L * 1_048_576))
    }

    // ── 外接相机 ──

    @Test
    fun choosesPreviewSize() {
        val sizes = listOf(PixelSize(3840, 2160), PixelSize(1920, 1080), PixelSize(1280, 720), PixelSize(640, 480))
        assertEquals(PixelSize(1920, 1080), PreviewSizing.choose(sizes))
        assertEquals(PixelSize(1280, 720), PreviewSizing.choose(sizes, maxPixels = 1_280L * 960))
        assertEquals(PixelSize(4000, 3000), PreviewSizing.choose(listOf(PixelSize(4000, 3000), PixelSize(5000, 4000))))
        assertEquals(PixelSize(1280, 720), PreviewSizing.choose(listOf(PixelSize(720, 1280), PixelSize(1280, 720))))
        assertNull(PreviewSizing.choose(emptyList()))
    }

    @Test
    fun frameDurationToFps() {
        assertEquals(30, PreviewSizing.fps(33_333_333))
        assertEquals(60, PreviewSizing.fps(16_666_667))
        assertEquals(15, PreviewSizing.fps(66_666_667))
        assertNull(PreviewSizing.fps(0))
        assertNull(PreviewSizing.fps(-1))
        assertNull(PreviewSizing.fps(100))
    }

    // ── 主按钮 ──

    private val ch340 = snapshot(
        deviceClass = 0xFF,
        vendorId = 0x1A86,
        productId = 0x7523,
        interfaces = listOf(UsbInterfaceInfo(0, 0, 0xFF, 0x01, 0x02, endpoints = listOf(bulkIn, bulkOut))),
        name = "/dev/bus/usb/001/003",
    )
    private val storage = snapshot(
        deviceClass = 0x00,
        vendorId = 0x0781,
        productId = 0x5581,
        interfaces = listOf(UsbInterfaceInfo(0, 0, 0x08, 0x06, 0x50, endpoints = listOf(bulkIn, bulkOut))),
        name = "/dev/bus/usb/001/004",
    )
    private val camera = ExternalCameraInfo("5", listOf(PixelSize(1280, 720)), PixelSize(1280, 720), 30)

    private fun state(device: UsbDeviceSnapshot?, tab: UsbTab = UsbTab.DESCRIPTORS, serial: SerialStatus = SerialStatus.Closed) =
        UsbUiState(loaded = true, devices = listOfNotNull(device), selected = device?.name, tab = tab, serial = serial)

    @Test
    fun primaryActionWithoutDevices() {
        assertNull(UsbUiState(loaded = true).primary)
        assertNull(UsbUiState(hostSupported = false, loaded = true).primary)
    }

    @Test
    fun primaryActionForSerialDevices() {
        assertEquals(UsbPrimary.AUTHORIZE, state(snapshot(permission = false)).primary)
        assertEquals(UsbPrimary.AUTHORIZE, state(snapshot(permission = false), UsbTab.TERMINAL).primary)
        assertEquals(UsbPrimary.OPEN_SERIAL, state(snapshot()).primary)
        assertEquals(UsbPrimary.OPEN_SERIAL, state(snapshot(), UsbTab.TERMINAL).primary)
        assertEquals(UsbPrimary.OPENING_SERIAL, state(snapshot(), UsbTab.TERMINAL, SerialStatus.Opening).primary)
        assertEquals(UsbPrimary.CLOSE_SERIAL, state(snapshot(), UsbTab.DESCRIPTORS, SerialStatus.Open).primary)
        assertEquals(UsbPrimary.OPEN_SERIAL, state(snapshot(), UsbTab.TERMINAL, SerialStatus.Lost).primary)
        // 认得出芯片但这一版打不开：没有按钮，「串口」一栏里写原因
        assertNull(state(ch340, UsbTab.TERMINAL).primary)
        assertEquals(SerialChip.CH34X, state(ch340).chip)
    }

    @Test
    fun primaryActionForOtherDevices() {
        assertNull(state(storage).primary)
        assertNull(state(storage).chip)
    }

    @Test
    fun primaryActionOnCameraTabIgnoresUsbPermission() {
        val withCamera = state(snapshot(permission = false), UsbTab.CAMERA).copy(cameras = listOf(camera))
        assertEquals(UsbPrimary.OPEN_PREVIEW, withCamera.primary)
        assertEquals(UsbPrimary.CLOSE_PREVIEW, withCamera.copy(previewOn = true).primary)
        // 有视频接口、系统没接成相机：没什么可点
        assertNull(state(webcam, UsbTab.CAMERA).primary)
    }

    private val webcam = snapshot(deviceClass = 0xEF, interfaces = listOf(UsbInterfaceInfo(0, 0, 0x0E, 0x01, 0x00)))

    @Test
    fun onlyTabsTheDeviceHasAreShown() {
        assertEquals(emptyList<UsbTab>(), state(null).tabs)
        assertEquals(listOf(UsbTab.DESCRIPTORS), state(storage).tabs)
        assertEquals(listOf(UsbTab.DESCRIPTORS, UsbTab.TERMINAL), state(snapshot()).tabs)
        assertEquals(listOf(UsbTab.DESCRIPTORS, UsbTab.TERMINAL), state(ch340).tabs)
        assertEquals(listOf(UsbTab.DESCRIPTORS, UsbTab.CAMERA), state(webcam).tabs)
        // 上次停在「串口」，换成一台没有串口的
        assertEquals(UsbTab.DESCRIPTORS, state(storage, UsbTab.TERMINAL).shownTab)
        assertEquals(UsbTab.TERMINAL, state(snapshot(), UsbTab.TERMINAL).shownTab)
    }

    @Test
    fun speedRates() {
        assertEquals(listOf("≤12", "12", "480", "≥5", null), UsbSpeedGuess.entries.map { it.rate })
        assertEquals(listOf(UsbSpeedGuess.SUPER), UsbSpeedGuess.entries.filter { it.gigabit })
    }

    @Test
    fun selectedCameraFallsBackToFirst() {
        val other = camera.copy(id = "6")
        val s = state(snapshot(), UsbTab.CAMERA).copy(cameras = listOf(camera, other))
        assertEquals("5", s.camera?.id)
        assertEquals("6", s.copy(selectedCamera = "6").camera?.id)
        assertEquals("5", s.copy(selectedCamera = "gone").camera?.id)
        assertNull(state(snapshot()).camera)
    }

    @Test
    fun selectedDeviceIsLookedUpByName() {
        val s = UsbUiState(loaded = true, devices = listOf(snapshot(), ch340), selected = ch340.name)
        assertEquals(ch340, s.device)
        assertNull(s.copy(selected = "/dev/bus/usb/009/009").device)
    }
}
