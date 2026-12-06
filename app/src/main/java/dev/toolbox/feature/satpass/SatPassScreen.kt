package dev.toolbox.feature.satpass

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.feature.attitude.Attitude
import dev.toolbox.feature.sky.SkyMath
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.ScrollingOptionGroup
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.haptics.ArrivalDetector
import dev.toolbox.ui.haptics.ArrivalHaptic
import dev.toolbox.ui.haptics.HapticKind
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberPageSettled
import dev.toolbox.ui.theme.rememberTrajectoryValue
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** 空间站过境入口。签名固定，导航图直接调用。 */
@Composable
fun SatPassRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val app = context.applicationContext
    val vm = appViewModel {
        SatPassViewModel(
            location = it.sources.location,
            store = PreferencesTleStore(app),
            rotation = it.sources.sensor(DataSourceId.ROTATION_VECTOR),
            hasCompass = it.hardware.has(Hardware.MAGNETOMETER),
            resolver = app.contentResolver,
        )
    }
    val state by vm.state.collectAsStateWhenSettled()
    // 手机顶边的指向每个显示帧都可能变：只把 State 传下去，在绘制阶段读
    val trajectory = vm.pointer.collectAsStateWhenSettled()
    val pointer = rememberTrajectoryValue { trajectory.value }
    val gate = rememberPermissionGate(AppPermission.LOCATION_APPROXIMATE)
    val settled by rememberPageSettled()
    // 有权限、定位开关开着、页面展开完，才去取大致位置
    LaunchedEffect(gate.state.isReady, settled) { vm.setActive(gate.state.isReady && settled) }
    // 从离升起 10 分钟起到落下，人在看天、不碰屏幕
    KeepScreenOn(state.keepScreenOn)

    val clipLabel = stringResource(R.string.satpass_copy_label)
    val url = stringResource(R.string.satpass_url)
    // 选文件：不申请存储权限，系统的文件选择器把读这一个文件的授权交给本应用。
    // .tle、.txt 的类型各家文件管理器报得不一样，只写 text/* 会选不中，所以带上 */*
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.import(uri)
    }
    val actions = SatPassActions(
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onPaste = {
            // 只在用户点按钮时读剪贴板；Android 12 起系统会自己提示「已从剪贴板粘贴」
            val text = runCatching {
                context.getSystemService(ClipboardManager::class.java)
                    ?.primaryClip
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.coerceToText(context)
                    ?.toString()
            }.getOrNull()
            vm.paste(text)
        },
        onImport = {
            try {
                importer.launch(arrayOf("text/*", "*/*"))
            } catch (_: ActivityNotFoundException) {
                vm.onPickerMissing()
            }
        },
        onCopyUrl = {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(clipLabel, url))
            vm.onUrlCopied()
        },
        onRetry = vm::retryLocation,
        onSelectSatellite = vm::selectSatellite,
        onSelectPass = vm::selectPass,
        onClear = vm::clear,
    )
    SatPassScreen(state = state, pointer = { pointer.value }, permission = gate.state, actions = actions)
}

/** 页面上的全部回调。 */
internal class SatPassActions(
    val onPermissionAction: () -> Unit = {},
    val onBack: () -> Unit = {},
    val onPaste: () -> Unit = {},
    val onImport: () -> Unit = {},
    val onCopyUrl: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onSelectSatellite: (Int) -> Unit = {},
    val onSelectPass: (Long) -> Unit = {},
    val onClear: () -> Unit = {},
)

/** 主读数区放什么。 */
private enum class SatPassPanel { PROMPT, EMPTY, LOCATING, SKY }

/**
 * 空间站过境页面（无状态）。
 *
 * @param pointer 手机顶边指向的姿态（磁方位），每个显示帧都可能不同；只在绘制阶段调用。没有读数时为 null。
 */
@Composable
internal fun SatPassScreen(
    state: SatPassUiState,
    pointer: () -> Attitude?,
    permission: PermissionUiState,
    actions: SatPassActions,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.POSITION.color
    val zone = ZoneId.systemDefault()
    // 对准的那一下轻轻一下：人在看天不在看屏幕。偏出 8° 以外才重新上膛
    val aim = state.guide?.aim
    val detector = remember { ArrivalDetector() }
    ArrivalHaptic(detector, inside = aim?.aligned == true, beyondExit = aim?.farOff ?: true, origin = "satpass.arrive")
    // 粘贴、导入的结果：读到了确认一下，出错拒绝一下
    // 按显示的那一次（带序号）判变化：同样的提示连着出两次也再给一次
    TransitionHaptic(state.shownNotice, origin = "satpass.import") { _, to -> SatPassModel.noticeHaptic(to?.notice) }
    ToolScaffold(
        title = stringResource(R.string.tool_sat_pass),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.satpass_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.hasElements) R.string.satpass_paste_update else R.string.satpass_paste),
                        onClick = actions.onPaste,
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                secondary = { SecondaryActionButton(stringResource(R.string.satpass_import), actions.onImport) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.satpass_info_title),
                closeContentDescription = stringResource(R.string.satpass_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.satpass_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.satpass_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.satpass_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.satpass_info_failure)),
                ),
            )
        },
    ) {
        // 已经拿到的位置在权限收回以后照样能算；还没有位置时才用权限提示占住主读数区。
        // 只按种类换，每秒的读数不触发；权限提示带着当时的权限状态，退场的那一份照旧画退场前的样子
        val panel = when {
            !state.located && !permission.isReady -> SatPassPanel.PROMPT
            state.loaded && !state.hasElements -> SatPassPanel.EMPTY
            !state.located -> SatPassPanel.LOCATING
            else -> SatPassPanel.SKY
        }
        // 还没有根数时，粘贴的结果跟在主读数区下面；有了根数以后跟在过境列表下面、根数卡上面
        FollowedBy(
            value = state.notice.takeIf { !state.hasElements },
            gap = ToolboxDimens.SectionGapCompact,
            above = {
                PanelSwap(target = panel to permission, key = { it.first }) { (shown, shownPermission) ->
                    when (shown) {
                        SatPassPanel.PROMPT -> PermissionPrompt(
                            state = shownPermission,
                            rationale = stringResource(R.string.satpass_rationale),
                            onAction = actions.onPermissionAction,
                            containerColor = category.container,
                        )
                        SatPassPanel.EMPTY -> EmptyPanel(actions.onCopyUrl)
                        SatPassPanel.LOCATING -> LocatingPanel(state.place, actions.onRetry)
                        SatPassPanel.SKY -> SkyStage(state, pointer)
                    }
                }
            },
        ) { NoticeCard(it) }

        if (state.hasElements) {
            // 指引卡跟在读数卡下面展开 / 收起，连同间距一起长出来
            Column {
                PassReadings(state, zone)
                val guide = rememberLastNonNull(state.guide)
                ExpandingBelow(visible = state.guide != null, gap = ToolboxDimens.SectionGapCompact) {
                    guide?.let { GuideCard(it) }
                }
            }
            FollowedBy(
                value = state.notice,
                gap = ToolboxDimens.SectionGapCompact,
                above = { PassListCard(state, zone, actions.onSelectPass) },
            ) { NoticeCard(it) }
            ElementsCard(state, actions.onSelectSatellite, actions.onClear)
        }
        NoteBar(text = stringResource(R.string.satpass_limit), label = stringResource(R.string.ui_note_limit))
    }
}

// ── 主读数区 ──

/** 还没有根数：说清楚去哪里找、怎么带回来。 */
@Composable
private fun EmptyPanel(onCopyUrl: () -> Unit) {
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(R.string.satpass_status_empty))
        Text(stringResource(R.string.satpass_empty_step_1), style = typography.bodyStrong, color = colors.ink)
        Text(stringResource(R.string.satpass_empty_step_2), style = typography.bodyStrong, color = colors.ink)
        Text(stringResource(R.string.satpass_empty_step_3), style = typography.bodyStrong, color = colors.ink)
        SmallPillButton(stringResource(R.string.satpass_copy_url), onCopyUrl)
    }
}

@Composable
private fun LocatingPanel(place: PlaceState, onRetry: () -> Unit) {
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val failed = place == PlaceState.Unavailable
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(if (failed) R.string.satpass_unavailable else R.string.satpass_locating))
        Text(
            stringResource(if (failed) R.string.satpass_unavailable_text else R.string.satpass_locating_text),
            style = typography.bodyStrong,
            color = colors.ink,
        )
        if (failed) SmallPillButton(stringResource(R.string.satpass_retry), onRetry)
    }
}

/** 地平线圆半径占正方形边长的比例，和卫星天空图一样（原型 150 / 350）。 */
private const val HORIZON_FRACTION = 150f / 350f

/** 「北」离图上沿的距离，和它与地平线外圈之间至少留的空。 */
private val NORTH_TOP = 4.dp
private val NORTH_GAP = 2.dp

/**
 * 天空图：圆心是头顶，外圈是地平线，内圈是仰角 60° 和 30°，北在上方（画法和卫星天空图一样）。
 * 图上是选中那次过境的轨迹（看得见的一段用墨色，其余用参考线的颜色）、正在过境时它此刻的位置（实心圆），
 * 以及出指引时手机顶边指着的地方（空心圆环）。
 */
@Composable
private fun SkyStage(state: SatPassUiState, pointer: () -> Attitude?) {
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val chip = chipText(state.chip)
    val description = skyDescription(state, chip)
    val track = state.selectedPass?.track.orEmpty()
    val live = state.live
    val showPointer = state.guide?.hasSensors == true
    val declination = state.declinationDeg
    // 「北」写在图的上沿，大字体下字变高：地平线圆按它的实际行高让出位置（和卫星天空图一样），刻度跟着圆走
    val measurer = rememberTextMeasurer()
    val northText = stringResource(R.string.satpass_north)
    val northStyle = typography.bodyStrong.copy(fontWeight = FontWeight.ExtraBold)
    val northHeightPx = remember(northText, northStyle, measurer) { measurer.measure(northText, northStyle).size.height }
    InstrumentStage(
        containerColor = category.container,
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val c = center
            val horizon = SkyMath.horizonPx(size.minDimension, HORIZON_FRACTION, northHeightPx.toFloat(), NORTH_TOP.toPx(), NORTH_GAP.toPx())
            val stroke = 3.dp.toPx()
            for (el in floatArrayOf(0f, 30f, 60f)) {
                drawCircle(colors.guide, radius = SkyMath.ringRadius(el) * horizon - stroke / 2, center = c, style = Stroke(stroke))
            }
            drawRect(colors.guide, Offset(c.x - horizon, c.y - stroke / 2), Size(horizon * 2, stroke))
            drawRect(colors.guide, Offset(c.x - stroke / 2, c.y - horizon), Size(stroke, horizon * 2))

            fun at(azimuthDeg: Double, elevationDeg: Double): Offset {
                val (x, y) = SkyMath.polar(azimuthDeg.toFloat(), elevationDeg.toFloat())
                return Offset(c.x + x * horizon, c.y + y * horizon)
            }
            // 整条轨迹先用参考线的颜色画，看得见的那一段再用墨色盖上
            val trackWidth = 4.dp.toPx()
            for (i in 1 until track.size) {
                val a = track[i - 1]
                val b = track[i]
                drawLine(colors.guide, at(a.azimuthDeg, a.elevationDeg), at(b.azimuthDeg, b.elevationDeg), trackWidth, StrokeCap.Round)
            }
            for (i in 1 until track.size) {
                val a = track[i - 1]
                val b = track[i]
                if (a.visible && b.visible) {
                    drawLine(colors.ink, at(a.azimuthDeg, a.elevationDeg), at(b.azimuthDeg, b.elevationDeg), trackWidth, StrokeCap.Round)
                }
            }
            if (live != null) drawCircle(colors.ink, radius = 7.dp.toPx(), center = at(live.azimuthDeg, live.elevationDeg))
            if (showPointer) {
                SatPassModel.pointing(pointer(), declination)?.let { p ->
                    drawCircle(colors.ink, radius = 11.dp.toPx(), center = at(p.azimuthDeg, p.elevationDeg), style = Stroke(stroke))
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val horizon = with(LocalDensity.current) {
                val side = minOf(constraints.maxWidth, constraints.maxHeight).toFloat()
                SkyMath.horizonPx(side, HORIZON_FRACTION, northHeightPx.toFloat(), NORTH_TOP.toPx(), NORTH_GAP.toPx()).toDp()
            }
            Text(
                text = northText,
                style = northStyle,
                color = colors.ink,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = NORTH_TOP),
            )
            // 环的标注在竖线右边、紧贴环线内侧，和卫星天空图一样
            val labelStyle = typography.numericAxis.copy(fontWeight = FontWeight.Bold)
            for ((el, label) in listOf(60f to R.string.satpass_ring_60, 30f to R.string.satpass_ring_30)) {
                NumericText(
                    text = stringResource(label),
                    style = labelStyle,
                    color = category.onContainerSecondary,
                    autoShrink = false,
                    modifier = Modifier.offset(
                        x = maxWidth / 2 + 5.dp,
                        y = maxHeight / 2 - horizon * SkyMath.ringRadius(el) + 3.dp,
                    ),
                )
            }
            StatusChip(
                text = chip,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(18.dp),
            )
        }
    }
}

@Composable
private fun chipText(chip: SkyChip): String = when (chip) {
    SkyChip.Computing -> stringResource(R.string.satpass_chip_computing)
    SkyChip.Unsupported -> stringResource(R.string.satpass_chip_unsupported)
    SkyChip.Expired -> stringResource(R.string.satpass_chip_expired)
    SkyChip.NoPass -> stringResource(R.string.satpass_chip_no_pass)
    SkyChip.InProgress -> stringResource(R.string.satpass_chip_in_progress)
    SkyChip.Aligned -> stringResource(R.string.satpass_chip_aligned)
    SkyChip.NotVisible -> stringResource(R.string.satpass_chip_not_visible)
    is SkyChip.Countdown -> {
        val c = PassFormat.countdown(0L, chip.millis)
        if (c.hours > 0) {
            stringResource(R.string.satpass_chip_in_hours, c.hours, c.minutes)
        } else {
            stringResource(R.string.satpass_chip_in_minutes, c.minutes, c.seconds)
        }
    }
}

@Composable
private fun skyDescription(state: SatPassUiState, chip: String): String {
    val pass = state.selectedPass ?: return stringResource(R.string.satpass_sky_description_empty, chip)
    val octants = stringArrayResource(R.array.satpass_octants)
    return stringResource(
        R.string.satpass_sky_description,
        octants[PassFormat.octant(pass.riseAzimuthDeg)],
        PassFormat.degrees(pass.peakElevationDeg),
        octants[PassFormat.octant(pass.setAzimuthDeg)],
        chip,
    )
}

// ── 三格读数 ──

@Composable
private fun PassReadings(state: SatPassUiState, zone: ZoneId) {
    val pass = state.selectedPass
    val end = state.endEvent
    val octants = stringArrayResource(R.array.satpass_octants)
    ReadingCardRow {
        ReadingCard(
            stringResource(R.string.satpass_rise),
            PassFormat.clock(pass?.riseMillis, zone),
            dark = true,
            size = ReadingCardSize.Small,
            caption = pass?.let { direction(octants, it.riseAzimuthDeg) },
        )
        ReadingCard(
            stringResource(R.string.satpass_peak),
            PassFormat.degrees(pass?.peakElevationDeg),
            size = ReadingCardSize.Small,
            caption = pass?.let {
                stringResource(R.string.satpass_peak_caption, PassFormat.clock(it.peakMillis, zone), octants[PassFormat.octant(it.peakAzimuthDeg)])
            },
        )
        ReadingCard(
            stringResource(if (end?.intoShadow == true) R.string.satpass_shadow else R.string.satpass_set),
            PassFormat.clock(end?.millis, zone),
            size = ReadingCardSize.Small,
            caption = end?.let { direction(octants, it.azimuthDeg) },
        )
    }
}

/** 「西北 312°」。 */
@Composable
private fun direction(octants: Array<String>, azimuthDeg: Double): String =
    stringResource(R.string.satpass_direction_caption, octants[PassFormat.octant(azimuthDeg)], PassFormat.degrees(azimuthDeg))

// ── 指引 ──

@Composable
private fun GuideCard(guide: GuideUi) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val octants = stringArrayResource(R.array.satpass_octants)
    ControlCard(title = stringResource(R.string.satpass_guide_title)) {
        if (guide.hasSensors) {
            val aim = guide.aim
            val main = when {
                guide.nearVertical -> stringResource(R.string.satpass_guide_vertical)
                aim == null -> stringResource(R.string.satpass_guide_waiting)
                aim.aligned -> stringResource(R.string.satpass_guide_aligned)
                else -> turnText(aim)
            }
            Text(main, style = typography.bodyStrong, color = colors.ink)
        }
        val target = guide.target
        val where = if (guide.beforeRise) {
            stringResource(R.string.satpass_guide_rise_at, PassFormat.degrees(target.azimuthDeg), octants[PassFormat.octant(target.azimuthDeg)])
        } else {
            stringResource(
                R.string.satpass_guide_now,
                PassFormat.degrees(target.azimuthDeg),
                PassFormat.degrees(target.elevationDeg),
                PassFormat.kilometers(target.rangeKm),
            )
        }
        Text(where, style = typography.note, color = colors.inkSecondary)
        if (!guide.hasSensors) Text(stringResource(R.string.satpass_guide_no_sensor), style = typography.note, color = colors.inkSecondary)
        if (guide.needsCalibration) Text(stringResource(R.string.satpass_guide_calibrate), style = typography.note, color = colors.inkSecondary)
    }
}

/** 「把手机平举，顶边对着它：向右转 35°，再抬高 20°。」整度是 0 的那一半不说。 */
@Composable
private fun turnText(aim: Aim): String {
    val turn = PassFormat.wholeDegrees(aim.turnDeg)
    val raise = PassFormat.wholeDegrees(aim.raiseDeg)
    val parts = listOfNotNull(
        turn.takeIf { it > 0 }?.let {
            stringResource(if (aim.turnDeg > 0) R.string.satpass_guide_right else R.string.satpass_guide_left, it)
        },
        raise.takeIf { it > 0 }?.let {
            stringResource(if (aim.raiseDeg > 0) R.string.satpass_guide_up else R.string.satpass_guide_down, it)
        },
    )
    return when (parts.size) {
        2 -> stringResource(R.string.satpass_guide_turn, parts[0], parts[1])
        1 -> stringResource(R.string.satpass_guide_turn_one, parts[0])
        else -> stringResource(R.string.satpass_guide_aligned)
    }
}

// ── 过境列表 ──

@Composable
private fun PassListCard(state: SatPassUiState, zone: ZoneId, onSelect: (Long) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.satpass_list_title)) {
        if (state.passes.isEmpty()) {
            val text = when {
                state.forecastProblem is Forecast.Unsupported -> stringResource(R.string.satpass_list_unsupported)
                state.forecastProblem is Forecast.Expired -> stringResource(R.string.satpass_list_expired)
                !state.located -> stringResource(R.string.satpass_list_waiting)
                state.chip == SkyChip.Computing -> stringResource(R.string.satpass_list_computing)
                else -> stringResource(R.string.satpass_list_empty)
            }
            Text(text, style = typography.note, color = colors.inkSecondary)
        } else {
            Column {
                state.passes.forEach { pass ->
                    key(pass.riseMillis) {
                        PassRow(pass, selected = pass.riseMillis == state.selectedPass?.riseMillis, zone) { onSelect(pass.riseMillis) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PassRow(pass: SatPass, selected: Boolean, zone: ZoneId, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val t = Instant.ofEpochMilli(pass.riseMillis).atZone(zone)
    val time = stringResource(R.string.satpass_row_time, t.monthValue, t.dayOfMonth, PassFormat.clock(pass.riseMillis, zone))
    val caption = stringResource(
        R.string.satpass_row_caption,
        PassFormat.degrees(pass.peakElevationDeg),
        PassFormat.durationMinutes(pass.durationMillis),
    )
    val kind = stringResource(kindLabel(pass.kind))
    val description = stringResource(R.string.satpass_row_description, time, caption, kind)
    val divider = colors.background
    val ink = colors.ink
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .pressable(onClickLabel = stringResource(R.string.satpass_row_action), onClick = onClick)
            .semantics {
                contentDescription = description
                this.selected = selected
            }
            .padding(top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 选中的那一次（画在图上的）前面一个墨色圆点
        Box(
            Modifier
                .size(8.dp)
                .drawBehind { if (selected) drawCircle(ink) },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .clearAndSetSemantics {},
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(time, style = typography.bodyStrong, color = colors.ink)
            Text(caption, style = typography.label, color = colors.inkSecondary)
        }
        Tag(kind, modifier = Modifier.clearAndSetSemantics {})
    }
}

private fun kindLabel(kind: PassKind): Int = when (kind) {
    PassKind.VISIBLE -> R.string.satpass_kind_visible
    PassKind.DAYLIGHT -> R.string.satpass_kind_daylight
    PassKind.SHADOW -> R.string.satpass_kind_shadow
    PassKind.LOW -> R.string.satpass_kind_low
}

// ── 轨道根数 ──

@Composable
private fun ElementsCard(state: SatPassUiState, onSelect: (Int) -> Unit, onClear: () -> Unit) {
    val info = state.elements ?: return
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(
        title = stringResource(R.string.satpass_elements_title),
        // 白卡片上用页面底色做胶囊底，不然看不出按钮
        trailing = { SmallPillButton(stringResource(R.string.satpass_clear), onClear, containerColor = colors.background) },
    ) {
        if (state.choices.size > 1) {
            ScrollingOptionGroup(
                labels = state.choices.map { it.name ?: it.catalogNumber.toString() },
                selectedIndex = state.selectedChoice,
                onSelect = onSelect,
            )
        }
        val epoch = Instant.ofEpochMilli(info.epochMillis).atZone(ZoneOffset.UTC)
        PairGrid(
            listOf(
                stringResource(R.string.satpass_key_name) to (info.name ?: stringResource(R.string.satpass_unnamed)),
                stringResource(R.string.satpass_key_number) to info.catalogNumber.toString(),
                stringResource(R.string.satpass_key_epoch) to stringResource(
                    R.string.satpass_epoch_value,
                    epoch.year,
                    epoch.monthValue,
                    epoch.dayOfMonth,
                    PassFormat.clock(info.epochMillis, ZoneOffset.UTC),
                ),
                stringResource(R.string.satpass_key_age) to (
                    if (info.ageDays >= 0) stringResource(R.string.satpass_age_value, info.ageDays) else stringResource(R.string.satpass_age_future)
                    ),
                stringResource(R.string.satpass_key_period) to stringResource(R.string.satpass_period_value, PassFormat.minutes(info.periodMinutes)),
                stringResource(R.string.satpass_key_inclination) to PassFormat.inclination(info.inclinationDeg),
            ),
        )
        val warning = when {
            state.forecastProblem is Forecast.Unsupported -> stringResource(R.string.satpass_err_deep) to true
            info.age == TleAge.EXPIRED -> stringResource(R.string.satpass_age_expired) to true
            info.age == TleAge.STALE -> stringResource(R.string.satpass_age_stale, info.ageDays) to true
            info.age == TleAge.AGING -> stringResource(R.string.satpass_age_aging, info.ageDays) to false
            else -> null
        }
        warning?.let { (text, alert) ->
            Text(text, style = typography.note, color = if (alert) colors.alert else colors.inkSecondary)
        }
    }
}

/** 两列的小项（名称 11 / 600 次要文字，值 14 / 700 等宽数字），和太阳 / 月亮页同一种排法；放在控件卡里。 */
@Composable
private fun PairGrid(items: List<Pair<String, String>>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { (label, value) ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .semantics(mergeDescendants = true) { },
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(label, style = typography.labelSmall, color = colors.inkSecondary)
                        Text(value, style = typography.numericLabel, color = colors.ink)
                    }
                }
                if (row.size == 1) Box(Modifier.weight(1f))
            }
        }
    }
}

// ── 粘贴、导入的结果 ──

@Composable
private fun NoticeCard(notice: ImportNotice) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val error = SatPassModel.noticeHaptic(notice) == HapticKind.REJECT
    ControlCard {
        Text(
            noticeText(notice),
            style = typography.note,
            color = if (error) colors.alert else colors.ink,
        )
    }
}

@Composable
private fun noticeText(notice: ImportNotice): String = when (notice) {
    is ImportNotice.Loaded -> buildString {
        append(stringResource(R.string.satpass_loaded, notice.count))
        if (notice.dropped > 0) append(stringResource(R.string.satpass_loaded_dropped, TleParser.MAX_ELEMENTS, notice.dropped))
        if (notice.skipped > 0 && notice.problem != null) {
            append(stringResource(R.string.satpass_loaded_skipped, notice.skipped, problemText(notice.problem)))
        }
        if (notice.truncated) append(stringResource(R.string.satpass_loaded_truncated))
    }
    is ImportNotice.Failed -> problemText(notice.problem)
    ImportNotice.ClipboardEmpty -> stringResource(R.string.satpass_clipboard_empty)
    ImportNotice.FileUnreadable -> stringResource(R.string.satpass_file_unreadable)
    ImportNotice.PickerMissing -> stringResource(R.string.satpass_picker_missing)
    ImportNotice.UrlCopied -> stringResource(R.string.satpass_url_copied)
}

@Composable
private fun problemText(problem: TleProblem): String = when (problem) {
    TleProblem.NoneFound -> stringResource(R.string.satpass_err_none)
    is TleProblem.BadLength -> stringResource(R.string.satpass_err_length, problem.lineNumber)
    is TleProblem.BadChecksum -> stringResource(R.string.satpass_err_checksum, problem.lineNumber)
    is TleProblem.NumberMismatch -> stringResource(R.string.satpass_err_mismatch, problem.lineNumber)
    is TleProblem.BadField -> stringResource(R.string.satpass_err_field, problem.lineNumber)
}

// ── 预览 ──

private const val PREVIEW_TLE = """ISS (ZARYA)
1 25544U 98067A   08264.51782528 -.00002182  00000-0 -11606-4 0  2927
2 25544  51.6416 247.4627 0006703 130.5360 325.0288 15.72125391563537
"""

/** 北京，2008-09-21 那次看得见的过境（升起 11:03:25 UTC）前后。 */
private const val PREVIEW_LAT = 39.9042
private const val PREVIEW_LON = 116.4074
private const val PREVIEW_RISE = 1_221_995_005_000L

private val granted = PermissionUiState(AppPermission.LOCATION_APPROXIMATE, PermissionStatus.Granted)

private fun previewState(
    nowMillis: Long,
    attitude: Attitude? = null,
    notice: ImportNotice? = null,
    place: PlaceState = PlaceState.Located(PREVIEW_LAT, PREVIEW_LON),
): SatPassUiState {
    val all = TleParser.parse(PREVIEW_TLE).elements
    val elements = ElementSet(loaded = true, all = all, selected = TleParser.ISS)
    val tle = all.first()
    val epochNow = tle.epochMillis
    // 预报从历元算起（预览里的「现在」可能在很多年以后，根数早就过期了）
    val forecast = if (place is PlaceState.Located) SatPassModel.forecast(tle, PREVIEW_LAT, PREVIEW_LON, epochNow) else Forecast.None
    val shown = notice?.let { ShownNotice(it, seq = 1L) }
    return SatPassModel.build(place, elements, forecast, null, shown, nowMillis, attitude, null, -7.0, hasSensors = true)
}

@Composable
private fun SatPassPreviewFrame(state: SatPassUiState, permission: PermissionUiState = granted, pointer: Attitude? = null) {
    ToolboxTheme(reducedMotion = true) {
        SatPassScreen(state, { pointer }, permission, SatPassActions())
    }
}

@Preview(name = "还没有根数", widthDp = 390, heightDp = 900)
@Composable
private fun SatPassEmptyPreview() = SatPassPreviewFrame(SatPassUiState(loaded = true, place = PlaceState.Located(PREVIEW_LAT, PREVIEW_LON)))

@Preview(name = "未授权", widthDp = 390, heightDp = 900)
@Composable
private fun SatPassNoPermissionPreview() = SatPassPreviewFrame(
    SatPassUiState(loaded = true),
    PermissionUiState(AppPermission.LOCATION_APPROXIMATE, PermissionStatus.NotRequested),
)

@Preview(name = "正在定位", widthDp = 390, heightDp = 1400)
@Composable
private fun SatPassLocatingPreview() = SatPassPreviewFrame(previewState(PREVIEW_RISE - 3_600_000L, place = PlaceState.Locating))

@Preview(name = "有可见过境", widthDp = 390, heightDp = 1800)
@Composable
private fun SatPassVisiblePreview() = SatPassPreviewFrame(previewState(PREVIEW_RISE - 3_600_000L))

@Preview(name = "过境进行中 · 带指引", widthDp = 390, heightDp = 1800)
@Composable
private fun SatPassLivePreview() {
    val attitude = Attitude(pitch = 30f, roll = 0f, heading = 250f)
    SatPassPreviewFrame(previewState(PREVIEW_RISE + 150_000L, attitude = attitude), pointer = attitude)
}

@Preview(name = "根数过旧", widthDp = 390, heightDp = 1800)
@Composable
private fun SatPassStalePreview() = SatPassPreviewFrame(previewState(PREVIEW_RISE + 20L * 86_400_000L))

@Preview(name = "解析出错", widthDp = 390, heightDp = 900)
@Composable
private fun SatPassParseErrorPreview() = SatPassPreviewFrame(
    SatPassUiState(
        loaded = true,
        place = PlaceState.Located(PREVIEW_LAT, PREVIEW_LON),
        shownNotice = ShownNotice(ImportNotice.Failed(TleProblem.BadChecksum(3)), seq = 1L),
    ),
)

@Preview(name = "有可见过境 · 360 dp 大字", widthDp = 360, heightDp = 2200, fontScale = 1.5f)
@Composable
private fun SatPassLargeFontPreview() = SatPassPreviewFrame(
    previewState(PREVIEW_RISE - 600_000L, notice = ImportNotice.Loaded(1, 0, 0, null, truncated = false)),
)
