package dev.toolbox.feature.usb

import androidx.annotation.StringRes
import dev.toolbox.R
import java.util.Locale

/*
 * USB 页面的纯数据：系统 USB 设备对象转成的快照、类代码的名称、串口芯片识别。不碰 Android 对象，单元测试覆盖。
 */

/** 一个接口（`UsbInterface`）。同一个接口号的不同备用设置在系统列表里各算一个。 */
data class UsbInterfaceInfo(
    val id: Int,
    val alternateSetting: Int,
    val interfaceClass: Int,
    val interfaceSubclass: Int,
    val interfaceProtocol: Int,
    val name: String? = null,
    val endpoints: List<EndpointDescriptor> = emptyList(),
)

/** 一个配置（`UsbConfiguration`）。[maxPowerMilliAmps] 是系统换算好的毫安数。 */
data class UsbConfigInfo(
    val id: Int,
    val maxPowerMilliAmps: Int,
    val selfPowered: Boolean,
    val remoteWakeup: Boolean,
    val interfaceCount: Int,
)

/**
 * 一台接入的 USB 设备的快照（`UsbDevice`），授权之前就能拿到的信息。
 *
 * @property name 系统给的设备路径（`/dev/bus/usb/001/002`），插拔之前唯一，用作键。
 * @property manufacturer 厂商名；设备没写或系统没读到时为 null。
 * @property product 产品名，同上。
 * @property version bcdDevice（系统已经格式化成「1.00」这种）。
 * @property interfaces 第一个配置的全部接口（含备用设置）。
 * @property hasPermission 本应用是否已经被允许访问这台设备。
 */
data class UsbDeviceSnapshot(
    val name: String,
    val vendorId: Int,
    val productId: Int,
    val deviceClass: Int,
    val deviceSubclass: Int,
    val deviceProtocol: Int,
    val manufacturer: String? = null,
    val product: String? = null,
    val version: String? = null,
    val configurations: List<UsbConfigInfo> = emptyList(),
    val interfaces: List<UsbInterfaceInfo> = emptyList(),
    val hasPermission: Boolean = false,
) {
    /** 端点总数（同一接口的备用设置不重复算）。 */
    val endpointCount: Int
        get() = interfaces.groupBy { it.id }.values.sumOf { alts -> alts.maxOf { it.endpoints.size } }

    /** 接口数（不算备用设置）。 */
    val interfaceCount: Int get() = interfaces.map { it.id }.distinct().size
}

/**
 * 授权以后才读得到的：序列号、原始描述符（里面有 USB 版本、端点 0 包长、类专用描述符）。
 * 读不到的项为 null。
 */
data class UsbDetails(
    val serial: String? = null,
    val descriptors: ParsedDescriptors? = null,
)

// ── 类代码 ──

/** USB-IF 定义的类代码（设备类、接口类共用一张表）。 */
enum class UsbClass(val code: Int, @StringRes val label: Int) {
    PER_INTERFACE(0x00, R.string.usb_class_per_interface),
    AUDIO(0x01, R.string.usb_class_audio),
    CDC(0x02, R.string.usb_class_cdc),
    HID(0x03, R.string.usb_class_hid),
    PHYSICAL(0x05, R.string.usb_class_physical),
    IMAGE(0x06, R.string.usb_class_image),
    PRINTER(0x07, R.string.usb_class_printer),
    MASS_STORAGE(0x08, R.string.usb_class_mass_storage),
    HUB(0x09, R.string.usb_class_hub),
    CDC_DATA(0x0A, R.string.usb_class_cdc_data),
    SMART_CARD(0x0B, R.string.usb_class_smart_card),
    CONTENT_SECURITY(0x0D, R.string.usb_class_content_security),
    VIDEO(0x0E, R.string.usb_class_video),
    HEALTHCARE(0x0F, R.string.usb_class_healthcare),
    AUDIO_VIDEO(0x10, R.string.usb_class_audio_video),
    BILLBOARD(0x11, R.string.usb_class_billboard),
    TYPE_C_BRIDGE(0x12, R.string.usb_class_type_c_bridge),
    DIAGNOSTIC(0xDC, R.string.usb_class_diagnostic),
    WIRELESS(0xE0, R.string.usb_class_wireless),
    MISCELLANEOUS(0xEF, R.string.usb_class_misc),
    APPLICATION(0xFE, R.string.usb_class_application),
    VENDOR(0xFF, R.string.usb_class_vendor),
    ;

    companion object {
        private val byCode = entries.associateBy { it.code }

        /** 不在表里的代码返回 null，页面只写十六进制。 */
        fun of(code: Int): UsbClass? = byCode[code and 0xFF]
    }
}

object UsbClassify {

    /**
     * 这台设备「是什么」：设备类写死了（不是 0、也不是「杂项 / 用接口关联」的 0xEF）就用设备类；
     * 否则看接口：有视频、音频、存储、HID 这类功能接口就用它（CDC 的数据接口只是配角，不拿来代表设备）。
     */
    fun primaryClass(s: UsbDeviceSnapshot): Int {
        if (s.deviceClass != UsbClass.PER_INTERFACE.code && s.deviceClass != UsbClass.MISCELLANEOUS.code) return s.deviceClass
        val classes = s.interfaces.map { it.interfaceClass }.distinct()
        return classes.firstOrNull { it != UsbClass.CDC_DATA.code } ?: classes.firstOrNull() ?: s.deviceClass
    }

    /** 有视频类（UVC）接口。 */
    fun isVideo(s: UsbDeviceSnapshot): Boolean = s.interfaces.any { it.interfaceClass == UsbClass.VIDEO.code }

    /** 页面上的设备名：产品名，没有时用厂商名；都没有为 null（页面写「USB 设备」）。 */
    fun displayName(s: UsbDeviceSnapshot): String? = s.product?.takeIf { it.isNotBlank() } ?: s.manufacturer?.takeIf { it.isNotBlank() }

    /** 推测速度：有原始描述符时连设备描述符一起看，没有时只看系统给的端点。 */
    fun speed(s: UsbDeviceSnapshot, details: UsbDetails?): UsbSpeedGuess {
        val parsed = details?.descriptors
        val endpoints = parsed?.endpoints?.takeIf { it.isNotEmpty() } ?: s.interfaces.flatMap { it.endpoints }
        return UsbSpeed.guess(parsed?.device, endpoints)
    }

    /**
     * 第一个配置声明的最大电流（mA）。系统给的数按 2 mA 一档换算；超高速设备是 8 mA 一档，
     * 有原始描述符并且推测是超高速时按描述符重算。没有配置时为 null。
     */
    fun maxPowerMilliAmps(s: UsbDeviceSnapshot, details: UsbDetails?): Int? {
        val config = details?.descriptors?.configurations?.firstOrNull()
        if (config != null && speed(s, details) == UsbSpeedGuess.SUPER) return config.maxPowerMilliAmps(superSpeed = true)
        return s.configurations.firstOrNull()?.maxPowerMilliAmps ?: config?.maxPowerMilliAmps(superSpeed = false)
    }
}

object UsbFormat {
    /** 字节数：一万以下写整数「B」，再大写一位小数的 KB、MB（1024 进制）。 */
    fun bytes(n: Long): String = when {
        n < 10_000 -> "$n\u00A0B"
        n < 10L * 1_048_576 -> String.format(Locale.ROOT, "%.1f\u00A0KB", n / 1_024.0)
        else -> String.format(Locale.ROOT, "%.1f\u00A0MB", n / 1_048_576.0)
    }
}

// ── 串口芯片 ──

/** 识别出来的串口芯片。只有 [CDC_ACM] 这一版能打开。 */
enum class SerialChip(@StringRes val label: Int) {
    CDC_ACM(R.string.usb_chip_cdc_acm),
    FTDI(R.string.usb_chip_ftdi),
    CH34X(R.string.usb_chip_ch34x),
    CP210X(R.string.usb_chip_cp210x),
    PL2303(R.string.usb_chip_pl2303),
    ;

    val supported: Boolean get() = this == CDC_ACM
}

object SerialChips {
    private const val VID_FTDI = 0x0403
    private const val VID_WCH = 0x1A86
    private const val VID_SILABS = 0x10C4
    private const val VID_PROLIFIC = 0x067B

    private val WCH_SERIAL = setOf(0x7523, 0x7522, 0x5523, 0x0445)
    private val SILABS_SERIAL = setOf(0xEA60, 0xEA61, 0xEA63, 0xEA70, 0xEA71, 0xEA80)
    private val PROLIFIC_SERIAL = setOf(0x2303, 0x23A3, 0x23B3, 0x23C3, 0x23D3, 0x23E3, 0x23F3)

    /**
     * 先看接口：有标准 CDC-ACM（通信类 / ACM 子类的控制接口 + 带一对批量端点的数据接口）就是 CDC-ACM，
     * 不管厂商是谁（WCH 的 CH9102、很多开发板都是）。否则按厂商号、产品号认几种常见的专有协议芯片。
     */
    fun identify(vendorId: Int, productId: Int, interfaces: List<UsbInterfaceInfo>): SerialChip? {
        if (CdcAcm.layout(interfaces) != null) return SerialChip.CDC_ACM
        return when (vendorId) {
            VID_FTDI -> SerialChip.FTDI
            VID_WCH -> SerialChip.CH34X.takeIf { productId in WCH_SERIAL }
            VID_SILABS -> SerialChip.CP210X.takeIf { productId in SILABS_SERIAL }
            VID_PROLIFIC -> SerialChip.PL2303.takeIf { productId in PROLIFIC_SERIAL }
            else -> null
        }
    }

    fun identify(s: UsbDeviceSnapshot): SerialChip? = identify(s.vendorId, s.productId, s.interfaces)
}
