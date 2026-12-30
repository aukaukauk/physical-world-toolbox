package dev.toolbox.feature.noiserng

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.camera.AnalysisSize
import dev.toolbox.core.camera.CameraConfig
import dev.toolbox.core.camera.CameraLens
import dev.toolbox.core.camera.CameraPace
import dev.toolbox.core.camera.CameraStatus
import dev.toolbox.core.camera.rememberCameraSession
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InlineNumberEntry
import dev.toolbox.ui.components.NumberEntry
import dev.toolbox.ui.components.NumberPadBar
import dev.toolbox.ui.components.NumberPadState
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PadPrimary
import dev.toolbox.ui.components.PadSecondary
import dev.toolbox.ui.components.SettingGroup
import dev.toolbox.ui.components.SettingGroupLabel
import dev.toolbox.ui.components.SwitchRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ValueRow
import dev.toolbox.ui.components.entrySemantics
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberEntryReveal
import dev.toolbox.ui.components.rememberNumberPadState
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled
import kotlin.random.Random
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/** 随机数入口。签名固定，导航图直接调用。 */
@Composable
fun NoiseRngRoute(nav: AppNavigator) {
    val resources = LocalContext.current.applicationContext.resources
    val vm = appViewModel { c ->
        val sensors = c.sources
        val extras = buildMap<NoiseSource, Flow<IntArray>> {
            for (s in listOf(NoiseSource.BAROMETER, NoiseSource.LIGHT, NoiseSource.PROXIMITY)) {
                sensors.sensor(s.dataSource!!)?.let { source ->
                    put(s, source.readings.map { r -> IntArray(r.values.size) { r.values[it].toRawBits() } })
                }
            }
            sensors.battery?.let { put(NoiseSource.BATTERY, it.readings.map { r -> intArrayOf(r.hashCode()) }) }
            sensors.wifi?.let { put(NoiseSource.WIFI, it.readings.map { r -> intArrayOf(r.hashCode()) }) }
            sensors.cellular?.let { put(NoiseSource.CELLULAR, it.readings.map { r -> intArrayOf(r.hashCode()) }) }
        }
        NoiseRngViewModel(
            hasCamera = c.hardware.has(Hardware.BACK_CAMERA),
            mic = sensors.microphone?.let { m -> MicInput(m.readings, m.status, m::retry) },
            sensors = NoiseSource.counted.mapNotNull { s ->
                if (s == NoiseSource.CAMERA || s == NoiseSource.MIC) return@mapNotNull null
                sensors.sensor(s.dataSource!!)?.let { s to SensorInput(it.readings(NoiseParams.SAMPLE_PERIOD_MICROS), it.info.resolution) }
            }.toMap(),
            extras = extras,
            seed = { resources.openRawResource(R.raw.noiserng_seed).use { it.readBytes() } },
            options = c.options.of(ToolId.NOISE_RNG),
        )
    }
    val state by vm.state.collectAsStateWhenSettled()

    val cameraGate = rememberPermissionGate(AppPermission.CAMERA)
    val micGate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(cameraGate.state.isReady) { vm.setCameraPermitted(cameraGate.state.isReady) }
    LaunchedEffect(micGate.state.isReady) { vm.setMicPermitted(micGate.state.isReady) }
    val session = rememberCameraSession(
        // 只要亮度，不要取景；帧率固定，暗处也不降
        config = CameraConfig(lens = CameraLens.BACK, preview = false, analysis = AnalysisSize.VGA, pace = CameraPace.STEADY),
        enabled = state.camera.on,
        analyzer = vm.analyzer,
    )
    val cameraStatus by session.status.collectAsStateWithLifecycle()
    LaunchedEffect(cameraStatus) { vm.setCameraFailed(cameraStatus is CameraStatus.Failed) }
    // 相机的那几块攒满了就让它歇着：不出帧，也不关掉，按「生成」时马上接着来。会话自己在页面展开完、离开时也会设这一项，
    // 所以跟着同样的两个状态再设一遍，排在它后面
    val settled = rememberPageSettled()
    val leaving = rememberPageLeaving()
    LaunchedEffect(session, vm, settled, leaving) {
        combine(vm.cameraWanted, session.status, snapshotFlow { settled.value to leaving.value }) { wanted, status, (_, away) ->
            // 没开着时不拦它打开：退到后台马上又回来，先开好再歇着，不留到按「生成」的时候
            away || (!wanted && status is CameraStatus.Open)
        }
            .collect { session.setQuiet(it) }
    }

    // 本页读运动传感器和麦克风：马达一振就进了要取噪声的读数，而且和按键同步、可以预测。整页不出触感
    QuietHaptics(active = true, reason = "noiserng")

    val context = LocalContext.current
    val clipLabel = stringResource(R.string.noiserng_clip_label)
    NoiseRngScreen(
        state = state,
        traces = vm.traces,
        actions = NoiseRngActions(
            onBack = nav::back,
            onGenerate = vm::generate,
            onCopy = { result ->
                NoiseRngReducer.copyText(result)?.let { text ->
                    val clip = ClipData.newPlainText(clipLabel, text)
                    // 密码、密钥标成敏感，系统的剪贴板预览就不显示内容（这个标记 Android 13 才有）
                    if (result.mode.secret && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
                    }
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                    vm.onCopied()
                }
            },
            onMode = vm::setMode,
            onMin = vm::setMin,
            onMax = vm::setMax,
            onCount = vm::setCount,
            onLength = vm::setPasswordLength,
            onCharset = vm::setCharset,
            onHexSize = vm::setHexSize,
            onCamera = { on ->
                vm.setCamera(on)
                if (on && !cameraGate.state.isReady) cameraGate.performNextAction()
                // 上次没打开的，重新拨一下开关就再试一次
                if (on && cameraStatus is CameraStatus.Failed) session.retry()
            },
            onMic = { on ->
                vm.setMic(on)
                if (on && !micGate.state.isReady) micGate.performNextAction()
            },
            onTouch = vm::onTouch,
        ),
    )
}

/** 页面上的全部操作。默认什么也不做（预览用）。 */
class NoiseRngActions(
    val onBack: () -> Unit = {},
    val onGenerate: () -> Unit = {},
    val onCopy: (DrawResult) -> Unit = {},
    val onMode: (Int) -> Unit = {},
    val onMin: (Int) -> Unit = {},
    val onMax: (Int) -> Unit = {},
    val onCount: (Int) -> Unit = {},
    val onLength: (Int) -> Unit = {},
    val onCharset: (Int) -> Unit = {},
    val onHexSize: (Int) -> Unit = {},
    val onCamera: (Boolean) -> Unit = {},
    val onMic: (Boolean) -> Unit = {},
    val onTouch: (Float, Float) -> Unit = { _, _ -> },
)

/**
 * 随机数页面（无状态）。相机、麦克风没有权限也能用，所以没有权限提示页：点来源或下面的开关再要。
 *
 * @param player 计算过程放到哪儿了；预览给一个停在中途的。
 */
@Composable
fun NoiseRngScreen(
    state: NoiseRngUiState,
    traces: StateFlow<NoiseTraces>,
    actions: NoiseRngActions,
    modifier: Modifier = Modifier,
    player: FusionPlayer = rememberFusionPlayer(),
    pad: NumberPadState = rememberNumberPadState(),
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val skip = rememberPlayback(state, player)
    val working = state.pending || player.step != null
    ToolScaffold(
        title = stringResource(R.string.tool_noise_rng),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.noiserng_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            val result = state.result
            NumberPadBar(
                state = pad,
                primary = PadPrimary(
                    text = stringResource(if (working) R.string.noiserng_skip else R.string.noiserng_generate),
                    onClick = {
                        when {
                            state.pending -> skip.requested = true
                            working -> player.launchIn(scope) { rest(state.result) }
                            else -> actions.onGenerate()
                        }
                    },
                    // 采集省不掉，按过「跳过」就等它采完直接出结果
                    enabled = !(state.pending && skip.requested),
                    textKey = working,
                ),
                secondary = if (state.settings.mode == NoiseMode.COIN) {
                    null
                } else {
                    PadSecondary(
                        text = stringResource(if (state.copied) R.string.noiserng_copied else R.string.noiserng_copy),
                        onClick = { result?.let(actions.onCopy) },
                        enabled = result != null && !working,
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = Category.OTHER.color.container,
                title = stringResource(R.string.tool_noise_rng),
                what = stringResource(R.string.noiserng_info_what),
                principle = stringResource(R.string.noiserng_info_principle),
                usage = stringResource(R.string.noiserng_info_usage),
            )
        },
    ) {
        FusionPanel(
            state = state,
            player = player,
            traces = traces,
            actions = FusionPanelActions(
                onTouch = actions.onTouch,
                onEnable = { if (it == NoiseSource.CAMERA) actions.onCamera(true) else actions.onMic(true) },
                onCopy = actions.onCopy,
            ),
        )
        OptionGroup(
            labels = stringArrayResource(R.array.noiserng_modes).toList(),
            selectedIndex = state.settings.mode.ordinal,
            onSelect = {
                pad.close()
                actions.onMode(it)
            },
        )
        Settings(state.settings, pad, actions)
        Sources(state, actions)
        if (state.result?.systemOnly == true && !working) {
            Text(
                stringResource(R.string.noiserng_system_only),
                style = ToolboxTheme.typography.note,
                color = ToolboxTheme.colors.inkSecondary,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        // 动画还没放完时，新结果先不出现在这里
        val hidden = if (!state.pending && working) state.drawCount else 0
        History(state.history.filter { it.number != hidden }.take(HISTORY_ROWS))
        Text(
            stringResource(R.string.noiserng_privacy),
            style = ToolboxTheme.typography.note,
            color = ToolboxTheme.colors.inkSecondary,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun rememberFusionPlayer(): FusionPlayer {
    val motion = ToolboxTheme.motion
    return remember(motion) { FusionPlayer(motion) }
}

/** 采集中按过「跳过」。 */
private class SkipRequest {
    var requested by mutableStateOf(false)
}

/** 跟着抽取的状态放动画：开始采集、出了新结果、换了用法。页面刚打开时已有的结果直接显示，不再放一遍。 */
@Composable
private fun rememberPlayback(state: NoiseRngUiState, player: FusionPlayer): SkipRequest {
    val scope = rememberCoroutineScope()
    val skip = remember { SkipRequest() }
    var seen by remember(player) {
        player.start(state.result)
        mutableIntStateOf(state.drawCount)
    }
    val mode = state.settings.mode
    var shownMode by remember { mutableStateOf(mode) }
    LaunchedEffect(state.pending, state.drawCount, mode) {
        val fresh = state.drawCount != seen
        val switched = mode != shownMode
        seen = state.drawCount
        shownMode = mode
        val result = state.result
        when {
            state.pending -> if (player.step != FusionStep.GATHER) player.launchIn(scope) { gather() }
            // 采集时换了用法，结果是别的用法的：只进历史
            fresh && !skip.requested && result?.number == state.drawCount -> player.launchIn(scope) { play(result) }
            fresh || switched -> player.launchIn(scope) { rest(result) }
        }
        if (!state.pending) skip.requested = false
    }
    return skip
}


/** 当前用法的参数；硬币没有。 */
@Composable
private fun Settings(settings: NoiseSettings, pad: NumberPadState, actions: NoiseRngActions) {
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = settings.mode,
        modifier = Modifier.fillMaxWidth(),
        transitionSpec = { motion.contentSwap() },
        label = "noiserng-settings",
    ) { mode ->
        when (mode) {
            NoiseMode.INTEGER -> SettingsCard {
                val limit = NoiseParams.INT_LIMIT
                NumberCell(stringResource(R.string.noiserng_min), settings.min, -limit..limit, pad, actions.onMin, Modifier.weight(1f))
                CellDivider()
                NumberCell(stringResource(R.string.noiserng_max), settings.max, -limit..limit, pad, actions.onMax, Modifier.weight(1f))
                CellDivider()
                val most = DrawRequest.Integer.maxCount(settings.min, settings.max)
                NumberCell(stringResource(R.string.noiserng_count), settings.effectiveCount, 1..most, pad, actions.onCount, Modifier.weight(1f))
            }
            NoiseMode.PASSWORD -> PasswordSettings(settings, pad, actions)
            NoiseMode.HEX -> OptionGroup(
                labels = stringArrayResource(R.array.noiserng_hex_sizes).toList(),
                selectedIndex = settings.hexSize,
                onSelect = actions.onHexSize,
            )
            NoiseMode.COIN -> Box(Modifier.fillMaxWidth())
        }
    }
}

/** 长度和字符种类。字大了一行放不下三个字的选项，种类另起一行。 */
@Composable
private fun PasswordSettings(settings: NoiseSettings, pad: NumberPadState, actions: NoiseRngActions) {
    val length = @Composable { modifier: Modifier ->
        NumberCell(
            stringResource(R.string.noiserng_length), settings.passwordLength,
            NoiseParams.PASSWORD_MIN..NoiseParams.PASSWORD_MAX, pad, actions.onLength, modifier,
        )
    }
    val charset = @Composable { modifier: Modifier ->
        OptionGroup(
            labels = stringArrayResource(R.array.noiserng_charsets).toList(),
            selectedIndex = settings.charset.ordinal,
            onSelect = actions.onCharset,
            modifier = modifier,
        )
    }
    if (LocalDensity.current.fontScale >= LARGE_FONT_SCALE) {
        Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
            SettingsCard { length(Modifier.weight(1f)) }
            charset(Modifier)
        }
    } else {
        SettingsCard {
            length(Modifier.width(LengthWidth))
            charset(Modifier.weight(1f).padding(end = 12.dp))
        }
    }
}

@Composable
private fun SettingsCard(content: @Composable RowScope.() -> Unit) = Row(
    Modifier
        .fillMaxWidth()
        .height(CardHeight)
        .clip(ToolboxTheme.shapes.card)
        .background(ToolboxTheme.colors.card),
    verticalAlignment = Alignment.CenterVertically,
    content = content,
)

@Composable
private fun CellDivider() = Box(Modifier.width(1.dp).height(48.dp).background(ToolboxTheme.colors.track))

/** 一格数字，点一下用底部的数字键盘改。 */
@Composable
private fun NumberCell(label: String, value: Int, range: IntRange, pad: NumberPadState, onValue: (Int) -> Unit, modifier: Modifier) {
    val entry = pad.entryFor(label)
    val shown = NoiseFormat.signed(value.toLong())
    val reveal = rememberEntryReveal(entry != null)
    val open = {
        val digits = maxOf(range.first.toString().removePrefix("-").length, range.last.toString().removePrefix("-").length)
        pad.open(label, NumberEntry.of(shown, range.first.toDouble(), range.last.toDouble(), maxLength = digits)) { typed ->
            typed.value?.let { onValue(it.toInt().coerceIn(range)) }
        }
    }
    Column(
        modifier
            .fillMaxHeight()
            .bringIntoViewRequester(reveal)
            .then(
                if (entry != null) {
                    Modifier.entrySemantics(entry, null, label)
                } else {
                    Modifier.pressable(onClickLabel = stringResource(R.string.ui_number_edit), onClick = open)
                        .semantics(mergeDescendants = true) { contentDescription = "$label $shown" }
                },
            )
            .padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(label, style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary, maxLines = 1)
        if (entry != null) {
            InlineNumberEntry(entry, null, ToolboxTheme.typography.readingStat, ToolboxTheme.colors.ink)
        } else {
            NumericText(shown, style = ToolboxTheme.typography.readingStat, color = ToolboxTheme.colors.ink, keepLineHeight = true)
        }
    }
}

@Composable
private fun Sources(state: NoiseRngUiState, actions: NoiseRngActions) {
    SettingGroupLabel(stringResource(R.string.noiserng_sources))
    SettingGroup {
        SourceSwitch(stringResource(R.string.noiserng_camera), state.camera, actions.onCamera)
        SourceSwitch(stringResource(R.string.noiserng_mic), state.mic, actions.onMic)
        ValueRow(stringResource(R.string.noiserng_others), stringResource(R.string.noiserng_auto))
    }
}

@Composable
private fun SourceSwitch(name: String, switch: SwitchControl, onChange: (Boolean) -> Unit) {
    if (switch.present) {
        SwitchRow(name, switch.on, onChange, note = if (switch.on && switch.failed) stringResource(R.string.noiserng_source_failed) else null)
    } else {
        ValueRow(name, stringResource(R.string.noiserng_source_absent))
    }
}

@Composable
private fun History(rows: List<DrawResult>) {
    if (rows.isEmpty()) return
    val modes = stringArrayResource(R.array.noiserng_modes)
    val heads = stringResource(R.string.noiserng_heads)
    val tails = stringResource(R.string.noiserng_tails)
    SettingGroupLabel(stringResource(R.string.noiserng_history))
    SettingGroup {
        rows.forEach { r ->
            val request = r.request
            val text = when (request) {
                is DrawRequest.Password -> NoiseFormat.passwordShort(NoiseFormat.password(request.charset, r.values))
                is DrawRequest.Hex -> NoiseFormat.hexShort(r.values)
                else -> resultText(request, r.values, heads, tails)
            }
            if (request is DrawRequest.Integer) {
                ValueRow(text, NoiseFormat.range(request.min, request.max), numeric = true)
            } else {
                ValueRow(text, modes[request.mode.ordinal])
            }
        }
    }
}

private const val HISTORY_ROWS = 5
private val CardHeight = 72.dp
private val LengthWidth = 84.dp
private const val LARGE_FONT_SCALE = 1.2f

// ── 预览 ──

private object PreviewData {
    private val random = Random(20261228)
    private fun bits256() = Bits256.of(random.nextBytes(Bits256.BYTES))

    val traces = MutableStateFlow(NoiseTraces(NoiseSource.entries.map { BooleanArray(NoiseParams.TRACE) { random.nextBoolean() } }))

    /** 假的过程：每一步都是随机的格子，只有取余是真算的。 */
    fun trace() = FusionTrace(listOf(Bits256.ZERO) + List(NoiseSource.entries.size) { bits256() }, bits256())

    fun result(number: Int, request: DrawRequest, trusted: Set<NoiseSource> = NoiseSource.counted.toSet()): DrawResult {
        val trace = trace()
        return DrawResult(
            number, request, NoiseDraws.decode(request, trace.key.toBigInteger()), trusted, NoiseSource.entries.toSet(),
            if (request.mode.secret) trace.standIn(::bits256) else trace,
        )
    }

    fun state(settings: NoiseSettings, result: DrawResult?, pending: Boolean = false, on: Boolean = true, history: List<DrawResult> = listOfNotNull(result)) =
        NoiseRngUiState(
            settings = settings,
            sources = NoiseSource.entries.map { SourceView(it, active = on || (it != NoiseSource.CAMERA && it != NoiseSource.MIC)) },
            result = result,
            drawCount = history.maxOfOrNull { it.number } ?: 0,
            pending = pending,
            history = history,
            camera = SwitchControl(true, wanted = true, permitted = on),
            mic = SwitchControl(true, wanted = true, permitted = on),
            copied = false,
        )
}

@Composable
private fun NoisePreview(state: NoiseRngUiState, time: Float = FusionPlayer.REST, step: FusionStep? = null) =
    ToolboxTheme(reducedMotion = true) {
        val motion = ToolboxTheme.motion
        NoiseRngScreen(
            state = state,
            traces = PreviewData.traces,
            actions = NoiseRngActions(),
            player = remember { FusionPlayer(motion, time, step) },
        )
    }

private val Whole = NoiseSettings()

@Preview(name = "数字", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseIntegerPreview() {
    val history = List(3) { PreviewData.result(3 - it, Whole.request) }
    NoisePreview(PreviewData.state(Whole, history.first(), history = history))
}

@Preview(name = "还没有结果，没给权限", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseWaitingPreview() = NoisePreview(PreviewData.state(Whole, null, on = false))

@Preview(name = "采集", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseGatherPreview() = NoisePreview(PreviewData.state(Whole, null, pending = true), 1f, FusionStep.GATHER)

@Preview(name = "压缩", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseCompressPreview() = NoisePreview(PreviewData.state(Whole, PreviewData.result(1, Whole.request)), 1.35f, FusionStep.COMPRESS)

@Preview(name = "混入", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseMixPreview() = NoisePreview(PreviewData.state(Whole, PreviewData.result(1, Whole.request)), 2.5f, FusionStep.MIX)

@Preview(name = "取余", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseReducePreview() = NoisePreview(PreviewData.state(Whole, PreviewData.result(1, Whole.request)), 3.53f, FusionStep.REDUCE)

@Preview(name = "翻成结果", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseShowPreview() = NoisePreview(PreviewData.state(Whole, PreviewData.result(1, Whole.request)), 4.4f, FusionStep.SHOW)

@Preview(name = "噪声不够", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseSystemOnlyPreview() = NoisePreview(PreviewData.state(Whole, PreviewData.result(1, Whole.request, trusted = emptySet())))

@Preview(name = "几个整数", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseManyPreview() {
    val settings = NoiseSettings(min = -1000, max = 1_000_000, count = 8)
    NoisePreview(PreviewData.state(settings, PreviewData.result(1, settings.request)))
}

@Preview(name = "密码", widthDp = 390, heightDp = 844)
@Composable
private fun NoisePasswordPreview() {
    val settings = NoiseSettings(mode = NoiseMode.PASSWORD)
    NoisePreview(PreviewData.state(settings, PreviewData.result(1, settings.request)))
}

@Preview(name = "密码，压缩", widthDp = 390, heightDp = 844)
@Composable
private fun NoisePasswordCompressPreview() = PasswordStep(1.55f, FusionStep.COMPRESS)

@Preview(name = "密码，取余", widthDp = 390, heightDp = 844)
@Composable
private fun NoisePasswordReducePreview() = PasswordStep(3.5f, FusionStep.REDUCE)

@Preview(name = "密码，写出结果", widthDp = 390, heightDp = 844)
@Composable
private fun NoisePasswordShowPreview() = PasswordStep(4.65f, FusionStep.SHOW)

@Composable
private fun PasswordStep(time: Float, step: FusionStep) {
    val settings = NoiseSettings(mode = NoiseMode.PASSWORD)
    NoisePreview(PreviewData.state(settings, PreviewData.result(1, settings.request)), time, step)
}

@Preview(name = "密钥", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseHexPreview() {
    val settings = NoiseSettings(mode = NoiseMode.HEX, hexSize = 2)
    NoisePreview(PreviewData.state(settings, PreviewData.result(1, settings.request)))
}

@Preview(name = "硬币", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseCoinPreview() {
    val settings = NoiseSettings(mode = NoiseMode.COIN)
    NoisePreview(PreviewData.state(settings, PreviewData.result(1, settings.request)))
}

@Preview(name = "360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun NoiseLargeFontPreview() {
    val settings = NoiseSettings(mode = NoiseMode.PASSWORD, passwordLength = 24, charset = PasswordCharset.SYMBOLS)
    NoisePreview(PreviewData.state(settings, PreviewData.result(1, settings.request), on = false))
}
