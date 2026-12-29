package dev.toolbox.feature.compass

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.measure.AngleMath
import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionAction
import dev.toolbox.core.permission.PermissionGate
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.StillPicture
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.liveDrawWithCache
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberLiveReading
import dev.toolbox.ui.components.rememberLongWait
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.haptics.ArrivalDetector
import dev.toolbox.ui.haptics.ArrivalHaptic
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberTrajectoryValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull

/** 指南针入口。签名固定，导航图直接调用。 */
@Composable
fun CompassRoute(nav: AppNavigator) {
    val vm = appViewModel {
        CompassViewModel(
            it.sources,
            skyViewSupported = it.hardware.supports(ToolCatalog[ToolId.SKY_VIEW]),
            options = it.options.of(ToolId.COMPASS),
        )
    }
    // 页面展开完才订阅磁力计和旋转向量：转场里是完整的版式（方向角「—」），不在容器变换中间逐帧重组。
    // 方向角、磁场每秒变几十次：只把 State 传下去，写数字的地方自己读
    val state = vm.state.collectAsStateWhenSettled()
    // 表盘每个显示帧都转（轨迹每秒换 60 次，帧间按帧时间求值）：只传 State，在绘制阶段读
    val dialTrajectory = vm.dialHeading.collectAsStateWhenSettled()
    val dial = rememberTrajectoryValue { dialTrajectory.value }

    // 定位权限只在点「真北」时才申请，进入页面不申请
    val gate = rememberPermissionGate(AppPermission.LOCATION_APPROXIMATE)
    LaunchedEffect(gate.state.isReady) { if (gate.state.isReady) vm.restoreNorth() }
    var awaitingPermission by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // 点「真北」后由这里做下一步（申请 / 去设置 / 去打开定位）并等结果
    LaunchedEffect(awaitingPermission) {
        if (!awaitingPermission) return@LaunchedEffect
        if (awaitPermissionOutcome(gate, lifecycle)) vm.useTrueNorth() else vm.onTrueNorthDeclined(gate.state)
        awaitingPermission = false
    }

    CompassScreen(
        state = state,
        dialHeading = { dial.value },
        onBack = nav::back,
        onSelectNorth = { index ->
            when {
                index == 0 -> vm.useMagneticNorth()
                gate.state.isReady -> vm.useTrueNorth()
                !awaitingPermission -> awaitingPermission = true
            }
        },
        onToggleHold = vm::toggleHold,
        onSkyView = { nav.openTool(ToolId.SKY_VIEW) },
    )
}

/**
 * 做「申请定位权限 / 去设置 / 去打开定位」这一步并等结果：返回最终是否可以用定位。
 *
 * - 申请：等权限闸门发出「本次申请结束」（系统返回申请结果），不按计时猜，系统对话框出来得多慢都行。
 * - 去设置 / 去打开定位：没有申请结果可等，按页面离开再回到前台算；回来时闸门已重新检查过状态。
 */
private suspend fun awaitPermissionOutcome(gate: PermissionGate, lifecycle: Lifecycle): Boolean =
    when (gate.state.nextAction) {
        PermissionAction.NONE -> gate.state.isReady
        PermissionAction.REQUEST -> gate.requestAndAwait().isReady
        PermissionAction.OPEN_APP_SETTINGS, PermissionAction.OPEN_LOCATION_SETTINGS -> {
            gate.performNextAction()
            awaitReturnFromSettings(gate, lifecycle)
        }
    }

/**
 * 打开系统设置页后，等用户回来再看能不能用定位。
 * 打开设置页会让页面立刻离开前台；万一没离开（设置页没打开），等一会儿后按当时的状态算，免得按钮一直没反应。
 */
private suspend fun awaitReturnFromSettings(gate: PermissionGate, lifecycle: Lifecycle): Boolean {
    val ready = snapshotFlow { gate.state.isReady }
    val firstEvent = withTimeoutOrNull(SETTINGS_LEAVE_TIMEOUT_MILLIS) {
        merge(
            ready.filter { it }.map { Outcome.READY },
            lifecycle.currentStateFlow.filter { !it.isAtLeast(Lifecycle.State.RESUMED) }.map { Outcome.LEFT },
        ).first()
    }
    return when (firstEvent) {
        Outcome.READY -> true
        null -> gate.state.isReady
        Outcome.LEFT -> {
            lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
            withTimeoutOrNull(500) { ready.first { it } } ?: false
        }
    }
}

private enum class Outcome { READY, LEFT }

private const val SETTINGS_LEAVE_TIMEOUT_MILLIS = 3_000L

/**
 * 指南针页面，只收状态。
 *
 * @param state 方向角和磁场在写数字的地方才读，页面本身只看其余的（[CompassUiState.frame]）。
 * @param dialHeading 磁北方向角，每帧可能都不同；只在绘制阶段调用。真北时表盘自己加上 [CompassUiState.declination]。
 * @param onSelectNorth 0 = 磁北，1 = 真北。
 */
@Composable
fun CompassScreen(
    state: State<CompassUiState>,
    dialHeading: () -> Float?,
    onBack: () -> Unit,
    onSelectNorth: (Int) -> Unit,
    onToggleHold: () -> Unit,
    onSkyView: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val frame by rememberStructure(state) { state.value.frame }
    NorthHaptic(state)
    ToolScaffold(
        title = stringResource(R.string.tool_compass),
        onBack = onBack,
        backContentDescription = stringResource(R.string.compass_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.compass_show_info),
        held = frame.held,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (frame.held) R.string.compass_held else R.string.compass_hold),
                        onClick = onToggleHold,
                        active = frame.held,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = frame.available,
                    )
                },
                secondary = {
                    // 本机没有卫星定位硬件时置灰，不跳到一个永远搜不到卫星的页面
                    SecondaryActionButton(stringResource(R.string.tool_sky_view), onSkyView, enabled = frame.skyViewSupported)
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.compass_info_title),
                closeContentDescription = stringResource(R.string.compass_close_info),
                rows = compassInfoRows(frame.magRangeMicroTesla, frame.headingSource),
            )
        },
    ) {
        if (!frame.available) {
            InstrumentPanel(category.container) {
                Text(
                    text = stringResource(
                        if (!frame.magnetometerPresent) R.string.compass_no_sensor else R.string.compass_no_orientation_sensor,
                    ),
                    style = ToolboxTheme.typography.cardTitle,
                    color = colors.ink,
                )
            }
            return@ToolScaffold
        }
        // 磁干扰就写在表盘中间、方位名那一行（判定带回差，见 CompassMath.interference）
        CompassStage(frame, state, dialHeading)
        SegmentedToggle(
            labels = listOf(stringResource(R.string.compass_magnetic_north), stringResource(R.string.compass_true_north)),
            selectedIndex = if (frame.trueNorthSelected) 1 else 0,
            onSelect = onSelectNorth,
        )
        CompassCards(frame, state)
    }
}

/**
 * 读数走到正北（显示 0°）的那一刻轻轻一下。显示的方向角一变就要判一次，单独一个函数，只重组它自己。
 */
@Composable
private fun NorthHaptic(state: State<CompassUiState>) {
    // 偏开 5° 以上才重新上膛，报出后 0.4 s 内的抖动（马达线圈对磁力计的影响）不算离开
    val detector = remember { ArrivalDetector(crossWindow = CompassMath.NORTH_CROSS_WINDOW_DEGREES) }
    val offset by rememberStructure(state) { state.value.heading?.let(CompassMath::northOffset) }
    ArrivalHaptic(
        detector = detector,
        offset = offset,
        enter = CompassMath.NORTH_ENTER_DEGREES,
        exit = CompassMath.NORTH_EXIT_DEGREES,
        origin = "compass.north",
    )
}

/**
 * 磁场、校准状态；选了真北再多一张磁偏角（磁北用不上它），前两张收窄、它从右边滑进来，切回磁北时反过来。
 * 真北没能启用时，原因也写在磁偏角这张里，几秒后收走。
 *
 * @param frame 除了数字以外的（[CompassUiState.frame]），磁场的数字从 [state] 读。
 */
@Composable
private fun CompassCards(frame: CompassUiState, state: State<CompassUiState>) {
    val missing = stringResource(R.string.value_missing)
    val hasField = frame.fieldMicroTesla != null
    // 磁场和校准状态一打开就有读数，先空着，等久了还没有才写「—」
    val absent = if (rememberLongWait(!hasField)) missing else ""
    // 读数没了以后写「—」，卡片认得出来，淡出时画的还是最后的数
    val field: () -> String = if (hasField) {
        { state.value.fieldMicroTesla?.let(CompassMath::formatField) ?: missing }
    } else {
        { absent }
    }
    val notice = frame.notice
    // 定位往往很快，先空着，久了才写「定位中」
    val locating = notice == CompassNotice.LOCATING
    val longLocating = rememberLongWait(locating)
    val declination = when {
        locating && !longLocating -> DeclinationText("", numeric = true, kind = "")
        notice != null -> DeclinationText(stringResource(noticeText(notice)), numeric = false, kind = notice)
        else -> frame.declination?.let { DeclinationText(CompassMath.formatDeclination(it), numeric = true, kind = Unit) }
    }
    // 收走的过程中写的还是最后的内容
    val shown = rememberLastNonNull(declination) ?: DeclinationText("", numeric = true, kind = "")
    val share = animateFloatAsState(
        if (frame.trueNorthSelected || notice != null) 1f else 0f,
        ToolboxTheme.motion.layoutChange(),
        label = "compass-declination",
    )
    ReadingCardRow(lastShare = { share.value }) {
        ReadingCard(
            label = stringResource(R.string.compass_field),
            value = field,
            size = ReadingCardSize.Small,
            valueKind = if (hasField) Unit else absent,
        )
        val calibration = frame.accuracy?.let { stringResource(calibrationText(it)) } ?: absent
        ReadingCard(
            label = stringResource(R.string.compass_calibration),
            value = calibration,
            size = ReadingCardSize.Small,
            numeric = false,
            valueKind = calibration,
        )
        ReadingCard(
            label = stringResource(R.string.compass_declination),
            value = shown.text,
            size = ReadingCardSize.Small,
            numeric = shown.numeric,
            valueKind = shown.kind,
        )
    }
}

/** 磁偏角这张卡写什么；[kind] 变了才过渡。 */
private data class DeclinationText(val text: String, val numeric: Boolean, val kind: Any)

/**
 * 正方形仪表区：表盘在固定的指针下面转，中间是方向角和八方位名称。
 *
 * 表盘每帧直接转到最新的方向角，不再加跟随动画：读数本身已经是每帧一条（ViewModel 按帧合并），
 * 再补 90 ms 的过渡只会让表盘落后于手。没有插值也就没有「走远路」的问题：359° 到 1° 是相邻两帧各画一次，
 * 中间不经过 180°。方向角暂时没有（手机竖直）时停在最后一个角度。
 *
 * 只有「没有方向角 → 有」时过渡一次：表盘从停着的角度转过去，方位字和数字一起淡入。还没有读数时只有一圈刻度，不写「—」。
 *
 * @param frame 除了数字以外的（[CompassUiState.frame]），中间的方向角从 [state] 读。
 */
@Composable
private fun CompassStage(frame: CompassUiState, state: State<CompassUiState>, dialHeading: () -> Float?) {
    val interference = frame.interference
    val center = rememberSteadyCenter(frame.center)
    // 手机刚竖起来、数字正在淡出时，写的还是最后的方向角
    val number = rememberLiveReading(missing = null) { state.value.heading?.let(CompassMath::formatDial) }
    val octant by rememberStructure(state) { state.value.heading?.let(HeadingMath::octant) }
    val dirName = rememberLastNonNull(octant)?.let { stringArrayResource(R.array.compass_directions)[it] }
    val motion = ToolboxTheme.motion
    val live = center == DialCenter.HEADING
    val readingAlpha = animateFloatAsState(if (live) 1f else 0f, if (live) motion.readingIn() else motion.valueOut(), label = "compass-reading")
    val uprightAlpha = animateFloatAsState(
        if (center == DialCenter.UPRIGHT) 1f else 0f,
        if (center == DialCenter.UPRIGHT) motion.valueIn() else motion.valueOut(),
        label = "compass-upright",
    )
    // 0 = 停在原来的角度，1 = 跟着方向角
    val turn = animateFloatAsState(if (live) 1f else 0f, if (live) motion.arrive() else snap(), label = "compass-turn")
    // 切换磁北、真北时表盘转过这几度，不跳
    val declination = animateFloatAsState(frame.declination ?: 0f, motion.arrive(), label = "compass-north")
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val resources = LocalResources.current
    val noHeading = stringResource(R.string.compass_no_heading)
    val interferenceText = stringResource(R.string.compass_interference)
    val semantics = when {
        center == DialCenter.UPRIGHT -> Modifier.clearAndSetSemantics { contentDescription = noHeading }
        center == DialCenter.EMPTY || dirName == null -> Modifier.clearAndSetSemantics { }
        else -> Modifier.spoken {
            resources.getString(R.string.compass_dial_description, dirName, number.text()) +
                if (interference) "，$interferenceText" else ""
        }
    }

    InstrumentStage(containerColor = category.container) {
        CompassDial(dialHeading, readingAlpha, turn, declination)
        Box(contentAlignment = Alignment.Center, modifier = semantics) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.graphicsLayer { alpha = readingAlpha.value },
            ) {
                NumericText(
                    text = number.text,
                    style = typography.readingDial,
                    color = colors.ink,
                )
                // 这一行平时是八方位名，有磁干扰时换成警示；方位名变了直接换，换成警示才过渡
                val line = rememberValueSwap(
                    key = interference,
                    value = if (interference) {
                        stringResource(R.string.compass_interference_short) to colors.ink
                    } else {
                        dirName.orEmpty() to category.onContainerSecondary
                    },
                )
                Text(
                    text = line.shown.first,
                    style = typography.cardTitle,
                    color = line.shown.second,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .padding(horizontal = 72.dp)
                        .graphicsLayer { alpha = line.alpha() },
                )
            }
            Text(
                text = noHeading,
                style = typography.pageTitle,
                color = colors.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(horizontal = 72.dp)
                    .graphicsLayer { alpha = uprightAlpha.value },
            )
        }
    }
}

/**
 * 一圈刻度和「北 东 南 西」跟着方向角转，指针不动。
 *
 * 刻度和字转的时候样子不变：录在一份 [StillPicture] 里，每帧只换个角度贴上去。
 * 单独一个函数：外面那层在八方位名换了时会重组，跟着它就要重新量字、重录一遍。
 *
 * @param readingAlpha 方位字的透明度。
 * @param turn 0 = 停在原来的角度，1 = 跟着方向角。
 * @param declination 磁北换到真北要加的度数。
 */
@Composable
private fun CompassDial(dialHeading: () -> Float?, readingAlpha: State<Float>, turn: State<Float>, declination: State<Float>) {
    val colors = ToolboxTheme.colors
    val directions = stringArrayResource(R.array.compass_directions)

    // 停着时的角度（跟着方向角时就是最后画过的角度）；只在绘制阶段读写，不是状态，不引起重组
    val lastAngle = remember { FloatArray(1) }

    val measurer = rememberTextMeasurer()
    val localDensity = LocalDensity.current
    // 表盘上的「北 东 南 西」是图形的一部分，跟着表盘转；字号按表盘缩放，不随系统字体变
    val labelBase = TextStyle(fontWeight = FontWeight.ExtraBold, color = colors.ink)
    // 指针的 Path 和四个方位字的排版只跟仪表区大小有关，放进绘制缓存，大小不变就不再新建、不再量字
    Spacer(
        Modifier
            .fillMaxSize()
            .clearAndSetSemantics { }
            .liveDrawWithCache {
                val s = size.minDimension / 350f
                val c = size.center
                // 固定指针：宽 24、高 26 的倒三角，贴着仪表区顶边
                val pointer = Path().apply {
                    moveTo(c.x - 12f * s, 0f)
                    lineTo(c.x + 12f * s, 0f)
                    lineTo(c.x, 26f * s)
                    close()
                }
                // 四个方位字：北 30、其余 20
                val labels = List(4) { k ->
                    val fontPx = (if (k == 0) 30f else 20f) * s
                    val style = labelBase.copy(fontSize = with(localDensity) { fontPx.toSp() })
                    measurer.measure(directions[k * 2], style)
                }
                val face = StillPicture()
                onDrawBehind {
                    val now = dialHeading()?.let { it + declination.value }
                    val angle = when {
                        now == null -> lastAngle[0]
                        turn.value < 1f -> AngleMath.lerp(lastAngle[0], now, turn.value)
                        else -> AngleMath.normalize(now).also { lastAngle[0] = it }
                    }
                    val labelAlpha = readingAlpha.value
                    rotate(degrees = -angle, pivot = c) {
                        face.draw(this, key = labelAlpha) {
                            // 72 道刻度：每 5°，每 30° 一道长的，四个正方位最长
                            for (i in 0 until 72) {
                                val h = when {
                                    i % 18 == 0 -> 24f
                                    i % 6 == 0 -> 16f
                                    else -> 9f
                                }
                                val alpha = if (i % 6 == 0) 1f else 0.4f
                                rotate(degrees = i * 5f, pivot = c) {
                                    drawRoundRect(
                                        color = colors.ink.copy(alpha = alpha),
                                        topLeft = Offset(c.x - 1.5f * s, c.y - 158f * s),
                                        size = Size(3f * s, h * s),
                                        cornerRadius = CornerRadius(2f * s),
                                    )
                                }
                            }
                            // 字的上沿离中心 128 / 124
                            for (k in 0 until 4) {
                                val big = k == 0
                                val fontPx = (if (big) 30f else 20f) * s
                                val layout = labels[k]
                                val top = c.y - (if (big) 128f else 124f) * s
                                rotate(degrees = k * 90f, pivot = c) {
                                    drawText(
                                        layout,
                                        topLeft = Offset(c.x - layout.size.width / 2f, top + (fontPx - layout.size.height) / 2f),
                                        alpha = labelAlpha,
                                    )
                                }
                            }
                        }
                    }
                    drawPath(pointer, colors.ink)
                }
            },
    )
}

/**
 * 有方向角时马上跟；没有了要持续一会儿才换：手机抬起来的一瞬间方向角会断一下，不为这个闪提示。
 */
@Composable
private fun rememberSteadyCenter(center: DialCenter): DialCenter {
    var shown by remember { mutableStateOf(center) }
    LaunchedEffect(center) {
        if (center != DialCenter.HEADING) delay(CENTER_LOST_MILLIS)
        shown = center
    }
    return if (center == DialCenter.HEADING) center else shown
}

private const val CENTER_LOST_MILLIS = 500L

/** 真北没能启用时写在「磁偏角」卡片里的短语。 */
private fun noticeText(notice: CompassNotice): Int = when (notice) {
    CompassNotice.LOCATING -> R.string.compass_notice_locating
    CompassNotice.NO_LOCATION -> R.string.compass_notice_no_location
    CompassNotice.PERMISSION_DENIED, CompassNotice.PERMISSION_PERMANENTLY_DENIED -> R.string.compass_notice_denied
    CompassNotice.LOCATION_OFF -> R.string.compass_notice_location_off
}

private fun calibrationText(accuracy: SensorAccuracy): Int = when (accuracy) {
    SensorAccuracy.HIGH -> R.string.compass_calibration_high
    SensorAccuracy.MEDIUM -> R.string.compass_calibration_medium
    SensorAccuracy.LOW -> R.string.compass_calibration_low
    SensorAccuracy.UNRELIABLE, SensorAccuracy.NO_CONTACT -> R.string.compass_calibration_unreliable
}

@Composable
private fun compassInfoRows(rangeMicroTesla: Float?, source: HeadingSource): List<InfoSheetRow> {
    val range = if (rangeMicroTesla != null) {
        stringResource(R.string.compass_info_range_value, Math.round(rangeMicroTesla).toString())
    } else {
        stringResource(R.string.compass_info_range_unknown)
    }
    val sourceText = stringResource(
        if (source == HeadingSource.ACCEL_MAGNETOMETER) R.string.compass_source_fallback else R.string.compass_source_rotation_vector,
    )
    return listOf(
        InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.compass_info_what)),
        InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.compass_info_usage)),
        InfoSheetRow(stringResource(R.string.ui_note_reference), stringResource(R.string.compass_info_reference, sourceText)),
        InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.compass_info_range, range)),
        InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.compass_info_error)),
        InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.compass_info_failure)),
    )
}

// ── 预览 ──

@Composable
private fun CompassPreviewFrame(state: CompassUiState) {
    ToolboxTheme(reducedMotion = true) {
        CompassScreen(
            state = rememberUpdatedState(state),
            dialHeading = { state.heading?.let { it - (state.declination ?: 0f) } },
            onBack = {},
            onSelectNorth = {},
            onToggleHold = {},
            onSkyView = {},
        )
    }
}

private val sample = CompassUiState(heading = 247f, fieldMicroTesla = 47.3f, accuracy = SensorAccuracy.HIGH, magRangeMicroTesla = 4912f)

@Preview(name = "磁北", widthDp = 390, heightDp = 844)
@Composable
private fun CompassMagneticPreview() = CompassPreviewFrame(sample)

@Preview(name = "真北 · 已锁定", widthDp = 390, heightDp = 844)
@Composable
private fun CompassTrueNorthPreview() =
    CompassPreviewFrame(sample.copy(heading = 241.2f, trueNorthSelected = true, declination = -5.8f, held = true))

@Preview(name = "等读数", widthDp = 390, heightDp = 844)
@Composable
private fun CompassWaitingPreview() = CompassPreviewFrame(CompassUiState(magRangeMicroTesla = 4912f))

@Preview(name = "手机竖着", widthDp = 390, heightDp = 844)
@Composable
private fun CompassUprightPreview() =
    CompassPreviewFrame(sample.copy(heading = null, upright = true))

@Preview(name = "磁干扰 · 拒绝定位 · 360 dp 大字", widthDp = 360, heightDp = 900, fontScale = 1.3f)
@Composable
private fun CompassInterferencePreview() = CompassPreviewFrame(
    sample.copy(
        heading = 3f,
        fieldMicroTesla = 182.4f,
        interference = true,
        accuracy = SensorAccuracy.LOW,
        notice = CompassNotice.PERMISSION_DENIED,
        headingSource = HeadingSource.ACCEL_MAGNETOMETER,
    ),
)

@Preview(name = "没有磁力计", widthDp = 390, heightDp = 844)
@Composable
private fun CompassNoSensorPreview() = CompassPreviewFrame(CompassUiState(magnetometerPresent = false, headingSource = HeadingSource.NONE))
