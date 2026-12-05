package dev.toolbox.core.nfc.passport

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MrzTest {
    private val today = LocalDate.of(2026, 12, 5)

    @Test fun `check digits match the ICAO examples`() {
        assertEquals(3, mrzCheckDigit("L898902C<"))
        assertEquals(1, mrzCheckDigit("690806"))
        assertEquals(6, mrzCheckDigit("940623"))
    }

    @Test fun `key input pads the number and appends check digits`() {
        assertEquals("L898902C<369080619406236", bacKeyInput("L898902C", "690806", "940623"))
    }

    @Test fun `a nine character number is not padded`() {
        assertEquals("L898902C3", bacKeyInput("L898902C3", "740812", "120415").take(9))
    }

    @Test fun `the ICAO sample passport splits into fields`() {
        val f = parseTd3(SAMPLE, today)!!
        assertEquals("P", f.documentCode)
        assertEquals("UTO", f.issuer)
        assertEquals("ERIKSSON", f.surname)
        assertEquals("ANNA MARIA", f.givenNames)
        assertEquals("L898902C3", f.number)
        assertEquals("UTO", f.nationality)
        assertEquals(LocalDate.of(1974, 8, 12), f.birth)
        assertEquals('F', f.sex)
        assertEquals(LocalDate.of(2012, 4, 15), f.expiry)
    }

    @Test fun `birth years up to this year are this century`() {
        val line2 = "L898902C36UTO2001012F3004159ZE184226B<<<<<10"
        val f = parseTd3(SAMPLE.substring(0, 44) + line2, today)!!
        assertEquals(LocalDate.of(2020, 1, 1), f.birth)
        assertEquals(LocalDate.of(2030, 4, 15), f.expiry)
    }

    @Test fun `unknown dates are null`() {
        val line2 = "L898902C36UTO<<<<<<2F1213309ZE184226B<<<<<10"
        val f = parseTd3(SAMPLE.substring(0, 44) + line2, today)!!
        assertNull(f.birth)
        assertNull(f.expiry)
    }

    @Test fun `other layouts are only split into lines`() {
        assertNull(parseTd3("I".repeat(90), today))
        assertEquals(listOf(30, 30, 30), mrzLines("I".repeat(90)).map { it.length })
        assertEquals(listOf(36, 36), mrzLines("I".repeat(72)).map { it.length })
        assertEquals(listOf(44, 44), mrzLines(SAMPLE).map { it.length })
    }

    companion object {
        const val SAMPLE = "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<" + "L898902C36UTO7408122F1204159ZE184226B<<<<<10"
    }
}
