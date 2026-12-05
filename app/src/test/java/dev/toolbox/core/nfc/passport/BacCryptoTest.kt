package dev.toolbox.core.nfc.passport

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BacCryptoTest {
    @Test fun `keys derive like the ICAO worked example`() {
        val seed = BacCrypto.keySeed("L898902C<369080619406236")
        assertArrayEquals("239AB9CB282DAF66231DC5A4DF6BFBAE".hexToByteArray(), seed)
        assertArrayEquals("AB94FDECF2674FDFB9B391F85D7F76F2".hexToByteArray(), BacCrypto.derive(seed, 1))
        assertArrayEquals("7962D9ECE03D1ACD4C76089DCE131543".hexToByteArray(), BacCrypto.derive(seed, 2))
    }

    @Test fun `parity makes every byte odd`() {
        val key = byteArrayOf(0x00, 0x01, 0xFE.toByte(), 0x7F)
        BacCrypto.adjustParity(key)
        key.forEach { assertEquals(1, Integer.bitCount(it.toInt() and 0xFF) % 2) }
        assertArrayEquals(byteArrayOf(0x01, 0x01, 0xFE.toByte(), 0x7F), key)
    }

    @Test fun `padding adds 80 and zeros to a multiple of eight and comes off again`() {
        assertArrayEquals("0102800000000000".hexToByteArray(), BacCrypto.pad("0102".hexToByteArray()))
        assertArrayEquals("01020304050607088000000000000000".hexToByteArray(), BacCrypto.pad("0102030405060708".hexToByteArray()))
        assertArrayEquals("0102".hexToByteArray(), BacCrypto.unpad("0102800000000000".hexToByteArray()))
        assertNull(BacCrypto.unpad("0102000000000000".hexToByteArray()))
    }

    @Test fun `3DES round trips`() {
        val key = "AB94FDECF2674FDFB9B391F85D7F76F2".hexToByteArray()
        val data = "781723860C06C2264608F919887022120B795240CB7049B01C19B33E32804F0B".hexToByteArray()
        val e = BacCrypto.encrypt(key, data)
        assertArrayEquals("72C29C2371CC9BDB65B779B8E8D37B29ECC154AA56A8799FAE2F498F76ED92F2".hexToByteArray(), e)
        assertArrayEquals(data, BacCrypto.decrypt(key, e))
    }

    @Test fun `retail MAC matches the ICAO worked example`() {
        val mac = BacCrypto.mac(
            "7962D9ECE03D1ACD4C76089DCE131543".hexToByteArray(),
            "72C29C2371CC9BDB65B779B8E8D37B29ECC154AA56A8799FAE2F498F76ED92F2".hexToByteArray(),
        )
        assertArrayEquals("5F1448EEA8AD90A7".hexToByteArray(), mac)
    }
}
