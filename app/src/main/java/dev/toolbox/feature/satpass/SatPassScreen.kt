package dev.toolbox.feature.satpass

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.FadingText
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.ScrollingOptionGroup
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SheetButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ToolSheet
import dev.toolbox.ui.components.drawSpacecraft
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.haptics.ArrivalDetector
import dev.toolbox.ui.haptics.ArrivalHaptic
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberPageSettled
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** 空间站过境入口。签名固定，导航图直接调用。 */
@Composable
fun SatPassRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val app = context.applicationContext
    val vm = appViewModel {
        SatPassViewModel(
            location = it.sources.location,
            store = PreferencesTleStore(app),
            download = CelesTrakDownload(),
            rotation = it.sources.sensor(DataSourceId.ROTATION_VECTOR),
            hasCompass = it.hardware.has(Hardware.MAGNETOMETER),
            resolver = app.contentResolver,
        )
    }
    val state by vm.state.collectAsStateWhenSettled()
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
        onUpdate = vm::update,
        onKeepStations = vm::keepStations,
        onOpenElements = vm::dismissNotice,
    )
    SatPassScreen(state = state, permission = gate.state, actions = actions)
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
    /** 下载最新的轨道数据。 */
    val onUpdate: () -> Unit = {},
    /** 去掉自己导入的卫星。 */
    val onKeepStations: () -> Unit = {},
    /** 要打开轨道数据卡了。 */
    val onOpenElements: () -> Unit = {},
)

/** 空间站过境页面（无状态）。 */
@Composable
internal fun SatPassScreen(
    state: SatPassUiState,
    permission: PermissionUiState,
    actions: SatPassActions,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var showElements by rememberSaveable { mutableStateOf(false) }
    val category = Category.POSITION.color
    val zone = remember { ZoneId.systemDefault() }
    val openElements = {
        actions.onOpenElements()
        showElements = true
    }
    // 对准的那一下轻轻一下：人在看天不在看屏幕。偏出 8° 以外才重新上膛
    val aim = state.guide?.aim
    val detector = remember { ArrivalDetector() }
    ArrivalHaptic(detector, inside = aim?.aligned == true, beyondExit = aim?.farOff ?: true, origin = "satpass.arrive")
    // 下载、粘贴、导入的结果：读到了确认一下，出错拒绝一下
    // 按显示的那一次（带序号）判变化：同样的提示连着出两次也再给一次
    TransitionHaptic(state.shownNotice, origin = "satpass.import") { _, to -> SatPassModel.noticeHaptic(to?.notice) }
    // 顺利读到新的根数就收起卡片，看上面重新算出来的过境；有跳过、丢掉的留着让人看完
    LaunchedEffect(state.shownNotice) {
        if ((state.notice as? ImportNotice.Loaded)?.clean == true) showElements = false
    }
    ToolScaffold(
        title = stringResource(R.string.tool_sat_pass),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.satpass_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.satpass_info_title),
                closeContentDescription = stringResource(R.string.satpass_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.satpass_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.satpass_info_usage)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.satpass_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.satpass_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.satpass_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.satpass_limit)),
                ),
            )
            ElementsSheet(visible = showElements, onDismiss = { showElements = false }, state = state, actions = actions)
        },
    ) {
        // 已经拿到的位置在权限收回以后照样能算；还没有位置时才用权限提示占住主读数区。
        // 正在定位、正在计算时只有一片地面，读数空着，不另写等待的句子。
        // 只按种类换，每秒的读数不触发；权限提示带着当时的权限状态，退场的那一份照旧画退场前的样子
        val panel = SatPassModel.panel(state, permission.isReady)
        PanelSwap(target = panel to permission, key = { it.first }) { (shown, shownPermission) ->
            when (shown) {
                PassPanel.PROMPT -> PermissionPrompt(
                    state = shownPermission,
                    rationale = stringResource(R.string.satpass_rationale),
                    onAction = actions.onPermissionAction,
                    containerColor = category.container,
                )
                PassPanel.FAILED -> FailedPanel(actions.onRetry)
                PassPanel.EMPTY -> NoElementsPanel(state.fetch, stringResource(R.string.satpass_status_empty), actions.onUpdate, openElements)
                PassPanel.UNSUPPORTED -> MessagePanel(stringResource(R.string.satpass_unsupported))
                PassPanel.EXPIRED -> NoElementsPanel(state.fetch, stringResource(R.string.satpass_expired), actions.onUpdate, openElements)
                PassPanel.NO_PASS -> MessagePanel(stringResource(R.string.satpass_no_pass))
                PassPanel.PASS -> PassScene(state, zone)
            }
        }
        if (state.choices.size > 1) SatelliteChoice(state, actions.onSelectSatellite)
        when (panel) {
            PassPanel.PASS -> PassDetails(state, zone, actions.onSelectPass, onOpenElements = openElements)
            // 换别的卫星、更新根数都从这一块进去
            PassPanel.UNSUPPORTED, PassPanel.NO_PASS -> ElementsTile(state.elements, openElements)
            else -> Unit
        }
    }
}

// ── 主读数区 ──

/** 画不出过境时：就地写清楚一句原因。 */
@Composable
private fun MessagePanel(text: String) {
    InstrumentPanel(containerColor = Category.POSITION.color.container) {
        Text(text, style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
    }
}

/** 没有根数、或根数太旧算不了：写明为什么没下载成（没下载过时写 [text]），给重试和手动导入。 */
@Composable
private fun NoElementsPanel(fetch: Fetch, text: String, onUpdate: () -> Unit, onOpenElements: () -> Unit) {
    // 点了重试、这一块正在淡出时，照旧写着刚才的原因
    val failure = rememberLastNonNull((fetch as? Fetch.Failed)?.reason)
    InstrumentPanel(containerColor = Category.POSITION.color.container, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text(
            text = failure?.let { stringResource(failureText(it)) } ?: text,
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
        )
        ToolActionRow(
            primary = { PrimaryActionButton(text = stringResource(R.string.satpass_retry), onClick = onUpdate) },
            secondary = { SecondaryActionButton(text = stringResource(R.string.satpass_manual), onClick = onOpenElements) },
        )
    }
}

private fun failureText(reason: DownloadFailure): Int = when (reason) {
    DownloadFailure.UNREACHABLE -> R.string.satpass_download_unreachable
    DownloadFailure.NO_DATA -> R.string.satpass_download_no_data
}

/** 定位没有返回结果：就地说明，给一个重试。 */
@Composable
private fun FailedPanel(onRetry: () -> Unit) {
    InstrumentPanel(containerColor = Category.POSITION.color.container, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text(
            stringResource(R.string.satpass_unavailable),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
        )
        PrimaryActionButton(text = stringResource(R.string.satpass_retry), onClick = onRetry, modifier = Modifier.fillMaxWidth())
    }
}

/**
 * 大字是离升起（过境中是离落下，看得见的那段先结束时是离进入地影）还有多久；下面是地面和选中那次过境的弧，
 * 左端升起、右端落下，两端写着时刻和方向。空间站还没升起时停在弧顶，升起后沿着弧走。
 */
@Composable
private fun PassScene(state: SatPassUiState, zone: ZoneId) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val padding = ToolboxDimens.PanelPadding
    val description = sceneDescription(state, zone)
    // 淡出的时候画最后那一次
    val pass = rememberLastNonNull(state.selectedPass)
    val presence = rememberPresence(state.selectedPass != null)
    // 换一次过境时弧平滑地变高变矮；第一次算出来时直接按它的高度淡入
    val apex = key(pass == null) {
        animateFloatAsState(PassArc.apex(pass?.peakElevationDeg ?: 90.0), motion.layoutChange(), label = "pass-apex")
    }
    // 升起的那一刻从弧顶滑到地平线，之后每秒挪一点
    val progress = key(pass == null) {
        animateFloatAsState(
            pass?.let { PassArc.progress(it.riseMillis, it.setMillis, state.nowMillis) } ?: PassArc.TOP,
            motion.dialTurn(),
            label = "pass-progress",
        )
    }
    val countdown = state.countdownTarget?.let { PassFormat.countdown(state.nowMillis, it) }
    InstrumentPanel(
        containerColor = Category.POSITION.color.container,
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        contentPadding = PaddingValues(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FadingReading(
            value = countdown?.let(PassFormat::digits),
            // 离升起一小时以上时数字占满一行；一小时以内、过境中写明离什么
            unit = countdown?.takeIf { it.hours == 0 || state.phase == PassPhase.IN_PROGRESS }?.let { stringResource(countdownUnit(state)) },
            style = typography.readingHero,
            unitStyle = typography.unitLarge,
            modifier = Modifier.padding(start = padding, top = padding, end = padding),
        )
        Box(Modifier.fillMaxWidth().height(SCENE_HEIGHT)) {
            val arc = remember { Path() }
            val ground = remember { Path() }
            Canvas(Modifier.fillMaxSize()) {
                val horizon = size.height - GROUND_HEIGHT.toPx()
                val left = ARC_INSET.toPx()
                val span = size.width - 2 * left
                val rise = ARC_HEIGHT.toPx() * apex.value
                fun at(f: Float) = Offset(left + span * f, horizon - rise * PassArc.height(f))
                val shown = presence.value
                if (shown > 0f) {
                    arc.rewind()
                    for (i in 0..ARC_STEPS) {
                        val p = at(i / ARC_STEPS.toFloat())
                        if (i == 0) arc.moveTo(p.x, p.y) else arc.lineTo(p.x, p.y)
                    }
                    drawPath(arc, colors.card, shown, Stroke(3.dp.toPx(), cap = StrokeCap.Round))
                    // 先画空间站再画地面：升起、落下时从地平线后面出来、下去
                    val f = progress.value
                    drawSpacecraft(colors, at(f), PassArc.tilt(f, span, rise), CRAFT_SCALE, shown)
                }
                val edge = horizon + 4.dp.toPx()
                ground.rewind()
                ground.moveTo(0f, edge)
                ground.quadraticTo(size.width / 2, horizon - 12.dp.toPx(), size.width, edge)
                ground.lineTo(size.width, size.height)
                ground.lineTo(0f, size.height)
                ground.close()
                drawPath(ground, colors.inkFill)
            }
            if (pass != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(GROUND_HEIGHT)
                        .graphicsLayer { alpha = presence.value }
                        .padding(horizontal = 26.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HorizonEnd(pass.riseMillis, pass.riseAzimuthDeg, zone, Alignment.Start)
                    HorizonEnd(pass.setMillis, pass.setAzimuthDeg, zone, Alignment.End)
                }
            }
        }
    }
}

/** 地面上弧的一端：时刻和方向。 */
@Composable
private fun HorizonEnd(millis: Long, azimuthDeg: Double, zone: ZoneId, alignment: Alignment.Horizontal) {
    val typography = ToolboxTheme.typography
    val color = ToolboxTheme.colors.onInk
    Column(horizontalAlignment = alignment) {
        NumericText(PassFormat.clock(millis, zone), style = typography.readingStat, color = color)
        Text(direction(azimuthDeg), style = typography.cardTitle, color = color, maxLines = 1)
    }
}

private val SCENE_HEIGHT = 206.dp
private val GROUND_HEIGHT = 78.dp

/** 经过头顶时弧顶离地面多高；仰角低的矮一些（[PassArc.apex]）。 */
private val ARC_HEIGHT = 104.dp
private val ARC_INSET = 44.dp
private const val ARC_STEPS = 48
private const val CRAFT_SCALE = 1.25f

private fun countdownUnit(state: SatPassUiState): Int = when {
    state.phase != PassPhase.IN_PROGRESS -> R.string.satpass_until_rise
    state.countingToShadow -> R.string.satpass_until_shadow
    else -> R.string.satpass_until_set
}

/** 「西北 312°」。 */
@Composable
private fun direction(azimuthDeg: Double): String =
    stringResource(R.string.satpass_direction, octant(azimuthDeg), PassFormat.degrees(azimuthDeg))

@Composable
private fun octant(azimuthDeg: Double): String = stringArrayResource(R.array.satpass_octants)[PassFormat.octant(azimuthDeg)]

/** 读屏念主读数区：这次过境几点从哪边升起、最高多高、几点从哪边落下，此刻的状态和倒计时。 */
@Composable
private fun sceneDescription(state: SatPassUiState, zone: ZoneId): String {
    val pass = state.selectedPass ?: return stringResource(R.string.satpass_chip_computing)
    // 状态本身就是倒计时的（「3 分 05 秒后升起」）不重复
    val countdown = state.countdownTarget.takeIf { state.chip !is PassChip.Countdown }?.let { target ->
        val c = PassFormat.countdown(state.nowMillis, target)
        val until = stringResource(countdownUnit(state))
        if (c.hours > 0) {
            stringResource(R.string.satpass_until_in_hours, c.hours, c.minutes, until)
        } else {
            stringResource(R.string.satpass_until_in_minutes, c.minutes, c.seconds, until)
        }
    }
    return stringResource(
        R.string.satpass_scene_description,
        PassFormat.clock(pass.riseMillis, zone),
        octant(pass.riseAzimuthDeg),
        PassFormat.degrees(pass.peakElevationDeg),
        PassFormat.clock(pass.setMillis, zone),
        octant(pass.setAzimuthDeg),
        chipText(state.chip),
    ) + countdown.orEmpty()
}

@Composable
private fun chipText(chip: PassChip): String = when (chip) {
    PassChip.Computing -> stringResource(R.string.satpass_chip_computing)
    PassChip.Unsupported -> stringResource(R.string.satpass_unsupported)
    PassChip.Expired -> stringResource(R.string.satpass_expired)
    PassChip.NoPass -> stringResource(R.string.satpass_no_pass)
    PassChip.InProgress -> stringResource(R.string.satpass_chip_in_progress)
    PassChip.Aligned -> stringResource(R.string.satpass_chip_aligned)
    PassChip.NotVisible -> stringResource(R.string.satpass_chip_not_visible)
    is PassChip.Countdown -> {
        val c = PassFormat.countdown(0L, chip.millis)
        if (c.hours > 0) {
            stringResource(R.string.satpass_chip_in_hours, c.hours, c.minutes)
        } else {
            stringResource(R.string.satpass_chip_in_minutes, c.minutes, c.seconds)
        }
    }
}

// ── 选卫星 ──

/** 手里有几颗卫星时选一颗；一般就是两个空间站，颗数多了横向滑动。 */
@Composable
private fun SatelliteChoice(state: SatPassUiState, onSelect: (Int) -> Unit) {
    val labels = state.choices.map { satelliteName(it.catalogNumber, it.name) }
    if (labels.size <= MAX_SEGMENTS) {
        SegmentedToggle(labels, state.selectedChoice, onSelect)
    } else {
        ScrollingOptionGroup(labels, state.selectedChoice, onSelect)
    }
}

private const val MAX_SEGMENTS = 3

/** 两个空间站写中文名，其余照根数里的名字。 */
@Composable
private fun satelliteName(catalogNumber: Int, name: String?): String = when (catalogNumber) {
    TleParser.ISS -> stringResource(R.string.satpass_name_iss)
    TleParser.CSS -> stringResource(R.string.satpass_name_css)
    else -> name ?: catalogNumber.toString()
}

// ── 读数 ──

/** 主读数区下面的全部内容。还在定位、计算时各块先占着位置。 */
@Composable
private fun PassDetails(state: SatPassUiState, zone: ZoneId, onSelectPass: (Long) -> Unit, onOpenElements: () -> Unit) {
    val pass = state.selectedPass
    // 根数偏旧时时刻会差十分钟以上，提到列表前面
    val stale = state.elements?.age == TleAge.STALE
    // 对准读数插在最前面，展开时连同间距一起长出来
    Column {
        val guide = rememberLastNonNull(state.guide)
        AnimatedVisibility(
            visible = state.guide != null,
            enter = ToolboxTheme.motion.expandEnter(),
            exit = ToolboxTheme.motion.collapseExit(),
        ) {
            if (guide != null) Box(Modifier.padding(bottom = ToolboxDimens.SectionGapCompact)) { AimReadings(guide) }
        }
        ReadingCardRow {
            ReadingTile(
                label = stringResource(R.string.satpass_visibility),
                value = null,
                unit = null,
                sentence = pass?.let { stringResource(kindLabel(it.kind)) },
            )
            ReadingTile(
                label = stringResource(R.string.satpass_peak),
                value = pass?.let { PassFormat.degrees(it.peakElevationDeg) },
                unit = pass?.let { octant(it.peakAzimuthDeg) },
            )
        }
    }
    if (stale) ElementsTile(state.elements, onOpenElements)
    PassList(state, zone, onSelectPass)
    Column {
        ReadingCardRow {
            ReadingTile(
                label = stringResource(R.string.satpass_peak_time),
                value = pass?.let { PassFormat.clock(it.peakMillis, zone) },
                unit = null,
            )
            ReadingTile(
                label = stringResource(R.string.satpass_duration),
                value = pass?.let { PassFormat.durationMinutes(it.durationMillis).toString() },
                unit = stringResource(R.string.satpass_unit_minutes),
            )
        }
        val shadow = state.endEvent?.takeIf { it.intoShadow }
        val lastShadow = rememberLastNonNull(shadow)
        ExpandingBelow(visible = shadow != null, gap = ToolboxDimens.SectionGapCompact) {
            if (lastShadow != null) {
                ReadingTile(stringResource(R.string.satpass_shadow), PassFormat.clock(lastShadow.millis, zone), direction(lastShadow.azimuthDeg))
            }
        }
        val range = state.live?.rangeKm
        val lastRange = rememberLastNonNull(range)
        ExpandingBelow(visible = range != null, gap = ToolboxDimens.SectionGapCompact) {
            if (lastRange != null) {
                ReadingTile(stringResource(R.string.satpass_range), PassFormat.kilometers(lastRange), stringResource(R.string.satpass_unit_km))
            }
        }
    }
    if (!stale) ElementsTile(state.elements, onOpenElements)
}

/** 轨道数据有多旧，点一下打开轨道数据卡。 */
@Composable
private fun ElementsTile(info: ElementsInfo?, onClick: () -> Unit) {
    ReadingTile(
        label = stringResource(R.string.satpass_elements),
        value = info?.takeIf { it.ageDays > 0 }?.ageDays?.toString(),
        unit = stringResource(if (info?.age == TleAge.STALE) R.string.satpass_unit_days_stale else R.string.satpass_unit_days),
        sentence = when {
            info == null || info.ageDays > 0 -> null
            info.ageDays == 0 -> stringResource(R.string.satpass_today)
            else -> stringResource(R.string.satpass_age_future)
        },
        onClick = onClick,
    )
}

/**
 * 对准读数，离升起不到 10 分钟起到落下才有：手机平举、顶边对着它，还要怎么转。
 * 有姿态传感器时是「转向」「俯仰」（对上了写「对准」，偏出 8° 才换回度数；手机接近竖直时写「放平手机」），没有时是目标的方位和仰角，自己对着找。
 */
@Composable
private fun AimReadings(guide: GuideUi) {
    val target = guide.target
    ReadingCardRow {
        if (guide.hasSensors) {
            val aim = guide.aim
            // 带回差：手一抖就在「对准」和度数之间来回换，会不停地淡出淡入
            val held = remember { booleanArrayOf(false) }
            held[0] = aim != null && (aim.aligned || (held[0] && !aim.farOff))
            val aligned = held[0]
            val onTarget = stringResource(R.string.satpass_on_target)
            val turn = aim?.let { PassFormat.wholeDegrees(it.turnDeg) }
            val raise = aim?.let { PassFormat.wholeDegrees(it.raiseDeg) }
            ReadingTile(
                label = stringResource(if (guide.needsCalibration) R.string.satpass_turn_uncalibrated else R.string.satpass_turn),
                value = turn?.let { PassFormat.degrees(it.toDouble()) },
                unit = if (turn == 0) null else stringResource(if ((aim?.turnDeg ?: 0.0) > 0) R.string.satpass_turn_right else R.string.satpass_turn_left),
                sentence = when {
                    guide.nearVertical -> stringResource(R.string.satpass_flatten)
                    aligned -> onTarget
                    else -> null
                },
            )
            ReadingTile(
                label = stringResource(R.string.satpass_raise),
                value = raise?.let { PassFormat.degrees(it.toDouble()) },
                unit = if (raise == 0) null else stringResource(if ((aim?.raiseDeg ?: 0.0) > 0) R.string.satpass_raise_up else R.string.satpass_raise_down),
                sentence = if (aligned) onTarget else null,
            )
        } else {
            ReadingTile(stringResource(R.string.satpass_azimuth), PassFormat.degrees(target.azimuthDeg), octant(target.azimuthDeg))
            ReadingTile(stringResource(R.string.satpass_elevation), PassFormat.degrees(target.elevationDeg), null)
        }
    }
}

// ── 过境列表 ──

/** 接下来三天的过境，点一行画到上面。先列最近几次，其余的点最后一行展开。还没算出来时留着一样高的空白。 */
@Composable
private fun PassList(state: SatPassUiState, zone: ZoneId, onSelect: (Long) -> Unit) {
    val motion = ToolboxTheme.motion
    val typography = ToolboxTheme.typography
    val description = stringResource(R.string.satpass_list_description)
    var expanded by rememberSaveable { mutableStateOf(false) }
    // 页面每秒刷新：日期、切好的列表都留着同一个，各行才不用跟着重算
    val epochDay = Instant.ofEpochMilli(state.nowMillis).atZone(zone).toLocalDate().toEpochDay()
    val today = remember(epochDay) { LocalDate.ofEpochDay(epochDay) }
    // 换卫星重新算的那一下，原来的列表淡出、新的淡入，下面的拼块不跳
    val presence = rememberPresence(state.passes.isNotEmpty())
    val passes = rememberLastNonNull(state.passes.takeIf { it.isNotEmpty() })
    if (passes == null) {
        Spacer(Modifier.whiteTile().height(ToolboxDimens.MinTouchTarget * (SHORT_LIST + 1) + LIST_PADDING * 2))
        return
    }
    val first = remember(passes) { passes.take(SHORT_LIST) }
    val more = remember(passes) { passes.drop(SHORT_LIST) }
    Column(
        Modifier
            .whiteTile()
            .semantics { contentDescription = description }
            .graphicsLayer { alpha = presence.value }
            .padding(LIST_PADDING),
    ) {
        PassRows(first, state.selectedPass, today, zone, onSelect)
        AnimatedVisibility(visible = expanded, enter = motion.expandEnter(), exit = motion.collapseExit()) {
            Column { PassRows(more, state.selectedPass, today, zone, onSelect) }
        }
        if (more.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = ToolboxDimens.MinTouchTarget)
                    .pressable { expanded = !expanded }
                    .padding(horizontal = ROW_INSET),
                contentAlignment = Alignment.CenterStart,
            ) {
                FadingText(
                    text = if (expanded) stringResource(R.string.satpass_list_less) else stringResource(R.string.satpass_list_more, more.size),
                    style = typography.cardTitle,
                    color = ToolboxTheme.colors.inkSecondary,
                )
            }
        }
    }
}

@Composable
private fun PassRows(passes: List<SatPass>, selected: SatPass?, today: LocalDate, zone: ZoneId, onSelect: (Long) -> Unit) {
    for (pass in passes) {
        key(pass.riseMillis) {
            PassRow(pass, selected = pass.riseMillis == selected?.riseMillis, today, zone) { onSelect(pass.riseMillis) }
        }
    }
}

@Composable
private fun PassRow(pass: SatPass, selected: Boolean, today: LocalDate, zone: ZoneId, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val category = Category.POSITION.color
    val day = dayText(pass.riseMillis, today, zone)
    val time = PassFormat.clock(pass.riseMillis, zone)
    val kind = stringResource(kindLabel(pass.kind))
    val description = stringResource(
        R.string.satpass_row_description,
        day,
        time,
        PassFormat.degrees(pass.peakElevationDeg),
        PassFormat.durationMinutes(pass.durationMillis),
        kind,
    )
    // 画在上面的那一次，这一行铺分类色
    val background = animateColorAsState(
        if (selected) category.container else category.container.copy(alpha = 0f),
        ToolboxTheme.motion.controlColor(),
        label = "pass-row",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .pressable(onClickLabel = stringResource(R.string.satpass_row_action), onClick = onClick)
            .clip(ToolboxTheme.shapes.row)
            .drawBehind { drawRect(background.value) }
            .semantics {
                contentDescription = description
                this.selected = selected
            }
            .padding(horizontal = ROW_INSET),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(day, style = typography.cardTitle, color = colors.ink, modifier = Modifier.widthIn(min = 44.dp).clearAndSetSemantics {})
        NumericText(time, style = typography.readingRow, color = colors.ink, modifier = Modifier.weight(1f).clearAndSetSemantics {})
        Text(
            kind,
            style = typography.cardTitle,
            color = if (selected) category.onContainerSecondary else colors.inkSecondary,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

/** 先列几次。 */
private const val SHORT_LIST = 5

private val LIST_PADDING = 8.dp

/** 行里的字离这一行两边多远；加上 [LIST_PADDING]，和拼块里的字对齐。 */
private val ROW_INSET = 10.dp

/** 「今天」「明天」「后天」，再往后写日期。 */
@Composable
private fun dayText(millis: Long, today: LocalDate, zone: ZoneId): String {
    val date = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    return when (ChronoUnit.DAYS.between(today, date)) {
        0L -> stringResource(R.string.satpass_today)
        1L -> stringResource(R.string.satpass_tomorrow)
        2L -> stringResource(R.string.satpass_day_after)
        else -> stringResource(R.string.satpass_date, date.monthValue, date.dayOfMonth)
    }
}

private fun kindLabel(kind: PassKind): Int = when (kind) {
    PassKind.VISIBLE -> R.string.satpass_kind_visible
    PassKind.DAYLIGHT -> R.string.satpass_kind_daylight
    PassKind.SHADOW -> R.string.satpass_kind_shadow
    PassKind.LOW -> R.string.satpass_kind_low
}

// ── 轨道数据卡 ──

/** 点「轨道数据」打开的卡：手里是哪一颗、多旧，更新、粘贴、导入、复制网址，和它们的结果。 */
@Composable
private fun ElementsSheet(visible: Boolean, onDismiss: () -> Unit, state: SatPassUiState, actions: SatPassActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val accent = Category.POSITION.color.container
    val info = state.elements
    ToolSheet(
        visible = visible,
        onDismiss = onDismiss,
        accentColor = accent,
        title = stringResource(R.string.satpass_elements),
        closeContentDescription = stringResource(R.string.satpass_close_elements),
    ) {
        if (info == null) {
            Text(stringResource(R.string.satpass_status_empty), style = typography.bodyStrong, color = colors.onInkSecondary)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(satelliteName(info.catalogNumber, info.name), style = typography.bodyStrong, color = colors.onInk)
                Text(
                    text = stringResource(
                        R.string.satpass_elements_facts,
                        ageText(info),
                        PassFormat.minutes(info.periodMinutes),
                        PassFormat.inclination(info.inclinationDeg),
                    ),
                    style = typography.body,
                    color = colors.onInkSecondary,
                )
            }
        }
        Column {
            val running = state.fetch == Fetch.Running
            SheetButton(
                text = stringResource(
                    when {
                        running -> R.string.satpass_updating
                        state.upToDate -> R.string.satpass_up_to_date
                        else -> R.string.satpass_update
                    },
                ),
                onClick = actions.onUpdate,
                accentColor = accent,
                primary = true,
                enabled = !running && !state.upToDate,
                modifier = Modifier.fillMaxWidth(),
            )
            // 这次操作的结果；没有时写上次自动下载为什么没成
            val current = state.notice ?: (state.fetch as? Fetch.Failed)?.let { ImportNotice.DownloadFailed(it.reason) }
            val notice = rememberLastNonNull(current)
            ExpandingBelow(visible = current != null, gap = 10.dp) {
                if (notice != null) {
                    Text(
                        text = noticeText(notice),
                        style = typography.body,
                        color = colors.onInk,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val half = Modifier.weight(1f).fillMaxHeight()
                SheetButton(stringResource(R.string.satpass_paste), actions.onPaste, accent, primary = false, modifier = half)
                SheetButton(stringResource(R.string.satpass_import), actions.onImport, accent, primary = false, modifier = half)
            }
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val half = Modifier.weight(1f).fillMaxHeight()
                SheetButton(stringResource(R.string.satpass_copy_url), actions.onCopyUrl, accent, primary = false, modifier = half)
                SheetButton(
                    text = stringResource(R.string.satpass_keep_stations),
                    onClick = actions.onKeepStations,
                    accentColor = accent,
                    primary = false,
                    enabled = state.hasExtras,
                    modifier = half,
                )
            }
        }
    }
}

@Composable
private fun ageText(info: ElementsInfo): String {
    if (info.ageDays < 0) return stringResource(R.string.satpass_age_future)
    if (info.ageDays == 0) return stringResource(R.string.satpass_today)
    return stringResource(
        when (info.age) {
            TleAge.STALE -> R.string.satpass_age_stale
            TleAge.EXPIRED -> R.string.satpass_age_expired
            else -> R.string.satpass_age_value
        },
        info.ageDays,
    )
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
    is ImportNotice.DownloadFailed -> stringResource(failureText(notice.reason))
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
private const val PREVIEW_DAY = 86_400_000L

private val granted = PermissionUiState(AppPermission.LOCATION_APPROXIMATE, PermissionStatus.Granted)

/** @param pick 从预报里挑哪一次画在上面；默认最近的一次。 */
private fun previewState(
    nowMillis: Long,
    attitude: Attitude? = null,
    notice: ImportNotice? = null,
    place: PlaceState = PlaceState.Located(PREVIEW_LAT, PREVIEW_LON),
    hasSensors: Boolean = true,
    satellites: Int = 1,
    pick: (List<SatPass>) -> SatPass? = { null },
): SatPassUiState {
    val iss = TleParser.parse(PREVIEW_TLE).elements.first()
    val all = listOf(iss, iss.copy(catalogNumber = TleParser.CSS, name = "CSS (TIANHE)")).take(satellites)
    val elements = ElementSet(loaded = true, all = all, selected = TleParser.ISS)
    val forecast = if (place is PlaceState.Located) SatPassModel.forecast(iss, PREVIEW_LAT, PREVIEW_LON, nowMillis) else Forecast.None
    val selected = (forecast as? Forecast.Ready)?.let { pick(it.passes) }?.riseMillis
    val shown = notice?.let { ShownNotice(it, seq = 1L) }
    return SatPassModel.build(place, elements, forecast, selected, shown, nowMillis, attitude, null, -7.0, hasSensors)
}

@Composable
private fun SatPassPreviewFrame(state: SatPassUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        SatPassScreen(state, permission, SatPassActions())
    }
}

@Composable
private fun ElementsSheetPreviewFrame(state: SatPassUiState) {
    ToolboxTheme(reducedMotion = true) {
        Box(Modifier.fillMaxSize()) { ElementsSheet(visible = true, onDismiss = {}, state = state, actions = SatPassActions()) }
    }
}

@Preview(name = "还没有根数", widthDp = 390, heightDp = 844)
@Composable
private fun SatPassEmptyPreview() = SatPassPreviewFrame(SatPassUiState(loaded = true, place = PlaceState.Located(PREVIEW_LAT, PREVIEW_LON)))

@Preview(name = "连不上数据网站", widthDp = 390, heightDp = 844)
@Composable
private fun SatPassOfflinePreview() = SatPassPreviewFrame(
    SatPassUiState(
        loaded = true,
        place = PlaceState.Located(PREVIEW_LAT, PREVIEW_LON),
        fetch = Fetch.Failed(DownloadFailure.UNREACHABLE),
    ),
)

@Preview(name = "第一次打开 · 正在下载", widthDp = 390, heightDp = 1000)
@Composable
private fun SatPassDownloadingPreview() = SatPassPreviewFrame(
    SatPassUiState(loaded = true, place = PlaceState.Located(PREVIEW_LAT, PREVIEW_LON), fetch = Fetch.Running),
)

@Preview(name = "未授权", widthDp = 390, heightDp = 844)
@Composable
private fun SatPassNoPermissionPreview() = SatPassPreviewFrame(
    SatPassUiState(loaded = true),
    PermissionUiState(AppPermission.LOCATION_APPROXIMATE, PermissionStatus.NotRequested),
)

@Preview(name = "正在定位", widthDp = 390, heightDp = 1000)
@Composable
private fun SatPassLocatingPreview() = SatPassPreviewFrame(previewState(PREVIEW_RISE - 3_600_000L, place = PlaceState.Locating))

@Preview(name = "没有拿到位置", widthDp = 390, heightDp = 844)
@Composable
private fun SatPassUnavailablePreview() = SatPassPreviewFrame(previewState(PREVIEW_RISE - 3_600_000L, place = PlaceState.Unavailable))

@Preview(name = "有可见过境", widthDp = 390, heightDp = 1300)
@Composable
private fun SatPassVisiblePreview() = SatPassPreviewFrame(previewState(PREVIEW_RISE - 3_624_000L))

@Preview(name = "两个空间站 · 选了最低的一次", widthDp = 390, heightDp = 1300)
@Composable
private fun SatPassLowPreview() = SatPassPreviewFrame(
    previewState(PREVIEW_RISE - 3_600_000L, satellites = 2) { passes -> passes.minByOrNull { it.peakElevationDeg } },
)

@Preview(name = "快要升起 · 没有姿态传感器", widthDp = 390, heightDp = 1300)
@Composable
private fun SatPassSoonPreview() = SatPassPreviewFrame(previewState(PREVIEW_RISE - 240_000L, hasSensors = false))

@Preview(name = "过境进行中 · 带对准读数", widthDp = 390, heightDp = 1400)
@Composable
private fun SatPassLivePreview() =
    SatPassPreviewFrame(previewState(PREVIEW_RISE + 150_000L, attitude = Attitude(pitch = 30f, roll = 0f, heading = 250f)))

@Preview(name = "根数偏旧", widthDp = 390, heightDp = 1300)
@Composable
private fun SatPassStalePreview() = SatPassPreviewFrame(previewState(PREVIEW_RISE + 20 * PREVIEW_DAY))

@Preview(name = "根数过期", widthDp = 390, heightDp = 844)
@Composable
private fun SatPassExpiredPreview() = SatPassPreviewFrame(previewState(PREVIEW_RISE + 100 * PREVIEW_DAY))

@Preview(name = "三天内没有过境", widthDp = 390, heightDp = 844)
@Composable
private fun SatPassNonePreview() = SatPassPreviewFrame(
    previewState(PREVIEW_RISE - 3_600_000L).copy(passes = emptyList(), selectedPass = null, phase = null, chip = PassChip.NoPass),
)

@Preview(name = "轨道数据卡", widthDp = 390, heightDp = 844)
@Composable
private fun SatPassSheetPreview() = ElementsSheetPreviewFrame(previewState(PREVIEW_RISE + 20 * PREVIEW_DAY))

@Preview(name = "轨道数据卡 · 刚更新过", widthDp = 390, heightDp = 844)
@Composable
private fun SatPassFreshSheetPreview() = ElementsSheetPreviewFrame(previewState(PREVIEW_RISE - 3_600_000L).copy(upToDate = true))

@Preview(name = "轨道数据卡 · 解析出错", widthDp = 390, heightDp = 844)
@Composable
private fun SatPassParseErrorPreview() = ElementsSheetPreviewFrame(
    SatPassUiState(loaded = true, shownNotice = ShownNotice(ImportNotice.Failed(TleProblem.BadChecksum(3)), seq = 1L)),
)

@Preview(name = "有可见过境 · 360 dp 大字", widthDp = 360, heightDp = 1500, fontScale = 1.3f)
@Composable
private fun SatPassLargeFontPreview() = SatPassPreviewFrame(previewState(PREVIEW_RISE - 600_000L))
