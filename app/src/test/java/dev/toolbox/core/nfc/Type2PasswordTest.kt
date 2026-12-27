package dev.toolbox.core.nfc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Type2PasswordTest {
    /** 假的 NTAG213：写入落在内存里；密码不对、没有的命令回 NAK 后停下，重连才恢复。 */
    private class FakeNtag(
        access: Int = 0x10,
        auth0: Int = 0xFF,
        val version: ByteArray = byteArrayOf(0, 4, 4, 2, 1, 0, 0x0F, 3),
        val removeAfter: Int = Int.MAX_VALUE,
    ) : ChipLink {
        val pages = Array(45) { ByteArray(4) }.also {
            it[CONFIG] = byteArrayOf(0x04, 0, 0, auth0.toByte())
            it[CONFIG + 1] = byteArrayOf(access.toByte(), 5, 0, 0)
            it[CONFIG + 2] = ByteArray(4) { 0xFF.toByte() }
        }
        val writes = mutableListOf<Int>()
        var halted = false
        private var authenticated = false
        private var sent = 0

        override fun exchange(command: ByteArray): ByteArray? {
            sent++
            if (sent > removeAfter || halted) return null
            val page = command.getOrNull(1)?.toInt() ?: 0
            return when (command[0]) {
                0x60.toByte() -> version
                0x30.toByte() -> pages[page] + pages[page + 1] + ByteArray(8)
                0x1B.toByte() -> if (command.copyOfRange(1, 5).contentEquals(pages[CONFIG + 2])) {
                    authenticated = true
                    pages[CONFIG + 3].copyOf(2)
                } else {
                    halted = true
                    null
                }
                0xA2.toByte() -> {
                    val protected = page >= pages[CONFIG][3].toInt() and 0xff
                    if (protected && !authenticated) {
                        halted = true
                        null
                    } else {
                        writes += page
                        pages[page] = command.copyOfRange(2, 6)
                        byteArrayOf(0x0A)
                    }
                }
                else -> null
            }
        }

        override fun reconnect(): Boolean {
            if (sent >= removeAfter) return false
            halted = false
            authenticated = false
            return true
        }
    }

    private val password = "k7Qz".toByteArray()

    @Test fun `passwords are four characters or eight hex digits`() {
        assertArrayEquals(password, type2Password("k7Qz"))
        assertArrayEquals(byteArrayOf(0x12, 0x34, 0xAB.toByte(), 0xCD.toByte()), type2Password("1234aBCD"))
        for (bad in listOf("", "abc", "abcde", "密码密码", "12345678x", "1234567g")) assertNull(bad, type2Password(bad))
    }

    @Test fun `setting writes the password first and turns protection on last`() {
        val chip = FakeNtag(access = 0x97)
        assertEquals(PasswordResult.DONE, setType2Password(password, chip))
        assertEquals(listOf(CONFIG + 2, CONFIG + 3, CONFIG + 1, CONFIG), chip.writes)
        // 只防写、不限次数，读计数那一位照旧，其余字节不动
        assertArrayEquals(byteArrayOf(0x10, 5, 0, 0), chip.pages[CONFIG + 1])
        assertArrayEquals(byteArrayOf(0x04, 0, 0, 0x04), chip.pages[CONFIG])
        assertArrayEquals(password, chip.pages[CONFIG + 2])
    }

    @Test fun `a tag lifted halfway is left without protection`() {
        for (step in 2..5) {
            val chip = FakeNtag(removeAfter = step)
            assertEquals("第 $step 条后移开", PasswordResult.FAILED, setType2Password(password, chip))
            assertEquals(0xFF.toByte(), chip.pages[CONFIG][3])
        }
    }

    @Test fun `a locked configuration or an unknown chip is left alone`() {
        val locked = FakeNtag(access = 0x40)
        assertEquals(PasswordResult.UNSUPPORTED, setType2Password(password, locked))
        val other = FakeNtag(version = ByteArray(8))
        assertEquals(PasswordResult.UNSUPPORTED, setType2Password(password, other))
        assertTrue(locked.writes.isEmpty() && other.writes.isEmpty())
    }

    @Test fun `clearing needs the right password`() {
        val chip = FakeNtag()
        setType2Password(password, chip)
        chip.reconnect()
        assertEquals(PasswordResult.WRONG, clearType2Password("nope".toByteArray(), chip))
        assertEquals(4, chip.pages[CONFIG][3].toInt())
        assertEquals(PasswordResult.DONE, clearType2Password(password, chip))
        assertEquals(0xFF.toByte(), chip.pages[CONFIG][3])
        assertArrayEquals(ByteArray(4) { 0xFF.toByte() }, chip.pages[CONFIG + 2])
    }

    @Test fun `a tag lifted while clearing is not called a wrong password`() {
        assertEquals(PasswordResult.FAILED, clearType2Password(password, FakeNtag(auth0 = 4, removeAfter = 1)))
    }

    @Test fun `zeros fill the capacity exactly`() {
        for (capacity in listOf(46, 137, 258, 492, 868)) {
            val size = zeroPayloadSize(capacity)
            val used = encodeNdefMessage(listOf(NdefRecordData(5, ByteArray(0), ByteArray(0), ByteArray(size)))).size
            assertEquals(capacity, used)
        }
        // 259–261 字节正好卡在长短记录之间：用短记录，差几个字节
        assertEquals(255, zeroPayloadSize(260))
        assertEquals(0, zeroPayloadSize(3))
        assertEquals(0, zeroPayloadSize(0))
    }

    private companion object {
        const val CONFIG = 0x29
    }
}
