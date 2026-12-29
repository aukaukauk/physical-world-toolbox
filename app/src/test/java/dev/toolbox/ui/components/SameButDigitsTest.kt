package dev.toolbox.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [sameButDigits]：读数换了以后能不能不重排、照原来的位置换上新数字。 */
class SameButDigitsTest {

    @Test
    fun `digits may change in place`() {
        assertTrue(sameButDigits("9.81", "9.79"))
        assertTrue(sameButDigits("\u22120.03", "\u22120.11"))
        assertTrue(sameButDigits("1,024", "1,019"))
        assertTrue(sameButDigits("12.4°", "98.7°"))
        assertTrue(sameButDigits("", ""))
        assertTrue(sameButDigits("—", "—"))
    }

    @Test
    fun `anything else needs a new layout`() {
        // 多一位、少一位
        assertFalse(sameButDigits("9.98", "10.02"))
        assertFalse(sameButDigits("100", "99"))
        // 正负号、小数点、单位变了
        assertFalse(sameButDigits("+1.2", "\u22121.2"))
        assertFalse(sameButDigits("1.23", "12.3"))
        assertFalse(sameButDigits("12 m", "12 k"))
        assertFalse(sameButDigits("—", "8"))
        assertFalse(sameButDigits("8", "—"))
        // 全角、其他文字的数字宽度不一样，不算
        assertFalse(sameButDigits("1", "\uFF11"))
        assertFalse(sameButDigits("1", "\u0661"))
    }
}
