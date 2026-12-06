package dev.toolbox.feature.audiocheck

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.AudioPageEffects
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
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
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SectionLabel
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.ln
import kotlin.math.sin

/** 声学硬件体检入口。签名固定，导航图直接调用。 */
@Composable
fun AudioCheckRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel { AudioCheckViewModel(context, it.sources.microphone) }
    // 转场走完再订阅（输出路由的监听也在这时才注册）；转场期间是初始状态
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    // 点过「测频响」而且没有权限时才出权限提示；进页面不出（上面的硬件信息不需要权限）
    var asked by rememberSaveable { mutableStateOf(false) }
    AudioPageEffects(playing = state.measuring, onStop = vm::stop)
    // 测量时靠麦克风录扫频：马达那一下会混进录音，测量期间整个界面不出触感
    QuietHaptics(active = state.measuring, reason = "audiocheck-measuring")
    LaunchedEffect(gate.state.isReady) {
        // 测量中权限被收回：停。刚拿到权限：麦克风清单之前没读到的话再读一次
        if (gate.state.isReady) vm.reloadHardware() else vm.stop()
    }
    AudioCheckScreen(
        state = state,
        permission = gate.state,
        showPermission = asked && !gate.state.isReady,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggle = { if (state.measuring || gate.state.isReady) vm.toggle() else asked = true },
        onRetry = vm::retry,
        onRawData = { nav.openDataSource(DataSourceId.MICROPHONE) },
    )
}

/** 声学硬件体检页面（无状态）。 */
@Composable
fun AudioCheckScreen(
    state: AudioCheckUiState,
    permission: PermissionUiState,
    showPermission: Boolean,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onRetry: () -> Unit,
    onRawData: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.DEVICE.color
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val missing = stringResource(R.string.value_missing)
    val vendorMissing = stringResource(R.string.audiocheck_vendor_missing)
    ToolScaffold(
        title = stringResource(R.string.tool_audio_check),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.audiocheck_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.measuring) R.string.audiocheck_stop else R.string.audiocheck_start),
                        onClick = onToggle,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.measuring,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = state.canToggle,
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
                title = stringResource(R.string.audiocheck_info_title),
                closeContentDescription = stringResource(R.string.audiocheck_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.audiocheck_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.audiocheck_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.audiocheck_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.audiocheck_info_failure)),
                ),
            )
        },
    ) {
        val failure = state.measure.failure
        val slot = when {
            showPermission -> PanelSlot.Permission(permission)
            failure != null -> PanelSlot.Failure(failure)
            else -> PanelSlot.Reading
        }
        // 权限提示、出错面板、读数区之间按种类换，读数变化不触发过渡
        AnimatedContent(
            targetState = slot,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { motion.contentSwap() },
            contentKey = { it::class },
            label = "audiocheck-panel",
        ) { s ->
            when (s) {
                is PanelSlot.Permission -> PermissionPrompt(
                    state = s.permission,
                    rationale = stringResource(R.string.audiocheck_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                is PanelSlot.Failure -> FailurePanel(s.failure, enabled = state.canToggle, onRetry = onRetry)
                PanelSlot.Reading -> CheckPanel(state, missing)
            }
        }
        val result = state.result
        // 插上耳机、连上蓝牙时出现的提醒：跟在读数卡下面，连同间距一起展开、收起
        FollowedBy(
            value = state.route.takeIf { state.externalOutput },
            gap = ToolboxDimens.SectionGapCompact,
            above = {
                ReadingCardRow {
                    val count = state.hardware?.builtInMicCount
                    ReadingCard(
                        label = stringResource(R.string.audiocheck_card_mics),
                        value = count?.toString() ?: missing,
                        dark = true,
                        size = ReadingCardSize.Small,
                        caption = count?.let { stringResource(R.string.audiocheck_mic_unit) },
                    )
                    // 标签写这一格实际用上的频段范围，不是选段用的 18–21 kHz
                    val (nearLow, nearHigh) = ResponseMath.nearUltrasoundSpan(result)
                    val nearLabel = stringResource(
                        R.string.audiocheck_card_near_ultrasound,
                        ResponseMath.formatKhz(nearLow) ?: missing,
                        ResponseMath.formatKhz(nearHigh) ?: missing,
                    )
                    GradeCard(nearLabel, result, result?.nearUltrasoundDb, missing)
                    GradeCard(stringResource(R.string.audiocheck_card_high), result, result?.highDb, missing)
                }
            },
        ) { route ->
            NoteBar(
                text = stringResource(R.string.audiocheck_warn_external, stringResource(route.label)),
                label = stringResource(R.string.ui_note_caution),
                tone = NoteTone.Caution,
            )
        }
        state.hardware?.let { hardware ->
            SystemSection(hardware, state.recordSource, missing, vendorMissing)
            MicrophoneSection(hardware, vendorMissing)
        }
        NoteBar(text = stringResource(R.string.audiocheck_usage), label = stringResource(R.string.ui_note_usage))
        NoteBar(text = stringResource(R.string.audiocheck_limit), label = stringResource(R.string.ui_note_limit))
        NoteBar(
            text = stringResource(R.string.audiocheck_caution),
            label = stringResource(R.string.ui_note_caution),
            tone = NoteTone.Caution,
        )
    }
}

/** 近超声、高频两格：相对电平，下面一行分档；没测过时不给分档。 */
@Composable
private fun GradeCard(label: String, result: ResponseResult?, db: Double?, missing: String) {
    val caption = result?.let {
        stringResource(
            when (ResponseMath.grade(db)) {
                ResponseGrade.OK -> R.string.audiocheck_grade_ok
                ResponseGrade.WEAK -> R.string.audiocheck_grade_weak
                ResponseGrade.NONE -> R.string.audiocheck_grade_none
                ResponseGrade.UNKNOWN -> R.string.audiocheck_grade_unknown
            },
        )
    }
    ReadingCard(
        label = label,
        value = ResponseMath.formatRelativeDb(db) ?: missing,
        size = ReadingCardSize.Small,
        caption = caption,
    )
}

/** 主读数区：状态、可用上限、说明行、频响曲线、坐标字。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CheckPanel(state: AudioCheckUiState, missing: String) {
    val category = Category.DEVICE.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val measure = state.measure
    val result = measure.result
    val statusText = stringResource(
        when (measure.status) {
            CheckStatus.IDLE -> R.string.audiocheck_status_idle
            CheckStatus.MEASURING -> R.string.audiocheck_status_measuring
            CheckStatus.DONE -> R.string.audiocheck_status_done
            CheckStatus.NOT_HEARD -> R.string.audiocheck_status_not_heard
        },
    )
    val limit = ResponseMath.formatKhz(result?.upperLimitHz)
    val unit = stringResource(R.string.audiocheck_unit_khz)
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
        null -> if (result != null && !result.gated && !measure.measuring) {
            stringResource(R.string.audiocheck_hero_caption) + stringResource(R.string.audiocheck_ungated)
        } else {
            stringResource(R.string.audiocheck_hero_caption)
        }
    }
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(PanelGap)) {
        // 路径标签一行放不下时整个换到下一行、靠右，不折成两行
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(statusText)
            if (result?.clipped == true && !measure.measuring) StatusChip(stringResource(R.string.audiocheck_clipped), tone = ChipTone.Alert)
            Spacer(Modifier.weight(1f))
            StatusChip(stringResource(R.string.audiocheck_chip_path), tone = ChipTone.Track)
        }
        HeroReading(
            value = limit ?: missing,
            unit = unit,
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = heroDescription },
        )
        Text(text = caption, style = typography.bodyStrong, color = category.onContainerSecondary)
        ResponsePlot(result)
        // 被抢走音频焦点、打不开时的说明：连同间距一起展开、收起
        FollowedBy(
            value = measure.stopReason?.message,
            gap = PanelGap,
            above = {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clearAndSetSemantics { },
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    listOf(R.string.audiocheck_axis_low, R.string.audiocheck_axis_mid, R.string.audiocheck_axis_high)
                        .forEach { NumericText(stringResource(it), style = typography.numericAxis, color = category.onContainerSecondary) }
                }
            },
        ) {
            Text(stringResource(it), style = typography.bodyStrong, color = colors.ink)
        }
    }
}

/**
 * 频响曲线：横轴 220 Hz–22 kHz（对数），纵轴 −50…+10 dB（相对中频），0 dB 处一条参考线。
 * 无效频段处断开；还没有结果时只画底线。
 */
@Composable
private fun ResponsePlot(result: ResponseResult?) {
    val ink = ToolboxTheme.colors.ink
    val off = ToolboxTheme.colors.meterOff
    val description = stringResource(
        if (result == null) R.string.audiocheck_plot_description_empty else R.string.audiocheck_plot_description,
    )
    val segments = remember(result) { result?.let { ResponseMath.plotSegments(it.bands) }.orEmpty() }
    val path = remember { Path() }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(110.dp)
            .semantics { contentDescription = description },
    ) {
        val stroke = 3.dp.toPx()
        val top = stroke
        val bottom = size.height - stroke
        if (result == null) {
            drawLine(off, Offset(0f, bottom), Offset(size.width, bottom), strokeWidth = stroke, cap = StrokeCap.Round)
            return@Canvas
        }
        val zeroY = bottom - ResponseMath.plotY(0.0) * (bottom - top)
        drawLine(off, Offset(0f, zeroY), Offset(size.width, zeroY), strokeWidth = 2.dp.toPx())
        path.reset()
        segments.forEach { points ->
            if (points.size == 1) {
                val (x, y) = points[0]
                drawCircle(ink, radius = stroke / 2, center = Offset(x * size.width, bottom - y * (bottom - top)))
            }
            points.forEachIndexed { i, (x, y) ->
                val px = x * size.width
                val py = bottom - y * (bottom - top)
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
        }
        drawPath(path, ink, style = Stroke(width = stroke, join = StrokeJoin.Round, cap = StrokeCap.Round))
    }
}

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

/** 主读数区里各行的间距。 */
private val PanelGap = 12.dp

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

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

private val previewHardware = AcousticHardware(
    microphones = listOf(
        MicSpec(15, 1, 1, 0.012f, 0.004f, 0.006f, -37f, 132.5f, 28.4f, 46),
        MicSpec(15, 1, null, MicSpec.UNKNOWN_FLOAT, MicSpec.UNKNOWN_FLOAT, MicSpec.UNKNOWN_FLOAT, null, null, null, null),
    ),
    micNearUltrasound = true,
    speakerNearUltrasound = null,
    unprocessed = true,
    outputSampleRate = 48_000,
    outputFramesPerBuffer = 192,
    lowLatency = true,
    proAudio = true,
)

private fun previewResult(gated: Boolean = true, clipped: Boolean = false): ResponseResult {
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

@Composable
private fun AudioCheckPreview(
    state: AudioCheckUiState,
    permission: PermissionUiState = granted,
    showPermission: Boolean = false,
) {
    ToolboxTheme(reducedMotion = true) {
        AudioCheckScreen(state, permission, showPermission, {}, {}, {}, {}, {})
    }
}

@Preview(name = "声学体检 · 没测过", widthDp = 390, heightDp = 1600)
@Composable
private fun AudioCheckIdlePreview() = AudioCheckPreview(AudioCheckUiState(hardware = previewHardware, recordSource = "未处理"))

@Preview(name = "声学体检 · 测完", widthDp = 390, heightDp = 1600)
@Composable
private fun AudioCheckDonePreview() = AudioCheckPreview(
    AudioCheckUiState(
        hardware = previewHardware,
        recordSource = "未处理",
        measure = CheckMeasure(result = previewResult(gated = false, clipped = true)),
    ),
)

@Preview(name = "声学体检 · 没录到", widthDp = 390, heightDp = 1600)
@Composable
private fun AudioCheckNotHeardPreview() = AudioCheckPreview(
    AudioCheckUiState(hardware = previewHardware, measure = CheckMeasure(note = CheckNote.NotHeard)),
)

@Preview(name = "声学体检 · 未授权", widthDp = 390, heightDp = 1600)
@Composable
private fun AudioCheckPermissionPreview() = AudioCheckPreview(
    AudioCheckUiState(hardware = previewHardware),
    PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested),
    showPermission = true,
)

@Preview(name = "声学体检 · 麦克风打不开", widthDp = 390, heightDp = 1600)
@Composable
private fun AudioCheckFailurePreview() = AudioCheckPreview(
    AudioCheckUiState(hardware = previewHardware, measure = CheckMeasure(failure = MicFailure.OPEN_FAILED)),
)

@Preview(name = "声学体检 · 清单读不到 · 接着耳机", widthDp = 390, heightDp = 1400)
@Composable
private fun AudioCheckNoListPreview() = AudioCheckPreview(
    AudioCheckUiState(
        hardware = previewHardware.copy(microphones = null),
        measure = CheckMeasure(result = previewResult(), note = CheckNote.RouteChanged(OutputRoute.WIRED)),
        route = OutputRoute.WIRED,
    ),
)

@Preview(name = "声学体检 · 被抢焦点 · 360 dp 大字", widthDp = 360, heightDp = 1800, fontScale = 1.3f)
@Composable
private fun AudioCheckLargeFontPreview() = AudioCheckPreview(
    AudioCheckUiState(
        hardware = previewHardware,
        measure = CheckMeasure(result = previewResult(gated = false, clipped = true), stopReason = StopReason.FOCUS_LOST),
    ),
)
