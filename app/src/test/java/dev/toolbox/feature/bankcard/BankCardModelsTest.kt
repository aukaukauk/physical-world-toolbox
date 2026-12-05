package dev.toolbox.feature.bankcard

import dev.toolbox.R
import dev.toolbox.core.nfc.emv.CardNetwork
import dev.toolbox.core.nfc.emv.EmvCard
import dev.toolbox.core.nfc.emv.EmvProblem
import dev.toolbox.core.nfc.emv.EmvStep
import dev.toolbox.core.nfc.emv.LogStatus
import dev.toolbox.ui.haptics.HapticKind
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BankCardModelsTest {
    @Test fun `masked number keeps only the last four digits`() {
        assertEquals("•••• 1234", maskedPan("1234"))
    }

    @Test fun `money is written with the currency's own decimals`() {
        assertEquals(Money("12.50", MoneyUnit.Yuan), formatMoney(1250, 156))
        assertEquals(Money("0.05", MoneyUnit.Yuan), formatMoney(5, 156))
        assertEquals(Money("49.99", MoneyUnit.Code("USD")), formatMoney(4999, 840))
        assertEquals(Money("1250", MoneyUnit.Code("JPY")), formatMoney(1250, 392))
        assertEquals(Money("12.50", MoneyUnit.Unknown("0001")), formatMoney(1250, 1))
        assertEquals(Money("12.50", MoneyUnit.None), formatMoney(1250, null))
        assertEquals(Money("−3.00", MoneyUnit.Yuan), formatMoney(-300, 156))
    }

    @Test fun `transaction type bytes`() {
        assertEquals(TxKind.Purchase, txKind(0x00))
        assertEquals(TxKind.Cash, txKind(0x01))
        assertEquals(TxKind.Refund, txKind(0x20))
        assertEquals(TxKind.Other("09"), txKind(0x09))
        assertEquals(TxKind.Other("8F"), txKind(0x8F))
    }

    @Test fun `country codes with and without a name`() {
        assertEquals(R.string.bankcard_country_cn, countryName(156))
        assertEquals(R.string.bankcard_country_hk, countryName(344))
        assertEquals(R.string.bankcard_country_mo, countryName(446))
        assertEquals(R.string.bankcard_country_us, countryName(840))
        assertNull(countryName(392))
        assertEquals("392", countryCode(392))
        assertEquals("036", countryCode(36))
    }

    @Test fun `dates and identifiers`() {
        assertEquals("2027-08", formatYearMonth(YearMonth.of(2027, 8)))
        assertEquals("2022-08-01", formatDay(LocalDate.of(2022, 8, 1)))
        assertEquals("2024-12-01 14:30", formatLogTime(LocalDateTime.of(2024, 12, 1, 14, 30, 25)))
        assertEquals("A000 0003 3301 0101", formatAid("a000000333010101"))
    }

    @Test fun `every step and network has a name`() {
        EmvStep.entries.forEach { stepName(it) }
        CardNetwork.entries.forEach { networkName(it) }
        assertEquals(R.string.bankcard_step_gpo, stepName(EmvStep.PROCESSING_OPTIONS))
    }

    @Test fun `only a failed read buzzes`() {
        val card = EmvCard(
            CardNetwork.UNIONPAY, emptyList(), null, null, null, null, null, null, null, null,
            emptyList(), LogStatus.NONE, EmvProblem(EmvStep.RECORDS, null),
        )
        assertNull(BankCardUiState().outcomeHaptic())
        assertNull(BankCardUiState(result = BankCardOutcome.Read(card)).outcomeHaptic())
        listOf(
            BankCardOutcome.NotCpuCard,
            BankCardOutcome.NotPaymentCard,
            BankCardOutcome.ConnectFailed,
            BankCardOutcome.Failed(EmvProblem(EmvStep.SELECT, 0x6A82)),
        ).forEach {
            assertEquals(HapticKind.REJECT, BankCardUiState(result = it).outcomeHaptic())
        }
    }
}
