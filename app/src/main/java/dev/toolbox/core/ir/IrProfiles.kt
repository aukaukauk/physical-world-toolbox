package dev.toolbox.core.ir

enum class IrKey {
    POWER, VOLUME_UP, VOLUME_DOWN, MUTE, CHANNEL_UP, CHANNEL_DOWN, UP, DOWN, LEFT, RIGHT, OK,
    BACK, HOME, MENU, INPUT, DIGIT_0, DIGIT_1, DIGIT_2, DIGIT_3, DIGIT_4, DIGIT_5, DIGIT_6,
    DIGIT_7, DIGIT_8, DIGIT_9,
}

data class IrRemoteProfile(val id: String, val brand: String, val deviceKind: String, val keys: Map<IrKey, IrCode>)

object IrProfiles {
    /** 索尼 KDL-46W905A 电视；[Flipper-IRDB 采集记录](https://github.com/Lucaslhm/Flipper-IRDB/blob/main/TVs/Sony/Sony_Bravia_KDL-46W905A.ir)，[CC0 1.0](https://github.com/Lucaslhm/Flipper-IRDB/blob/main/LICENSE)。 */
    private val sony = IrRemoteProfile(
        id = "sony-kdl-46w905a",
        brand = "索尼",
        deviceKind = "电视",
        keys = mapOf(
            IrKey.POWER to IrCode(IrProtocol.SONY12, 0x01, 0x15),
            IrKey.VOLUME_UP to IrCode(IrProtocol.SONY12, 0x01, 0x12),
            IrKey.VOLUME_DOWN to IrCode(IrProtocol.SONY12, 0x01, 0x13),
            IrKey.MUTE to IrCode(IrProtocol.SONY12, 0x01, 0x14),
            IrKey.CHANNEL_UP to IrCode(IrProtocol.SONY12, 0x01, 0x10),
            IrKey.CHANNEL_DOWN to IrCode(IrProtocol.SONY12, 0x01, 0x11),
            IrKey.INPUT to IrCode(IrProtocol.SONY12, 0x01, 0x25),
            IrKey.UP to IrCode(IrProtocol.SONY12, 0x01, 0x74),
            IrKey.DOWN to IrCode(IrProtocol.SONY12, 0x01, 0x75),
            IrKey.LEFT to IrCode(IrProtocol.SONY12, 0x01, 0x34),
            IrKey.RIGHT to IrCode(IrProtocol.SONY12, 0x01, 0x33),
            IrKey.OK to IrCode(IrProtocol.SONY12, 0x01, 0x65),
            IrKey.BACK to IrCode(IrProtocol.SONY15, 0x97, 0x23),
            IrKey.HOME to IrCode(IrProtocol.SONY12, 0x01, 0x60),
        ),
    )

    /** 三星 BN59-01315B 遥控器；[Flipper-IRDB 采集记录](https://github.com/Lucaslhm/Flipper-IRDB/blob/main/TVs/Samsung/Samsung_BN59-01315B.ir)，[CC0 1.0](https://github.com/Lucaslhm/Flipper-IRDB/blob/main/LICENSE)。 */
    private val samsung = IrRemoteProfile(
        id = "samsung-bn59-01315b",
        brand = "三星",
        deviceKind = "电视",
        keys = mapOf(
            IrKey.POWER to IrCode(IrProtocol.SAMSUNG32, 0x07, 0xe6),
            IrKey.UP to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x60),
            IrKey.DOWN to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x61),
            IrKey.RIGHT to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x62),
            IrKey.LEFT to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x65),
            IrKey.OK to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x68),
            IrKey.BACK to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x58),
            IrKey.HOME to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x79),
            IrKey.INPUT to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x01),
            IrKey.VOLUME_UP to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x07),
            IrKey.VOLUME_DOWN to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x0b),
            IrKey.MUTE to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x0f),
            IrKey.CHANNEL_UP to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x12),
            IrKey.CHANNEL_DOWN to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x10),
            IrKey.DIGIT_1 to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x04),
            IrKey.DIGIT_2 to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x05),
            IrKey.DIGIT_3 to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x06),
            IrKey.DIGIT_4 to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x08),
            IrKey.DIGIT_5 to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x09),
            IrKey.DIGIT_6 to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x0a),
            IrKey.DIGIT_7 to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x0c),
            IrKey.DIGIT_8 to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x0d),
            IrKey.DIGIT_9 to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x0e),
            IrKey.DIGIT_0 to IrCode(IrProtocol.SAMSUNG32, 0x07, 0x11),
        ),
    )

    val all: List<IrRemoteProfile> = listOf(sony, samsung)
}
