package dev.toolbox.feature.blescan.classic

import java.util.Locale

/*
 * 经典蓝牙里两套公开编号的解码，纯 Kotlin：设备类别（Class of Device，24 位）和服务的 UUID。
 * 编号都出自蓝牙技术联盟公开的 Assigned Numbers。
 */

/**
 * 设备类别说的「这是什么东西」。由主类（第 8–12 位）和子类（第 2–7 位）一起决定；
 * 主类是「杂项」「未分类」或者不认识的值时没有种类。
 */
enum class BtKind {
    // 电脑
    COMPUTER, LAPTOP, TABLET, HANDHELD, WEARABLE_COMPUTER,

    // 电话
    PHONE, CORDLESS_PHONE, MODEM,

    // 网络接入点
    NETWORK,

    // 音视频
    HEADSET, HANDSFREE, MICROPHONE, SPEAKER, PORTABLE_AUDIO, CAR_AUDIO, SET_TOP_BOX, HIFI, VIDEO_RECORDER,
    VIDEO_CAMERA, MONITOR, TV, VIDEO_CONFERENCE, GAME_AUDIO, AUDIO_VIDEO,

    // 外设
    KEYBOARD, MOUSE, KEYBOARD_MOUSE, JOYSTICK, GAMEPAD, REMOTE, SENSOR, DRAWING_TABLET, CARD_READER, PEN,
    HANDHELD_SCANNER, GESTURE, PERIPHERAL,

    // 图像
    PRINTER, SCANNER, CAMERA, DISPLAY, IMAGING,

    // 穿戴
    WATCH, PAGER, JACKET, HELMET, GLASSES, WEARABLE,

    // 玩具
    ROBOT, TOY_VEHICLE, DOLL, GAME, TOY,

    // 健康
    BLOOD_PRESSURE, THERMOMETER, SCALE, GLUCOSE, OXIMETER, HEART_RATE, STEP_COUNTER, HEALTH,
}

/**
 * 设备类别里的服务类（第 13–23 位），一台设备可以同时有好几个。
 *
 * @property bit 在 24 位设备类别里的位号。
 */
enum class BtServiceClass(val bit: Int) {
    LIMITED_DISCOVERABLE(13),
    LE_AUDIO(14),
    POSITIONING(16),
    NETWORKING(17),
    RENDERING(18),
    CAPTURING(19),
    OBJECT_TRANSFER(20),
    AUDIO(21),
    TELEPHONY(22),
    INFORMATION(23),
}

/** 设备类别只有低 24 位有意义。 */
const val BT_COD_MASK = 0xFFFFFF

/** 主类：第 8–12 位。 */
fun btCodMajor(cod: Int): Int = (cod ushr 8) and 0x1F

/** 子类：第 2–7 位，含义随主类变。 */
fun btCodMinor(cod: Int): Int = (cod ushr 2) and 0x3F

/** 设备类别写成 0x 加六位十六进制（「0x5A020C」）。 */
fun btCodHex(cod: Int): String = String.format(Locale.ROOT, "0x%06X", cod and BT_COD_MASK)

/** 设备类别里置位的服务类，按位号从低到高。 */
fun btServiceClasses(cod: Int): List<BtServiceClass> = BtServiceClass.entries.filter { cod and (1 shl it.bit) != 0 }

/** 设备类别对应的种类；认不出或设备没说（杂项、未分类）时为 null。 */
fun btKind(cod: Int): BtKind? {
    val minor = btCodMinor(cod)
    return when (btCodMajor(cod)) {
        MAJOR_COMPUTER -> when (minor) {
            3 -> BtKind.LAPTOP
            4, 5 -> BtKind.HANDHELD
            6 -> BtKind.WEARABLE_COMPUTER
            7 -> BtKind.TABLET
            else -> BtKind.COMPUTER
        }
        MAJOR_PHONE -> when (minor) {
            2 -> BtKind.CORDLESS_PHONE
            4, 5 -> BtKind.MODEM
            else -> BtKind.PHONE
        }
        MAJOR_NETWORK -> BtKind.NETWORK
        MAJOR_AUDIO_VIDEO -> when (minor) {
            1, 6 -> BtKind.HEADSET
            2 -> BtKind.HANDSFREE
            4 -> BtKind.MICROPHONE
            5 -> BtKind.SPEAKER
            7 -> BtKind.PORTABLE_AUDIO
            8 -> BtKind.CAR_AUDIO
            9 -> BtKind.SET_TOP_BOX
            10 -> BtKind.HIFI
            11 -> BtKind.VIDEO_RECORDER
            12, 13 -> BtKind.VIDEO_CAMERA
            14 -> BtKind.MONITOR
            15 -> BtKind.TV
            16 -> BtKind.VIDEO_CONFERENCE
            18 -> BtKind.GAME_AUDIO
            else -> BtKind.AUDIO_VIDEO
        }
        MAJOR_PERIPHERAL -> peripheralKind(minor)
        MAJOR_IMAGING -> when {
            // 子类是四个标志位，可以同时置位；按打印机、扫描仪、相机、显示的顺序取第一个
            minor and 0x20 != 0 -> BtKind.PRINTER
            minor and 0x10 != 0 -> BtKind.SCANNER
            minor and 0x08 != 0 -> BtKind.CAMERA
            minor and 0x04 != 0 -> BtKind.DISPLAY
            else -> BtKind.IMAGING
        }
        MAJOR_WEARABLE -> when (minor) {
            1 -> BtKind.WATCH
            2 -> BtKind.PAGER
            3 -> BtKind.JACKET
            4 -> BtKind.HELMET
            5 -> BtKind.GLASSES
            else -> BtKind.WEARABLE
        }
        MAJOR_TOY -> when (minor) {
            1 -> BtKind.ROBOT
            2 -> BtKind.TOY_VEHICLE
            3 -> BtKind.DOLL
            4 -> BtKind.GAMEPAD
            5 -> BtKind.GAME
            else -> BtKind.TOY
        }
        MAJOR_HEALTH -> when (minor) {
            1 -> BtKind.BLOOD_PRESSURE
            2 -> BtKind.THERMOMETER
            3 -> BtKind.SCALE
            4 -> BtKind.GLUCOSE
            5 -> BtKind.OXIMETER
            6 -> BtKind.HEART_RATE
            8 -> BtKind.STEP_COUNTER
            else -> BtKind.HEALTH
        }
        else -> null
    }
}

/**
 * 外设的子类分两段：低四位是具体的东西（手柄、遥控器…），高两位说是不是键盘、指点设备。
 * 低四位说了具体是什么就用它；没说再看高两位。
 */
private fun peripheralKind(minor: Int): BtKind = when (minor and 0x0F) {
    1 -> BtKind.JOYSTICK
    2 -> BtKind.GAMEPAD
    3 -> BtKind.REMOTE
    4 -> BtKind.SENSOR
    5 -> BtKind.DRAWING_TABLET
    6 -> BtKind.CARD_READER
    7 -> BtKind.PEN
    8 -> BtKind.HANDHELD_SCANNER
    9 -> BtKind.GESTURE
    else -> when (minor ushr 4) {
        1 -> BtKind.KEYBOARD
        2 -> BtKind.MOUSE
        3 -> BtKind.KEYBOARD_MOUSE
        else -> BtKind.PERIPHERAL
    }
}

private const val MAJOR_COMPUTER = 0x01
private const val MAJOR_PHONE = 0x02
private const val MAJOR_NETWORK = 0x03
private const val MAJOR_AUDIO_VIDEO = 0x04
private const val MAJOR_PERIPHERAL = 0x05
private const val MAJOR_IMAGING = 0x06
private const val MAJOR_WEARABLE = 0x07
private const val MAJOR_TOY = 0x08
private const val MAJOR_HEALTH = 0x09

// ── 服务 UUID ──

/**
 * 认得出的服务（SDP 里的服务类 UUID，16 位编号）。同一个规范的几个角色各算一项，名称里写明是哪一头。
 *
 * @property code 16 位编号。
 */
enum class BtProfile(val code: Int) {
    SERIAL_PORT(0x1101),
    DIALUP(0x1103),
    OBJECT_PUSH(0x1105),
    FILE_TRANSFER(0x1106),
    HEADSET(0x1108),
    AUDIO_SOURCE(0x110A),
    AUDIO_SINK(0x110B),
    REMOTE_TARGET(0x110C),
    ADVANCED_AUDIO(0x110D),
    REMOTE_CONTROL(0x110E),
    REMOTE_CONTROLLER(0x110F),
    HEADSET_GATEWAY(0x1112),
    PAN_USER(0x1115),
    PAN_ACCESS_POINT(0x1116),
    PAN_GROUP(0x1117),
    IMAGING(0x111A),
    HANDSFREE(0x111E),
    HANDSFREE_GATEWAY(0x111F),
    PRINTING(0x1122),
    HID(0x1124),
    SIM_ACCESS(0x112D),
    PHONEBOOK_CLIENT(0x112E),
    PHONEBOOK_SERVER(0x112F),
    PHONEBOOK(0x1130),
    HEADSET_HS(0x1131),
    MESSAGE_SERVER(0x1132),
    MESSAGE_NOTIFICATION(0x1133),
    MESSAGE(0x1134),
    GNSS(0x1135),
    GNSS_SERVER(0x1136),
    DEVICE_ID(0x1200),
    GENERIC_NETWORKING(0x1201),
    GENERIC_FILE_TRANSFER(0x1202),
    GENERIC_AUDIO(0x1203),
    GENERIC_TELEPHONY(0x1204),
    VIDEO_SOURCE(0x1303),
    VIDEO_SINK(0x1304),
    VIDEO_DISTRIBUTION(0x1305),
    HEALTH(0x1400),
    HEALTH_SOURCE(0x1401),
    HEALTH_SINK(0x1402),
    GENERIC_ACCESS(0x1800),
    GENERIC_ATTRIBUTE(0x1801),
}

/**
 * 一项服务：认出来的是哪个规范，加上它的编号。
 *
 * @property profile 认不出时为 null，界面只显示 [code]。
 * @property code 蓝牙基础 UUID 上的短编号写成「0x110B」（32 位的写八位）；别的 UUID 整个大写写出来。
 */
data class BtService(val profile: BtProfile?, val code: String)

/**
 * UUID 在蓝牙基础 UUID（`0000xxxx-0000-1000-8000-00805F9B34FB`）上时的短编号（16 或 32 位）；不是这种的为 null。
 * 不分大小写。
 */
fun btShortUuid(uuid: String): Long? {
    val text = uuid.trim().lowercase(Locale.ROOT)
    if (text.length != UUID_LENGTH || !text.endsWith(BASE_UUID_TAIL)) return null
    return text.substring(0, SHORT_UUID_DIGITS).toLongOrNull(radix = 16)
}

/** 一个 UUID 认成一项服务。 */
fun btService(uuid: String): BtService {
    val short = btShortUuid(uuid) ?: return BtService(null, uuid.trim().uppercase(Locale.ROOT))
    if (short > 0xFFFF) return BtService(null, String.format(Locale.ROOT, "0x%08X", short))
    val profile = PROFILE_BY_CODE[short.toInt()]
    return BtService(profile, String.format(Locale.ROOT, "0x%04X", short))
}

/**
 * 一台设备的 UUID 表整理成服务列表：去掉重复和全零的占位，认得出的按编号排在前，认不出的按文字排在后。
 */
fun btServices(uuids: List<String>): List<BtService> = uuids
    .asSequence()
    .filterNot(::isPlaceholderUuid)
    .map(::btService)
    .distinct()
    .sortedWith(compareBy<BtService> { it.profile == null }.thenBy { it.profile?.code ?: 0 }.thenBy { it.code })
    .toList()

/** 系统有时在表里塞一个全零的 UUID（或者短编号为 0 的）当占位，不是服务。 */
private fun isPlaceholderUuid(uuid: String): Boolean {
    val text = uuid.trim()
    return text.isEmpty() || text.all { it == '0' || it == '-' } || btShortUuid(text) == 0L
}

private val PROFILE_BY_CODE: Map<Int, BtProfile> = BtProfile.entries.associateBy { it.code }

private const val UUID_LENGTH = 36
private const val SHORT_UUID_DIGITS = 8
private const val BASE_UUID_TAIL = "-0000-1000-8000-00805f9b34fb"
