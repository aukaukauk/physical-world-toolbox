package dev.toolbox.feature.cellsignal

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import dev.toolbox.R
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 「离服务基站」：按时间提前量（TA）估的直线距离。
 *
 * LTE、GSM 有 TA 时放一个大数和「TA · 每档 · 误差」一行；NSA 时再加一行 5G 一路的原始值；只有 5G 的原始值时
 * 不放大数。没有 TA 是常态（很多机型一直不报），写一句说明，卡片照常显示；现在连的网络系统根本不给 TA 时直说。
 * 底部固定一句限制。
 */
@Composable
internal fun TimingAdvanceCard(state: CellSignalUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val ta = state.ta
    WhiteCard {
        CardHeader(stringResource(R.string.cellsignal_ta_title), null, stringResource(R.string.cellsignal_ta_caption))
        val hero = ta?.hero
        when (taBody(state, Build.VERSION.SDK_INT)) {
            TaBody.DISTANCE -> if (ta != null && hero != null) {
                val number = if (hero.below) stringResource(R.string.cellsignal_ta_below, hero.text.number) else hero.text.number
                val description = stringResource(descriptionText(hero), hero.text.number)
                Box(Modifier.clearAndSetSemantics { contentDescription = description }) {
                    HeroReading(
                        value = number,
                        unit = stringResource(unitText(hero.text.unit)),
                        style = typography.readingLarge,
                        unitStyle = typography.unitMedium,
                    )
                }
                val step = ta.stepWholeMeters
                val error = ta.errorWholeMeters
                if (step != null && error != null) {
                    Text(
                        stringResource(R.string.cellsignal_ta_detail, ta.value, stringResource(ratLabel(ta.rat)), step, error),
                        style = typography.label,
                        color = colors.inkSecondary,
                    )
                }
                ta.nrRaw?.let {
                    Text(stringResource(R.string.cellsignal_ta_nr_extra, it), style = typography.note, color = colors.inkSecondary)
                }
            }
            TaBody.NR_ONLY -> if (ta != null) {
                Text(stringResource(R.string.cellsignal_ta_nr_only, ta.value), style = typography.note, color = colors.ink)
            }
            TaBody.WAITING -> Text(stringResource(R.string.value_missing), style = typography.note, color = colors.inkSecondary)
            TaBody.NONE -> Text(stringResource(R.string.cellsignal_ta_none), style = typography.note, color = colors.inkSecondary)
            TaBody.UNSUPPORTED -> state.reading?.primary?.rat?.let {
                Text(
                    stringResource(R.string.cellsignal_ta_unsupported, stringResource(ratLabel(it))),
                    style = typography.note,
                    color = colors.inkSecondary,
                )
            }
            TaBody.NR_TOO_OLD -> Text(stringResource(R.string.cellsignal_ta_nr_too_old), style = typography.note, color = colors.inkSecondary)
        }
        Text(stringResource(R.string.cellsignal_ta_limit), style = typography.label, color = colors.inkSecondary)
    }
}

@StringRes
private fun unitText(unit: TaDistanceUnit): Int = when (unit) {
    TaDistanceUnit.METER -> R.string.cellsignal_ta_unit_m
    TaDistanceUnit.KILOMETER -> R.string.cellsignal_ta_unit_km
}

@StringRes
private fun descriptionText(hero: TaHero): Int = when {
    hero.below -> R.string.cellsignal_ta_description_below
    hero.text.unit == TaDistanceUnit.KILOMETER -> R.string.cellsignal_ta_description_km
    else -> R.string.cellsignal_ta_description_m
}
