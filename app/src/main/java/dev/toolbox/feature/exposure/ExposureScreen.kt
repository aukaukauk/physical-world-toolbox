package dev.toolbox.feature.exposure

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.feature.light.LightMath
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLongWait
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 曝光表入口。签名固定，导航图直接调用。 */
@Composable
fun ExposureRoute(nav: AppNavigator) {
    val vm = appViewModel { ExposureViewModel(it.sources) }
    // 转场走完再订阅：光线传感器不在页面展开的中途注册，快门读数也不在转场里逐帧重组页面（转场期间是「—」）
    val state by vm.state.collectAsStateWhenSettled()
    ExposureScreen(
        state = state,
        onBack = nav::back,
        onSelectIso = vm::selectIso,
        onOpenAperture = vm::openAperture,
        onCloseAperture = vm::closeAperture,
        onToggleLock = vm::toggleLock,
        onRawData = { nav.openDataSource(DataSourceId.LIGHT) },
    )
}

/** 曝光表页面（无状态）。 */
@Composable
fun ExposureScreen(
    state: ExposureUiState,
    onBack: () -> Unit,
    onSelectIso: (Int) -> Unit,
    onOpenAperture: () -> Unit,
    onCloseAperture: () -> Unit,
    onToggleLock: () -> Unit,
    onRawData: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    ToolScaffold(
        title = stringResource(R.string.tool_exposure),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.exposure_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.locked) R.string.exposure_locked else R.string.exposure_lock),
                        onClick = onToggleLock,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.locked,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = state.available && (state.locked || state.lux != null),
                    )
                },
                secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.exposure_info_title),
                closeContentDescription = stringResource(R.string.exposure_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.exposure_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.exposure_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.exposure_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.exposure_info_failure)),
                ),
            )
        },
    ) {
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!state.available) {
                Text(stringResource(R.string.exposure_no_sensor), style = typography.bodyStrong, color = colors.ink)
                return@InstrumentPanel
            }
            val shutter = state.shutter
            val lux = state.lux
            val ev = state.ev100
            // 和照度计、色温计同一种排法：上面一行靠右写 EV 和照度，快门独占一行。
            // 算不准的几种情况在这一行左边加一个短标签，不另起一行，主读数区高度不跳；完整的说法给读屏
            val warning = when {
                ev != null && !ExposureMath.evInRange(ev) -> R.string.exposure_badge_out_of_range to R.string.exposure_ev_out_of_range
                shutter?.range == ShutterRange.TOO_DARK -> R.string.exposure_badge_too_dark to R.string.exposure_too_dark
                shutter?.range == ShutterRange.TOO_BRIGHT -> R.string.exposure_badge_too_bright to R.string.exposure_too_bright
                else -> null
            }
            // 读数马上就来，久了还没有才说在等
            val longWait = rememberLongWait(lux == null)
            val headerText = when {
                lux == null -> if (longWait) stringResource(R.string.exposure_waiting) else ""
                // 有读数但照度是 0（全黑或传感器被挡住）：EV 算不出来，不能说成还在等读数
                ev == null -> stringResource(R.string.exposure_header_no_light, LightMath.formatLux(lux))
                else -> stringResource(R.string.exposure_header, LightMath.formatEv(ev), LightMath.formatLux(lux))
            }
            val headerKind = when {
                lux == null -> if (longWait) HeaderKind.WAITING else HeaderKind.BLANK
                ev == null -> HeaderKind.NO_LIGHT
                else -> HeaderKind.READING
            }
            val header = rememberValueSwap(headerKind, headerText)
            val badge = rememberValueSwap(warning, warning)
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                // 看不见的标签只占高度：有没有提示，这一行都一样高
                StatusChip(stringResource(R.string.exposure_badge_too_dark), Modifier.alpha(0f).clearAndSetSemantics {})
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    badge.shown?.let { (label, _) ->
                        StatusChip(stringResource(label), Modifier.graphicsLayer { alpha = badge.alpha() })
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        header.shown,
                        style = typography.sectionLabel,
                        color = category.onContainerSecondary,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f).graphicsLayer { alpha = header.alpha() },
                    )
                }
            }
            val shutterText = shutter?.label ?: missing
            val reading = stringResource(R.string.exposure_reading_description, shutterText)
            val description = if (warning != null) stringResource(R.string.exposure_reading_with_warning, reading, stringResource(warning.second)) else reading
            HeroReading(
                value = shutterText,
                unit = stringResource(R.string.exposure_unit_seconds),
                style = typography.readingPanelCompact,
                modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
            )
        }
        if (!state.available) return@ToolScaffold
        ControlCard(title = stringResource(R.string.exposure_iso)) {
            OptionGroup(
                labels = ExposureMath.ISO_OPTIONS.map(Int::toString),
                selectedIndex = state.isoIndex,
                onSelect = onSelectIso,
            )
        }
        ControlCard {
            StepperRow(
                value = state.apertureLabel,
                caption = stringResource(R.string.exposure_aperture_caption),
                onDecrement = onOpenAperture,
                onIncrement = onCloseAperture,
                canDecrement = state.canOpenAperture,
                canIncrement = state.canCloseAperture,
                decrementContentDescription = stringResource(R.string.exposure_aperture_open),
                incrementContentDescription = stringResource(R.string.exposure_aperture_close),
            )
        }
    }
}

/** 快门上面那一行写的是哪一种内容；换了一种才过渡，数字跳动直接换。 */
private enum class HeaderKind { BLANK, WAITING, NO_LIGHT, READING }

// ── 预览 ──

@Composable
private fun ExposurePreviewFrame(state: ExposureUiState) {
    ToolboxTheme(reducedMotion = true) {
        ExposureScreen(state, onBack = {}, onSelectIso = {}, onOpenAperture = {}, onCloseAperture = {}, onToggleLock = {}, onRawData = {})
    }
}

@Preview(name = "室内", widthDp = 390, heightDp = 844)
@Composable
private fun ExposureIndoorPreview() = ExposurePreviewFrame(ExposureUiState(lux = 318f))

@Preview(name = "已锁定 · ISO 400 · 360 dp 大字", widthDp = 360, heightDp = 740, fontScale = 1.3f)
@Composable
private fun ExposureLockedPreview() = ExposurePreviewFrame(ExposureUiState(lux = 52f, locked = true, isoIndex = 2, apertureIndex = 9))

@Preview(name = "太亮", widthDp = 390, heightDp = 844)
@Composable
private fun ExposureBrightPreview() = ExposurePreviewFrame(ExposureUiState(lux = 120_000f, apertureIndex = 0, isoIndex = 3))

@Preview(name = "等待读数", widthDp = 390, heightDp = 844)
@Composable
private fun ExposureWaitingPreview() = ExposurePreviewFrame(ExposureUiState())

@Preview(name = "没有光线传感器", widthDp = 390, heightDp = 844)
@Composable
private fun ExposureNoSensorPreview() = ExposurePreviewFrame(ExposureUiState(available = false))
