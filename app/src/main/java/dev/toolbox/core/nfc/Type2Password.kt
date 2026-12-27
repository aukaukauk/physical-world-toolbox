package dev.toolbox.core.nfc

/** 设密码、取消密码的结果。 */
enum class PasswordResult {
    DONE,

    /** 密码不对。 */
    WRONG,

    /** 芯片没有密码功能，或者配置页已经锁死。 */
    UNSUPPORTED,

    /** 标签移开了，或者芯片没接受写入。 */
    FAILED,
}

/** 密码是 4 个字节：4 个英文字符，或者 8 位十六进制（别的软件设的密码常这样写）。别的写法为 null。 */
fun type2Password(text: String): ByteArray? = when {
    text.length == TYPE2_PASSWORD_BYTES && text.all { it.code in 0x20..0x7E } -> text.toByteArray(Charsets.US_ASCII)
    text.length == 2 * TYPE2_PASSWORD_BYTES && text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } -> text.hexToByteArray()
    else -> null
}

/**
 * 给没有密码的 NTAG21x / Ultralight EV1 设密码：没有密码改不了内容，照样能读。
 *
 * 顺序不能换：先写密码和应答，再把访问方式定成「只防写、不限次数」，最后才写起始页让保护生效。
 * 中途移开时起始页还没写，标签仍然没有密码，不会锁上一个没写完的密码。
 */
fun setType2Password(password: ByteArray, link: ChipLink): PasswordResult {
    require(password.size == TYPE2_PASSWORD_BYTES)
    val chip = link.chip() ?: return PasswordResult.UNSUPPORTED
    val config = chip.configPage ?: return PasswordResult.UNSUPPORTED
    val pages = link.readPages(config) ?: return PasswordResult.FAILED
    val access = pages[TYPE2_PAGE_BYTES].toInt() and 0xff
    if (access and ACCESS_CONFIG_LOCKED != 0) return PasswordResult.UNSUPPORTED
    val auth0Page = pages.copyOfRange(0, TYPE2_PAGE_BYTES).also { it[AUTH0_INDEX] = FIRST_USER_PAGE }
    val accessPage = pages.copyOfRange(TYPE2_PAGE_BYTES, 2 * TYPE2_PAGE_BYTES)
        .also { it[0] = (access and (ACCESS_READ_TOO or ACCESS_TRY_LIMIT).inv()).toByte() }
    val done = link.writePage(config + 2, password) &&
        link.writePage(config + 3, ByteArray(TYPE2_PAGE_BYTES)) &&
        link.writePage(config + 1, accessPage) &&
        link.writePage(config, auth0Page)
    if (!done) return PasswordResult.FAILED
    val back = link.readPages(config) ?: return PasswordResult.FAILED
    return if (back[AUTH0_INDEX] == FIRST_USER_PAGE) PasswordResult.DONE else PasswordResult.FAILED
}

/** 验证密码后关掉保护，密码恢复成出厂的全 FF。 */
fun clearType2Password(password: ByteArray, link: ChipLink): PasswordResult {
    require(password.size == TYPE2_PASSWORD_BYTES)
    val chip = link.chip() ?: return PasswordResult.UNSUPPORTED
    val config = chip.configPage ?: return PasswordResult.UNSUPPORTED
    val reply = link.exchange(byteArrayOf(PWD_AUTH) + password)
    // 密码不对时芯片回 NAK 并停下；重连得上说明标签还在，就是密码不对
    if (reply == null || reply.size != PASSWORD_ACK_BYTES) return if (link.reconnect()) PasswordResult.WRONG else PasswordResult.FAILED
    val pages = link.readPages(config) ?: return PasswordResult.FAILED
    if (pages[TYPE2_PAGE_BYTES].toInt() and ACCESS_CONFIG_LOCKED != 0) return PasswordResult.UNSUPPORTED
    val auth0Page = pages.copyOfRange(0, TYPE2_PAGE_BYTES).also { it[AUTH0_INDEX] = AUTH0_OFF }
    if (!link.writePage(config, auth0Page)) return PasswordResult.FAILED
    // 保护已经关掉；密码页写不写得成都不影响结果
    link.writePage(config + 2, ByteArray(TYPE2_PAGE_BYTES) { 0xFF.toByte() })
    return PasswordResult.DONE
}

private fun ChipLink.chip(): Type2Chip? {
    val version = exchange(byteArrayOf(GET_VERSION))?.takeIf { it.size == VERSION_BYTES } ?: return null
    return type2Chip(version, null)
}

private fun ChipLink.readPages(page: Int): ByteArray? =
    exchange(byteArrayOf(READ, page.toByte()))?.takeIf { it.size == TYPE2_PAGE_BYTES * TYPE2_READ_PAGES }

private fun ChipLink.writePage(page: Int, bytes: ByteArray): Boolean {
    val reply = exchange(byteArrayOf(WRITE, page.toByte()) + bytes) ?: return false
    return reply.size == 1 && reply[0].toInt() and 0x0F == ACK
}

const val TYPE2_PASSWORD_BYTES = 4

private const val AUTH0_INDEX = 3
private const val FIRST_USER_PAGE: Byte = 4
private const val AUTH0_OFF: Byte = 0xFF.toByte()
private const val ACCESS_READ_TOO = 0x80
private const val ACCESS_CONFIG_LOCKED = 0x40
private const val ACCESS_TRY_LIMIT = 0x07
private const val GET_VERSION: Byte = 0x60
private const val READ: Byte = 0x30
private const val WRITE: Byte = 0xA2.toByte()
private const val PWD_AUTH: Byte = 0x1B
private const val VERSION_BYTES = 8
private const val PASSWORD_ACK_BYTES = 2
private const val ACK = 0x0A
