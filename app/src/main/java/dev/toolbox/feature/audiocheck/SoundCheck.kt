package dev.toolbox.feature.audiocheck

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.AudioPageEffects
import dev.toolbox.core.audio.message
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.RowChevron
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SectionLabel
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.headingLineBreak
import kotlin.math.ln
import kotlin.math.sin

/*
 * 硬件体检的「声音」那一栏：测频响、麦克风在哪儿、厂商和系统给的声学参数。页面骨架在 feature/checkup。
 */

/** 「声音」那一栏要的状态和动作。 */
class SoundCheckUi(
    val state: AudioCheckUiState,
    val permission: PermissionUiState = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted),
    val showPermission: Boolean = false,
    val onPermissionAction: () -> Unit = {},
    val onToggle: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onRawData: () -> Unit = {},
)

/**
 * 接好「声音」那一栏的 ViewModel、麦克风权限和生命周期。
 *
 * @param shown 现在显示的是不是这一栏；切走时停止测量。
 */
@Composable
fun rememberSoundCheck(nav: AppNavigator, shown: Boolean): SoundCheckUi {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel { AudioCheckViewModel(context, it.sources.microphone, FileSoundCheckStore(context)) }
    // 转场走完再订阅（输出路由的监听也在这时才注册）；转场期间是初始状态
    val settled by vm.state.collectAsStateWhenSettled()
    // 存着的结果不等转场，跟页面一起出现
    val measure by vm.measure.collectAsStateWithLifecycle()
    val state = settled.copy(measure = measure)
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    // 点过「测频响」而且没有权限时才出权限提示；进页面不出（硬件信息不需要权限）
    var asked by rememberSaveable { mutableStateOf(false) }
    AudioPageEffects(playing = state.measuring, onStop = vm::stop)
    // 测量时靠麦克风录扫频：马达那一下会混进录音，测量期间整个界面不出触感
    QuietHaptics(active = state.measuring, reason = "audiocheck-measuring")
    LaunchedEffect(gate.state.isReady) {
        // 测量中权限被收回：停。刚拿到权限：麦克风清单之前没读到的话再读一次
        if (gate.state.isReady) vm.reloadHardware() else vm.stop()
    }
    LaunchedEffect(shown) { if (!shown) vm.stop() }
    return SoundCheckUi(
        state = state,
        permission = gate.state,
        showPermission = asked && !gate.state.isReady,
        onPermissionAction = gate::performNextAction,
        onToggle = { if (state.measuring || gate.state.isReady) vm.toggle() else asked = true },
        onRetry = vm::retry,
        onRawData = { nav.openDataSource(DataSourceId.MICROPHONE) },
    )
}

/** 底部：测频响 / 停止、原始数据。 */
@Composable
fun SoundCheckActions(ui: SoundCheckUi) {
    ToolActionRow(
        primary = {
            PrimaryActionButton(
                text = stringResource(
                    when {
                        ui.state.measuring -> R.string.audiocheck_stop
                        ui.state.result != null -> R.string.audiocheck_restart
                        else -> R.string.audiocheck_start
                    },
                ),
                onClick = ui.onToggle,
                modifier = Modifier.fillMaxWidth(),
                active = ui.state.measuring,
                activeContainerColor = Category.DEVICE.color.container,
                activeContentColor = ToolboxTheme.colors.ink,
                enabled = ui.state.canToggle,
            )
        },
        secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), ui.onRawData) },
    )
}

/** 说明卡的内容。 */
@Composable
fun soundCheckInfoRows(): List<InfoSheetRow> = listOf(
    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.audiocheck_info_measures)),
    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.audiocheck_usage)),
    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.audiocheck_limit)),
    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.audiocheck_info_range)),
    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.audiocheck_info_error)),
    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.audiocheck_info_failure)),
)

/** 这一栏的正文：主读数区和频响曲线、高频和近超声两块、麦克风的位置。放在间距为 `SectionGapCompact` 的列里。 */
@Composable
fun SoundCheckPane(ui: SoundCheckUi, onDetails: () -> Unit) {
    val state = ui.state
    val category = Category.DEVICE.color
    val motion = ToolboxTheme.motion
    val failure = state.measure.failure
    val slot = when {
        ui.showPermission -> PanelSlot.Permission(ui.permission)
        failure != null -> PanelSlot.Failure(failure)
        else -> PanelSlot.Reading
    }
    // 权限提示、出错面板、读数区之间按种类换，读数变化不触发过渡
    AnimatedContent(
        targetState = slot,
        modifier = Modifier.fillMaxWidth(),
        transitionSpec = { motion.swapOver() },
        contentKey = { it::class },
        label = "audiocheck-panel",
    ) { s ->
        when (s) {
            is PanelSlot.Permission -> PermissionPrompt(
                state = s.permission,
                rationale = stringResource(R.string.audiocheck_rationale),
                onAction = ui.onPermissionAction,
                containerColor = category.container,
            )
            is PanelSlot.Failure -> FailurePanel(s.failure, enabled = state.canToggle, onRetry = ui.onRetry)
            PanelSlot.Reading -> CheckPanel(state)
        }
    }
    // 插上耳机、连上蓝牙时出现的提醒：跟在两块读数下面，连同间距一起展开、收起
    FollowedBy(
        value = state.route.takeIf { state.externalOutput },
        gap = ToolboxDimens.SectionGapCompact,
        above = {
            ReadingCardRow {
                GradeTile(stringResource(R.string.audiocheck_card_high), state.result, state.result?.highDb)
                GradeTile(stringResource(R.string.audiocheck_card_near_ultrasound), state.result, state.result?.nearUltrasoundDb)
            }
        },
    ) { route ->
        NoteBar(
            text = stringResource(R.string.audiocheck_warn_external, stringResource(route.label)),
            label = stringResource(R.string.ui_note_caution),
            tone = NoteTone.Caution,
        )
    }
    state.hardware?.let { MicrophoneTile(it, onDetails) }
    NoteBar(
        text = stringResource(R.string.audiocheck_caution),
        label = stringResource(R.string.ui_note_caution),
        tone = NoteTone.Caution,
    )
}

/** 点开的下一层：两段频率的电平、系统声明的几项、每颗麦克风的参数。 */
@Composable
fun SoundCheckDetails(state: AudioCheckUiState) {
    val missing = stringResource(R.string.value_missing)
    val vendorMissing = stringResource(R.string.audiocheck_vendor_missing)
    val result = state.result
    if (result != null) {
        // 标签写这一格实际用上的频段范围，不是选段用的 18–21 kHz
        val (nearLow, nearHigh) = ResponseMath.nearUltrasoundSpan(result)
        KeyValueGrid(
            listOf(
                KeyValue(stringResource(R.string.audiocheck_key_high_level), ResponseMath.formatRelativeDb(result.highDb) ?: missing),
                KeyValue(
                    stringResource(
                        R.string.audiocheck_key_near_level,
                        ResponseMath.formatKhz(nearLow) ?: missing,
                        ResponseMath.formatKhz(nearHigh) ?: missing,
                    ),
                    ResponseMath.formatRelativeDb(result.nearUltrasoundDb) ?: missing,
                ),
            ),
        )
    }
    state.hardware?.let { hardware ->
        SystemSection(hardware, state.recordSource, missing, vendorMissing)
        MicrophoneSection(hardware, vendorMissing)
    }
}

/** 高频、近超声两块：支持、偏弱、不支持；没测过时空着。相对电平在下一层。 */
@Composable
private fun GradeTile(label: String, result: ResponseResult?, db: Double?) {
    ReadingTile(
        label = label,
        value = null,
        unit = null,
        sentence = result?.let {
            stringResource(
                when (ResponseMath.grade(db)) {
                    ResponseGrade.OK -> R.string.audiocheck_grade_ok
                    ResponseGrade.WEAK -> R.string.audiocheck_grade_weak
                    ResponseGrade.NONE -> R.string.audiocheck_grade_none
                    ResponseGrade.UNKNOWN -> R.string.audiocheck_grade_unknown
                },
            )
        },
    )
}

/** 主读数区：可用上限、说明行、铺满整宽的频响曲线和坐标字。 */
@Composable
private fun CheckPanel(state: AudioCheckUiState) {
    val category = Category.DEVICE.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val measure = state.measure
    val result = measure.result
    val limit = ResponseMath.formatKhz(result?.upperLimitHz)
    val heroDescription = if (limit != null) {
        stringResource(R.string.audiocheck_hero_description, limit)
    } else {
        stringResource(R.string.audiocheck_hero_description_missing)
    }
    val caption = when (val note = measure.note) {
        CheckNote.NotHeard -> stringResource(R.string.audiocheck_not_heard)
        CheckNote.VolumeZero -> stringResource(R.string.audiocheck_volume_zero)
        is CheckNote.RouteChanged -> stringResource(R.string.audiocheck_route_changed, stringResource(note.route.label))
        CheckNote.Gap -> stringResource(R.string.audiocheck_gap)
        null -> when {
            result == null -> null
            measure.measuring -> stringResource(R.string.audiocheck_measuring)
            result.clipped -> stringResource(R.string.audiocheck_clipped)
            !result.gated -> stringResource(R.string.audiocheck_ungated)
            else -> stringResource(R.string.audiocheck_hero_caption)
        }
    }
    // 没有结果时大数字的位置写一句话。正在读存着的结果那几毫秒空着
    val untested = when {
        measure.measuring -> stringResource(R.string.audiocheck_measuring)
        measure.restored -> stringResource(R.string.audiocheck_not_measured)
        else -> ""
    }
    val readings: @Composable () -> Unit = {
        Column(Modifier.padding(ToolboxDimens.PanelPadding)) {
            // 被抢走音频焦点、打不开时的说明：连同间距一起展开、收起
            FollowedBy(
                value = measure.stopReason?.message,
                gap = 6.dp,
                above = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PanelSwap(target = limit to (result != null), key = { it.second }, label = "audiocheck-hero") { (shownLimit, tested) ->
                            if (tested) {
                                HeroReading(
                                    value = shownLimit ?: stringResource(R.string.value_missing),
                                    unit = stringResource(R.string.audiocheck_unit_khz),
                                    modifier = Modifier.clearAndSetSemantics { contentDescription = heroDescription },
                                )
                            } else {
                                Text(untested, style = typography.displayTitle.headingLineBreak(), color = colors.ink)
                            }
                        }
                        if (caption != null) Text(caption, style = typography.bodyStrong, color = colors.ink)
                    }
                },
            ) {
                Text(stringResource(it), style = typography.bodyStrong, color = colors.ink)
            }
        }
    }
    InstrumentPanel(containerColor = category.container, contentPadding = PaddingValues(0.dp), verticalArrangement = Arrangement.Top) {
        // 测出结果才有曲线那一块，第一次测完时展开。存着的结果读出来时重新建一次，直接在那儿，不展开
        key(measure.restored) {
            FollowedBy(value = result, gap = 0.dp, above = readings) { shown ->
                Box(contentAlignment = Alignment.BottomCenter) {
                    ResponsePlot(shown)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = ToolboxDimens.PanelPadding, end = ToolboxDimens.PanelPadding, bottom = 10.dp)
                            .clearAndSetSemantics { },
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        listOf(R.string.audiocheck_axis_low, R.string.audiocheck_axis_mid, R.string.audiocheck_axis_high)
                            .forEach { NumericText(stringResource(it), style = typography.numericAxis, color = colors.ink) }
                    }
                }
            }
        }
    }
}

/**
 * 频响曲线：横轴 220 Hz–22 kHz（对数），纵轴 −50…+10 dB（相对中频），线下面填浅色，左右和下面都顶到面板边。
 * 无效频段处断开。
 */
@Composable
private fun ResponsePlot(result: ResponseResult) {
    val ink = ToolboxTheme.colors.ink
    val fill = ToolboxTheme.colors.card.copy(alpha = 0.5f)
    val description = stringResource(R.string.audiocheck_plot_description)
    val segments = remember(result) { ResponseMath.reachEdges(ResponseMath.plotSegments(result.bands)) }
    val line = remember { Path() }
    val area = remember { Path() }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(130.dp)
            .semantics { contentDescription = description },
    ) {
        val stroke = 3.dp.toPx()
        // 底下留出坐标字的高度，曲线不压在字上
        val floor = size.height - 26.dp.toPx()
        line.reset()
        area.reset()
        area.moveTo(0f, size.height)
        area.lineTo(0f, floor)
        segments.forEach { points ->
            points.forEachIndexed { i, (x, y) ->
                val px = x * size.width
                val py = floor - y * (floor - stroke)
                if (i == 0) {
                    line.moveTo(px, py)
                    area.lineTo(px, floor)
                } else {
                    line.lineTo(px, py)
                }
                area.lineTo(px, py)
            }
            area.lineTo(points.last().first * size.width, floor)
        }
        area.lineTo(size.width, floor)
        area.lineTo(size.width, size.height)
        area.close()
        drawPath(area, fill)
        drawPath(line, ink, style = Stroke(width = stroke, join = StrokeJoin.Round, cap = StrokeCap.Round))
    }
}

/** 麦克风：机身轮廓上标出位置（厂商给了坐标才有），右边一颗一行。点开看全部参数。 */
@Composable
private fun MicrophoneTile(hardware: AcousticHardware, onDetails: () -> Unit) {
    val typography = ToolboxTheme.typography
    val colors = ToolboxTheme.colors
    val metrics = LocalResources.current.displayMetrics
    val width = metrics.widthPixels / metrics.xdpi * METERS_PER_INCH
    val height = metrics.heightPixels / metrics.ydpi * METERS_PER_INCH
    val builtIn = remember(hardware) { MicSpecFormat.builtIn(hardware.microphones) }
    val spots = remember(builtIn, width, height) { builtIn.map { MicSpecFormat.spot(it, width, height) } }
    Row(
        modifier = Modifier
            .pressable(onClick = onDetails)
            .whiteTile()
            .semantics(mergeDescendants = true) { }
            .padding(18.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (spots.any { it != null }) PhoneOutline(spots.filterNotNull())
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (builtIn.isEmpty()) {
                Text(stringResource(R.string.audiocheck_no_mic_list), style = typography.bodyStrong, color = colors.ink)
            }
            builtIn.forEachIndexed { i, mic ->
                val place = listOfNotNull(
                    spots[i]?.side?.label ?: MicSpecFormat.location(mic.location),
                    MicSpecFormat.directionality(mic.directionality),
                ).map { stringResource(it) }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(R.string.audiocheck_mic_name, i + 1), style = typography.cardTitle, color = colors.ink)
                    Text(
                        if (place.isEmpty()) stringResource(R.string.audiocheck_mic_no_place) else place.joinToString(" · "),
                        style = typography.label,
                        color = colors.inkSecondary,
                    )
                }
            }
        }
        RowChevron(Modifier.graphicsLayer { rotationZ = -90f })
    }
}

/** 机身轮廓和麦克风的位置，装饰，读屏念旁边的文字。 */
@Composable
private fun PhoneOutline(spots: List<MicSpot>) {
    val ink = ToolboxTheme.colors.ink
    val body = Category.DEVICE.color.container.copy(alpha = 0.5f)
    Canvas(
        Modifier
            .size(52.dp, 108.dp)
            .clearAndSetSemantics { },
    ) {
        val corner = CornerRadius(12.dp.toPx())
        drawRoundRect(body, cornerRadius = corner)
        drawRoundRect(ink, cornerRadius = corner, style = Stroke(2.5.dp.toPx()))
        // 点离边一点，不压在轮廓线上
        val inset = 9.dp.toPx()
        spots.forEach {
            drawCircle(
                ink,
                4.5.dp.toPx(),
                Offset(inset + it.x * (size.width - inset * 2), size.height - inset - it.y * (size.height - inset * 2)),
            )
        }
    }
}

private const val METERS_PER_INCH = 0.0254f

/** 系统声明的几项。 */
@Composable
private fun SystemSection(hardware: AcousticHardware, recordSource: String?, missing: String, vendorMissing: String) {
    val supported = stringResource(R.string.audiocheck_value_supported)
    val unsupported = stringResource(R.string.audiocheck_value_unsupported)
    val yes = stringResource(R.string.audiocheck_value_yes)
    val no = stringResource(R.string.audiocheck_value_no)
    fun flag(value: Boolean?): String = when (value) {
        true -> supported
        false -> unsupported
        null -> vendorMissing
    }
    val items = listOf(
        KeyValue(stringResource(R.string.audiocheck_key_mic_near_ultrasound), flag(hardware.micNearUltrasound)),
        KeyValue(stringResource(R.string.audiocheck_key_speaker_near_ultrasound), flag(hardware.speakerNearUltrasound)),
        KeyValue(stringResource(R.string.audiocheck_key_unprocessed), flag(hardware.unprocessed)),
        KeyValue(
            stringResource(R.string.audiocheck_key_output_rate),
            hardware.outputSampleRate?.let { stringResource(R.string.audiocheck_value_hz, it) } ?: vendorMissing,
        ),
        KeyValue(
            stringResource(R.string.audiocheck_key_output_buffer),
            hardware.outputFramesPerBuffer?.let { stringResource(R.string.audiocheck_value_frames, it) } ?: vendorMissing,
        ),
        KeyValue(stringResource(R.string.audiocheck_key_low_latency), if (hardware.lowLatency) yes else no),
        KeyValue(stringResource(R.string.audiocheck_key_pro_audio), if (hardware.proAudio) yes else no),
        KeyValue(stringResource(R.string.audiocheck_key_record_source), recordSource ?: missing, wide = true),
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel(stringResource(R.string.audiocheck_section_system))
        KeyValueGrid(items)
    }
}

/** 每颗麦克风一块；清单读不到或是空表时一行说明。 */
@Composable
private fun MicrophoneSection(hardware: AcousticHardware, vendorMissing: String) {
    val microphones = hardware.microphones
    if (microphones.isNullOrEmpty()) {
        ControlCard {
            Text(
                stringResource(R.string.audiocheck_no_mic_list),
                style = ToolboxTheme.typography.note,
                color = ToolboxTheme.colors.inkSecondary,
            )
        }
        return
    }
    microphones.take(MicSpecFormat.MAX_LISTED).forEachIndexed { i, mic ->
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionLabel(stringResource(R.string.audiocheck_mic_title, i + 1, stringResource(MicSpecFormat.type(mic.type))))
            KeyValueGrid(micItems(mic, vendorMissing))
        }
    }
    if (microphones.size > MicSpecFormat.MAX_LISTED) {
        Text(
            stringResource(R.string.audiocheck_mics_more, MicSpecFormat.MAX_LISTED, microphones.size),
            style = ToolboxTheme.typography.note,
            color = ToolboxTheme.colors.inkSecondary,
        )
    }
}

@Composable
private fun micItems(mic: MicSpec, vendorMissing: String): List<KeyValue> {
    val location = MicSpecFormat.location(mic.location)?.let { stringResource(it) }
    val directionality = MicSpecFormat.directionality(mic.directionality)?.let { stringResource(it) }
    val sensitivity = MicSpecFormat.decibels(mic.sensitivityDbfs)?.let { stringResource(R.string.audiocheck_value_dbfs, it) }
    val maxSpl = MicSpecFormat.decibels(mic.maxSplDb)?.let { stringResource(R.string.audiocheck_value_spl, it) }
    val minSpl = MicSpecFormat.decibels(mic.minSplDb)?.let { stringResource(R.string.audiocheck_value_spl, it) }
    val points = mic.responsePoints?.let { stringResource(R.string.audiocheck_value_points, it) }
    return listOf(
        KeyValue(stringResource(R.string.audiocheck_key_location), location ?: vendorMissing),
        KeyValue(stringResource(R.string.audiocheck_key_directionality), directionality ?: vendorMissing),
        KeyValue(stringResource(R.string.audiocheck_key_device_type), stringResource(MicSpecFormat.type(mic.type))),
        KeyValue(stringResource(R.string.audiocheck_key_sensitivity), sensitivity ?: vendorMissing),
        KeyValue(stringResource(R.string.audiocheck_key_max_spl), maxSpl ?: vendorMissing),
        KeyValue(stringResource(R.string.audiocheck_key_min_spl), minSpl ?: vendorMissing),
        KeyValue(stringResource(R.string.audiocheck_key_response_points), points ?: vendorMissing),
        KeyValue(
            stringResource(R.string.audiocheck_key_position),
            MicSpecFormat.position(mic.x, mic.y, mic.z) ?: vendorMissing,
            wide = true,
        ),
    )
}

/** 主读数区的位置上放什么：权限提示、出错面板、读数区。按种类过渡（[AnimatedContent] 的 contentKey）。 */
private sealed interface PanelSlot {
    data class Permission(val permission: PermissionUiState) : PanelSlot
    data class Failure(val failure: MicFailure) : PanelSlot
    data object Reading : PanelSlot
}

/** 麦克风打不开或中途断了：占主读数区的位置，说明原因，给「重试」。「重试」和主按钮一样，外接输出时置灰。 */
@Composable
private fun FailurePanel(failure: MicFailure, enabled: Boolean, onRetry: () -> Unit) {
    InstrumentPanel(
        containerColor = Category.DEVICE.color.container,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text(
            text = stringResource(
                when (failure) {
                    MicFailure.OPEN_FAILED -> R.string.audiocheck_mic_open_failed
                    MicFailure.STREAM_ERROR -> R.string.audiocheck_mic_stream_error
                },
            ),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(
            text = stringResource(R.string.audiocheck_mic_retry),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
        )
    }
}

// ── 预览用的数据，页面的预览在 feature/checkup ──

internal val previewHardware = AcousticHardware(
    microphones = listOf(
        MicSpec(15, 1, 1, 0.021f, 0.004f, 0.006f, -37f, 132.5f, 28.4f, 46),
        MicSpec(15, 1, null, 0.046f, 0.158f, 0.006f, null, null, null, null),
    ),
    micNearUltrasound = true,
    speakerNearUltrasound = null,
    unprocessed = true,
    outputSampleRate = 48_000,
    outputFramesPerBuffer = 192,
    lowLatency = true,
    proAudio = true,
)

internal fun previewResult(gated: Boolean = true, clipped: Boolean = false): ResponseResult {
    val edges = ResponseMath.bandEdges()
    val centers = ResponseMath.centers(edges)
    val bands = centers.indices.map { b ->
        val hz = centers[b]
        val db = when {
            hz < 600 -> -24 + 18 * ln(hz / 220) / ln(600.0 / 220)
            hz < 9_000 -> 0.6 * sin(hz / 700)
            else -> -40 * ln(hz / 9_000) / ln(22_000.0 / 9_000)
        }
        BandLevel(edges[b].toDouble(), edges[b + 1].toDouble(), db, 30.0, valid = hz < 20_000)
    }
    return ResponseMath.summarize(bands, clipped, DelayEstimate(-18, if (gated) 12 else 3, gated))
}
