package dev.toolbox.feature.passport

import dev.toolbox.R
import dev.toolbox.core.nfc.passport.Dg1
import dev.toolbox.core.nfc.passport.PassportData
import dev.toolbox.core.nfc.passport.PassportFailure
import dev.toolbox.core.nfc.passport.PassportStage
import dev.toolbox.core.nfc.passport.bacKeyInput
import dev.toolbox.ui.haptics.HapticKind
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassportModelsTest {
    @Test fun `inputs are filtered to the MRZ alphabet`() {
        assertEquals("E12345678", sanitizeNumber("e1234 5678-9"))
        assertEquals("19900131", sanitizeDate("1990-01-31x9"))
    }

    @Test fun `nothing typed is empty, not an error`() {
        assertEquals(MrzInputCheck.Empty, checkMrzInput("", "", ""))
    }

    @Test fun `the first problem is reported`() {
        assertEquals(MrzInputCheck.Problem(MrzField.NUMBER, MrzProblemKind.MISSING), checkMrzInput("", "19900131", ""))
        assertEquals(MrzInputCheck.Problem(MrzField.BIRTH, MrzProblemKind.MISSING), checkMrzInput("E1", "", "20300101"))
        assertEquals(MrzInputCheck.Problem(MrzField.BIRTH, MrzProblemKind.SHORT), checkMrzInput("E1", "1990013", "20300101"))
        assertEquals(MrzInputCheck.Problem(MrzField.EXPIRY, MrzProblemKind.NO_SUCH_DATE), checkMrzInput("E1", "19900131", "20230230"))
        assertEquals(MrzInputCheck.Problem(MrzField.EXPIRY, MrzProblemKind.NO_SUCH_DATE), checkMrzInput("E1", "19900131", "20301301"))
        assertEquals(MrzInputCheck.Problem(MrzField.BIRTH, MrzProblemKind.NO_SUCH_DATE), checkMrzInput("E1", "18990101", "20300101"))
    }

    @Test fun `valid inputs give the key with six digit dates`() {
        assertEquals("690806", toYymmdd("19690806"))
        assertEquals(
            MrzInputCheck.Ok(bacKeyInput("L898902C", "690806", "940623")),
            checkMrzInput("L898902C", "19690806", "19940623"),
        )
        assertEquals(MrzInputCheck.Ok("L898902C<369080619406236"), checkMrzInput("L898902C", "19690806", "19940623"))
    }

    @Test fun `a full read confirms, anything less rejects`() {
        val report = PassportReport(dg1, PhotoView.NotRead)
        assertNull(PassportUiState().outcomeHaptic())
        assertEquals(HapticKind.CONFIRM, PassportUiState(result = PassportOutcome.Read(report)).outcomeHaptic())
        assertEquals(
            HapticKind.REJECT,
            PassportUiState(result = PassportOutcome.Read(report, PassportStage.DG2, PassportFailure.LOST)).outcomeHaptic(),
        )
        assertEquals(HapticKind.REJECT, PassportUiState(result = PassportOutcome.Failed(PassportFailure.BAC_REJECTED)).outcomeHaptic())
        assertEquals(HapticKind.REJECT, PassportUiState(result = PassportOutcome.ConnectFailed).outcomeHaptic())
    }

    @Test fun `only a full read and a rejected key stop waiting`() {
        val report = PassportReport(dg1, PhotoView.NotRead)
        assertFalse(PassportOutcome.Read(report).keepsArmed())
        assertTrue(PassportOutcome.Read(report, PassportStage.DG2, PassportFailure.LOST).keepsArmed())
        assertFalse(PassportOutcome.Failed(PassportFailure.BAC_REJECTED).keepsArmed())
        assertTrue(PassportOutcome.Failed(PassportFailure.NOT_PASSPORT).keepsArmed())
        assertTrue(PassportOutcome.ConnectFailed.keepsArmed())
    }

    @Test fun `verdict needs both hashes and the signature`() {
        val ok = PassportCheck(HashRow.MATCH, HashRow.MATCH, SignatureRow.Valid("SHA256withRSA"), null)
        assertEquals(Verdict.PASSED, ok.verdict())
        assertEquals(Verdict.FAILED, ok.copy(photo = HashRow.MISMATCH).verdict())
        assertEquals(Verdict.FAILED, ok.copy(signature = SignatureRow.Invalid).verdict())
        assertEquals(Verdict.INCOMPLETE, ok.copy(photo = HashRow.NOT_READ).verdict())
        assertEquals(Verdict.INCOMPLETE, ok.copy(signature = SignatureRow.Unsupported).verdict())
    }

    @Test fun `photos are decoded only when they are JPEG`() {
        val jpeg = "7582000AFFD8FFE000104A46".hexToByteArray()
        var asked: Int? = null
        assertEquals(PhotoView.Unreadable, buildPhoto(jpeg) { _, offset -> asked = offset; null })
        assertEquals(4, asked)
        val jp2 = ("7582" + "0410" + "0000000C6A5020200D0A870A" + "00".repeat(1036)).hexToByteArray()
        assertEquals(PhotoView.Jpeg2000(2), buildPhoto(jp2) { _, _ -> error("JPEG 2000 不该交给解码器") })
        assertEquals(PhotoView.NotRead, buildPhoto(null) { _, _ -> null })
        assertEquals(PhotoView.Unreadable, buildPhoto("75020102".hexToByteArray()) { _, _ -> null })
    }

    @Test fun `without a SOD nothing can be checked`() {
        val check = buildCheck(PassportData(dg1, ByteArray(4))) { null }
        assertEquals(PassportCheck(HashRow.NOT_READ, HashRow.NOT_READ, SignatureRow.NotRead, null), check)
        assertEquals(Verdict.INCOMPLETE, check.verdict())
    }

    @Test fun `an unparseable SOD is reported as such`() {
        val check = buildCheck(PassportData(dg1, ByteArray(4), sod = "7703010203".hexToByteArray())) { null }
        assertEquals(SignatureRow.Unreadable, check.signature)
        assertEquals(HashRow.NOT_READ, check.photo)
        // 哈希根本没比：不能说成「算法不认识」
        assertEquals(HashRow.UNCHECKED, check.text)
        val withPhoto = buildCheck(PassportData(dg1, ByteArray(4), sod = "7703010203".hexToByteArray(), dg2 = ByteArray(4))) { null }
        assertEquals(HashRow.UNCHECKED, withPhoto.text)
        assertEquals(HashRow.UNCHECKED, withPhoto.photo)
        assertEquals(Verdict.INCOMPLETE, withPhoto.verdict())
    }

    @Test fun `formatting`() {
        assertEquals("1974-08-12", formatDate(LocalDate.of(1974, 8, 12)))
        assertEquals("ERIKSSON ANNA MARIA", formatName("ERIKSSON", "ANNA MARIA"))
        assertEquals("ERIKSSON", formatName("ERIKSSON", ""))
        assertEquals(R.string.passport_sex_female, sexName('F'))
        assertEquals(R.string.passport_sex_male, sexName('M'))
        assertEquals(R.string.passport_sex_unspecified, sexName('<'))
    }

    private val dg1 = Dg1("X", listOf("X"), null)
}
