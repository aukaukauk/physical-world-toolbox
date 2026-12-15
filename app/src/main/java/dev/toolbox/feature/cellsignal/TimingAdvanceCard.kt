package dev.toolbox.feature.cellsignal

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.toolbox.R
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardSize

/**
 * 「离基站」一格：按时间提前量（TA）估的直线距离，下面一行是 TA 的原始档位。
 *
 * 只有 5G 的原始值时不换算距离，读数是「—」，下面照样写原始值。没有 TA 是常态（很多机型一直不报，
 * 3G、CDMA 下系统根本不给），读数是「—」；原因和这个距离的限制写在说明卡里。
 */
@Composable
internal fun TimingAdvanceTile(state: CellSignalUiState) {
    val missing = stringResource(R.string.value_missing)
    val ta = state.ta
    val hero = ta?.hero
    val body = taBody(state, Build.VERSION.SDK_INT)
    val value = if (body == TaBody.DISTANCE && hero != null) {
        val number = if (hero.below) stringResource(R.string.cellsignal_ta_below, hero.text.number) else hero.text.number
        stringResource(R.string.cellsignal_ta_value, number, stringResource(unitText(hero.text.unit)))
    } else {
        missing
    }
    val caption = when {
        ta == null -> "\u00A0"
        body == TaBody.NR_ONLY -> stringResource(R.string.cellsignal_ta_raw_nr, ta.value)
        else -> stringResource(R.string.cellsignal_ta_row, ta.value)
    }
    ReadingCard(
        label = stringResource(R.string.cellsignal_ta_tile),
        value = value,
        size = ReadingCardSize.Small,
        caption = caption,
    )
}

@StringRes
private fun unitText(unit: TaDistanceUnit): Int = when (unit) {
    TaDistanceUnit.METER -> R.string.cellsignal_ta_unit_m
    TaDistanceUnit.KILOMETER -> R.string.cellsignal_ta_unit_km
}
