package dev.toolbox.core.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SourceKeyTest {

    @Test
    fun `builtin keys encode as the enum name`() {
        DataSourceId.entries.forEach {
            assertEquals(it.name, it.key.encode())
            assertEquals(it.key, SourceKey.decode(it.name))
            assertEquals(it, it.key.builtinId)
        }
    }

    @Test
    fun `sensor keys keep names with any characters`() {
        val key = SourceKey.Sensor(65572, "spectral_als / 光谱 – 100%", "Xiaomi Inc.", wakeUp = true, ordinal = 1)
        val encoded = key.encode()
        assertEquals("s-65572-w-1-", encoded.substring(0, 12))
        assertEquals(key, SourceKey.decode(encoded))
        assertNull(key.builtinId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `negative type is rejected`() {
        SourceKey.Sensor(-1, "x", "y", false)
    }
}
