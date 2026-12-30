package dev.toolbox.feature.barcode

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.ImmersiveMode
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.OptionCard
import dev.toolbox.ui.components.OptionLine
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PasteClearButton
import dev.toolbox.ui.components.PasteClearWidth
import dev.toolbox.ui.components.PickerCards
import dev.toolbox.ui.components.PickerItem
import dev.toolbox.ui.components.PickerSheet
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.WindowBrightness
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.delay

/** 条码生成入口。签名固定，导航图直接调用。 */
@Composable
fun BarcodeRoute(nav: AppNavigator) {
    val vm = appViewModel { BarcodeViewModel(options = it.options.of(ToolId.BARCODE)) }
    val state by vm.state.collectAsStateWithLifecycle()

    // 只有全屏时调亮、隐藏系统栏、保持亮屏；编辑时不晃眼
    WindowBrightness(1f.takeIf { state.fullscreen })
    ImmersiveMode(state.fullscreen)
    KeepScreenOn(state.fullscreen)

    BarcodeScreen(
        state = state,
        screen = rememberScreenSpec(),
        actions = remember(nav, vm) {
            BarcodeActions(
                onBack = nav::back,
                onKind = vm::selectKind,
                onSsid = vm::setSsid,
                onPassword = vm::setPassword,
                onSecurity = vm::selectSecurity,
                onHidden = vm::setHidden,
                onText = vm::setText,
                onEan = vm::setEan,
                onCode128 = vm::setCode128,
                onLevel = vm::selectLevel,
                onFullscreen = vm::setFullscreen,
            )
        },
    )
}

/** 页面的全部回调。 */
class BarcodeActions(
    val onBack: () -> Unit = {},
    val onKind: (CodeKind) -> Unit = {},
    val onSsid: (String) -> Unit = {},
    val onPassword: (String) -> Unit = {},
    val onSecurity: (WifiSecurity) -> Unit = {},
    val onHidden: (Boolean) -> Unit = {},
    val onText: (String) -> Unit = {},
    val onEan: (String) -> Unit = {},
    val onCode128: (String) -> Unit = {},
    val onLevel: (QrLevel) -> Unit = {},
    val onFullscreen: (Boolean) -> Unit = {},
)

/** 窗口尺寸（像素）和系统报的物理密度。全屏时四周再留 [FullscreenMargin]。 */
@Composable
private fun rememberScreenSpec(): ScreenSpec {
    val window = LocalWindowInfo.current.containerSize
    val metrics = LocalResources.current.displayMetrics
    val margin = with(LocalDensity.current) { FullscreenMargin.roundToPx() }
    return remember(window, metrics.xdpi, metrics.ydpi, margin) {
        ScreenSpec(window.width, window.height, metrics.xdpi, metrics.ydpi, margin)
    }
}

/** 条码生成页面（无状态）。 */
@Composable
fun BarcodeScreen(
    state: BarcodeUiState,
    screen: ScreenSpec,
    actions: BarcodeActions,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 点开的是 Wi-Fi 码的第几项设置，没点开时为 null
    var picking by rememberSaveable { mutableStateOf<Int?>(null) }
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val inputs = state.inputs
    val result = state.result
    val grid = result.grid
    val fullscreenPx = grid?.let { BarcodeLayout.fullscreenModulePx(inputs.kind, it, screen) }
    val summary = BarcodeMath.summary(state.shown, result)
    val description = summary?.let { stringResource(R.string.barcode_preview_description, displaySummary(inputs.kind, it)) }
    // 打字只改变内容。底部按钮、收起的全屏层和纠错设置无须为每一个字符重组。
    val valid = state.valid
    val fullscreen = state.fullscreen
    val fullGrid = rememberUpdatedState(grid)
    val fullDescription = rememberUpdatedState(description)
    val kind = inputs.kind
    val settings = remember(inputs.level, inputs.hidden, inputs.security) {
        QrSettings(inputs.level, inputs.hidden, inputs.security)
    }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val missing = stringResource(R.string.value_missing)
    // 换类型时码区高度、内容卡高度、纠错等级卡都平滑过渡，不硬切
    val motion = ToolboxTheme.motion
    val resize = motion.layoutChange(IntSize.VisibilityThreshold)

    ToolScaffold(
        title = stringResource(R.string.tool_barcode),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.barcode_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(R.string.barcode_fullscreen),
                        onClick = {
                            // 点普通按钮不会抢走输入框的焦点（多行文字框也没有完成键），不收起的话键盘会留在全屏层上
                            focus.clearFocus()
                            keyboard?.hide()
                            actions.onFullscreen(true)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = valid,
                    )
                },
            )
        },
        overlay = {
            PickerSheet(picking?.let { wifiItems(settings, actions).getOrNull(it) }, onDismiss = { picking = null }, accentColor = category.container)
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.tool_barcode),
                what = stringResource(R.string.barcode_info_what),
                principle = stringResource(R.string.barcode_info_principle),
                usage = stringResource(R.string.barcode_info_usage),
            )
            FullscreenCode(
                visible = fullscreen,
                currentGrid = fullGrid,
                kind = kind,
                screen = screen,
                description = fullDescription,
                onExit = { actions.onFullscreen(false) },
            )
        },
    ) {
        // 码直接画在分类色上，不垫白底（浅色底上的黑模块照样能扫）；全屏时才是白底。
        // 能生成时只有码；不能生成时原因写在码的位置上。版本、字符数在下面的参数格和提示里
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            var previewSize by remember { mutableStateOf(IntSize.Zero) }
            val emptyDescription = stringResource(R.string.barcode_preview_empty)
            // 换类型、能不能生成变了才过渡；打字时码和还差几位直接换
            val preview = rememberValueSwap((result as? CodeResult.Invalid)?.issue ?: inputs.kind, inputs.kind to result)
            val (shownKind, shownResult) = preview.shown
            val shownGrid = shownResult.grid
            // 高度按现在画的那一种：旧的淡出以后再变
            val previewHeight = if (shownKind.isQr) QrPreviewHeight else LinearPreviewHeight
            val previewHeightPx = with(LocalDensity.current) { previewHeight.toPx() }
            FollowedBy(
                value = R.string.barcode_preview_dense.takeIf {
                    shownGrid != null && BarcodeLayout.previewTooDense(shownKind, shownGrid, previewSize.width.toFloat(), previewHeightPx)
                },
                gap = 12.dp,
                above = {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .animateContentSize(resize)
                            .height(previewHeight)
                            .onSizeChanged { previewSize = it }
                            .graphicsLayer { alpha = preview.alpha() }
                            .semantics { if (grid == null) contentDescription = emptyDescription },
                    ) {
                        if (shownGrid != null) {
                            ModuleGridCanvas(
                                grid = shownGrid,
                                quiet = BarcodeLayout.quietFor(shownKind),
                                modifier = Modifier.fillMaxSize(),
                                contentDescription = description,
                                background = Color.Transparent,
                            )
                        } else {
                            Text(
                                text = issueText(shownKind, shownResult as CodeResult.Invalid),
                                style = typography.bodyStrong,
                                color = colors.ink,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.align(Alignment.Center).padding(horizontal = 16.dp),
                            )
                        }
                    }
                },
            ) {
                Text(stringResource(it), style = typography.label, color = category.onContainerSecondary)
            }
        }

        KindPicker(selected = inputs.kind, onSelect = actions.onKind)

        // 输入框直接放在页面上；平常没有提示，快到上限、线太细这些才在下面写一行
        val current = InputHint.of(inputs, result, fullscreenPx)
        FollowedBy(
            value = current,
            gap = 8.dp,
            above = {
                val fields = rememberValueSwap(inputs.kind, inputs)
                Box(Modifier.animateContentSize(resize).graphicsLayer { alpha = fields.alpha() }) {
                    key(fields.shown.kind) {
                        ContentFields(fields.shown, actions)
                    }
                }
            },
        ) {
            Text(
                hintText(it),
                style = typography.note,
                color = if (it.alert) colors.alert else colors.inkSecondary,
                modifier = Modifier.padding(horizontal = FieldPadding),
            )
        }

        // 只有二维码有的设置；和下一块的间距放在收起的那一块里，收到最后不跳
        Column {
            // 收起的过程中还按上一种二维码画，不会边收边少两行
            val qrKind = rememberLastNonNull(inputs.kind.takeIf { it.isQr })
            AnimatedVisibility(visible = inputs.kind.isQr, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                Box(Modifier.padding(bottom = ToolboxDimens.SectionGapCompact)) {
                    QrOptions(settings, wifi = qrKind == CodeKind.WIFI, actions = actions, onOpen = { picking = it })
                }
            }
            // 二维码和一维码的三格标签不同，整排换；同一排里只有数字和「自动」「—」之间过渡
            PanelSwap(target = inputs.kind.isQr to specItems(inputs.kind, result, fullscreenPx, screen), key = { it.first }) { (_, items) ->
                ReadingCardRow {
                    items.forEach {
                        ReadingCard(
                            label = it.label,
                            value = it.value,
                            size = ReadingCardSize.Small,
                            numeric = it.numeric,
                            valueKind = it.numeric to (it.value == missing),
                        )
                    }
                }
            }
        }
    }
}

/** 按类型给输入框。外面套了 `key(kind)`：切类型时输入框重建，初值取 ViewModel 里那一类上次填的内容。 */
@Composable
private fun ContentFields(inputs: BarcodeInputs, actions: BarcodeActions) {
    when (inputs.kind) {
        CodeKind.WIFI -> FollowedBy(
            value = Unit.takeIf { inputs.security != WifiSecurity.OPEN },
            gap = ToolboxDimens.SectionGapCompact,
            above = {
                CodeField(
                    initial = inputs.ssid,
                    hint = stringResource(R.string.barcode_ssid_hint),
                    description = stringResource(R.string.barcode_ssid_field),
                    singleLine = true,
                    keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
                    onText = actions.onSsid,
                )
            },
        ) {
            // 明文显示，方便核对；不用密码掩码
            CodeField(
                initial = inputs.password,
                hint = stringResource(R.string.barcode_password_hint),
                description = stringResource(R.string.barcode_password_field),
                singleLine = true,
                keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                onText = actions.onPassword,
                saveable = false,
            )
        }
        CodeKind.TEXT -> CodeField(
            initial = inputs.text,
            hint = stringResource(R.string.barcode_text_hint),
            description = stringResource(R.string.barcode_text_field),
            singleLine = false,
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Default),
            onText = actions.onText,
        )
        CodeKind.EAN13 -> CodeField(
            initial = inputs.ean,
            hint = stringResource(R.string.barcode_ean_hint),
            description = stringResource(R.string.barcode_ean_field),
            singleLine = true,
            keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            transformation = EanInputTransformation,
            onText = actions.onEan,
        )
        CodeKind.CODE128 -> CodeField(
            initial = inputs.code128,
            hint = stringResource(R.string.barcode_code128_hint),
            description = stringResource(R.string.barcode_code128_field),
            singleLine = true,
            keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
            transformation = Code128InputTransformation,
            onText = actions.onCode128,
        )
    }
}

/** Wi-Fi 码的三项设置，点开 [PickerSheet] 选。 */
private data class QrSettings(val level: QrLevel, val hidden: Boolean, val security: WifiSecurity)

@Composable
private fun wifiItems(inputs: QrSettings, actions: BarcodeActions): List<PickerItem> = listOf(
    PickerItem(
        label = stringResource(R.string.barcode_security_label),
        labels = stringArrayResource(R.array.barcode_wifi_security).toList(),
        selectedIndex = inputs.security.ordinal,
        onSelect = { actions.onSecurity(WifiSecurity.entries[it]) },
    ),
    PickerItem(
        label = stringResource(R.string.barcode_visibility_label),
        labels = stringArrayResource(R.array.barcode_wifi_visibility).toList(),
        selectedIndex = if (inputs.hidden) 1 else 0,
        onSelect = { actions.onHidden(it == 1) },
    ),
    PickerItem(
        label = stringResource(R.string.barcode_level_label),
        labels = stringArrayResource(R.array.barcode_levels).toList(),
        selectedIndex = inputs.level.ordinal,
        onSelect = { actions.onLevel(QrLevel.entries[it]) },
    ),
)

/** 二维码的设置：Wi-Fi 码有三项（[wifiItems]），并排三张卡；其他二维码只有纠错等级，直接一行选。 */
@Composable
private fun QrOptions(inputs: QrSettings, wifi: Boolean, actions: BarcodeActions, onOpen: (Int) -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedContent(targetState = wifi, transitionSpec = { motion.contentSwap() }, label = "barcode-options") { three ->
        if (three) {
            PickerCards(wifiItems(inputs, actions), onOpen)
        } else {
            OptionCard {
                OptionLine(
                    label = stringResource(R.string.barcode_level_label),
                    labels = stringArrayResource(R.array.barcode_levels).toList(),
                    selectedIndex = inputs.level.ordinal,
                    onSelect = { actions.onLevel(QrLevel.entries[it]) },
                )
            }
        }
    }
}

/**
 * 输入框：白底、自绘占位字，内容经 snapshotFlow 推给 ViewModel。单行时按完成键收起键盘。
 * [saveable] 为 false 时内容不进 saved state（密码不该随进程回收写进系统保存的状态里）；
 * 转屏时 ViewModel 还在，初值照样能从它那里取回。
 */
@Composable
private fun CodeField(
    initial: String,
    hint: String,
    description: String,
    singleLine: Boolean,
    keyboard: KeyboardOptions,
    onText: (String) -> Unit,
    transformation: InputTransformation? = null,
    saveable: Boolean = true,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = if (saveable) rememberTextFieldState(initial) else remember { TextFieldState(initial) }
    val update by rememberUpdatedState(onText)
    val focus = LocalFocusManager.current
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { update(it) }
    }
    BasicTextField(
        state = field,
        inputTransformation = transformation,
        textStyle = typography.cardTitle.copy(color = colors.ink),
        lineLimits = if (singleLine) TextFieldLineLimits.SingleLine else TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
        cursorBrush = SolidColor(colors.ink),
        keyboardOptions = keyboard,
        onKeyboardAction = if (singleLine) KeyboardActionHandler { focus.clearFocus() } else null,
        // 整块白底都算输入框，点哪都能开始打字
        decorator = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(colors.card, ToolboxTheme.shapes.card)
                    .heightIn(min = 52.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(Modifier.fillMaxWidth().padding(start = FieldPadding, end = PasteClearWidth, top = 14.dp, bottom = 14.dp)) {
                    if (field.text.isEmpty()) Text(hint, style = typography.cardTitle, color = colors.inkSecondary)
                    inner()
                }
                PasteClearButton(field, Modifier.align(Alignment.TopEnd), singleLine = singleLine, transformation = transformation)
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = description },
    )
}

/** EAN-13 输入框只留数字（全角转半角），最多 13 位。 */
private object EanInputTransformation : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = BarcodeMath.sanitizeDigits(original)
        if (clean != original) replace(0, length, clean)
    }
}

/** Code 128 输入框最多 32 个字符；不合规的字符留着，由提示行说明。 */
private object Code128InputTransformation : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        if (length > BarcodeMath.CODE128_MAX_CHARS) replace(BarcodeMath.CODE128_MAX_CHARS, length, "")
    }
}

// ── 文案 ──

@Composable
private fun displaySummary(kind: CodeKind, summary: String): String =
    if (kind == CodeKind.WIFI) stringResource(R.string.barcode_summary_wifi, summary) else summary

@Composable
private fun issueText(kind: CodeKind, invalid: CodeResult.Invalid): String = when (invalid.issue) {
    CodeIssue.EMPTY -> stringResource(
        when (kind) {
            CodeKind.EAN13 -> R.string.barcode_issue_empty_ean
            CodeKind.CODE128 -> R.string.barcode_issue_empty_code128
            CodeKind.TEXT, CodeKind.WIFI -> R.string.barcode_issue_empty_text
        },
    )
    CodeIssue.TOO_LONG -> stringResource(
        when {
            kind == CodeKind.EAN13 -> R.string.barcode_issue_ean_too_long
            kind == CodeKind.CODE128 -> R.string.barcode_issue_code128_too_long
            else -> R.string.barcode_issue_too_long_bytes
        },
        invalid.arg,
    )
    CodeIssue.WIFI_SSID_TOO_LONG -> stringResource(R.string.barcode_issue_ssid_too_long, invalid.arg)
    CodeIssue.EAN_NEED_DIGITS -> stringResource(R.string.barcode_issue_ean_need, invalid.arg)
    CodeIssue.EAN_BAD_CHECK -> stringResource(R.string.barcode_issue_ean_check, invalid.arg)
    CodeIssue.CODE128_BAD_CHAR -> stringResource(R.string.barcode_issue_code128_char)
    CodeIssue.WIFI_NO_SSID -> stringResource(R.string.barcode_issue_no_ssid)
    CodeIssue.WIFI_NO_PASSWORD -> stringResource(R.string.barcode_issue_no_password)
}

@Composable
private fun hintText(hint: InputHint): String = when (hint) {
    is InputHint.Bytes -> stringResource(R.string.barcode_hint_bytes, hint.used, hint.max)
    is InputHint.Chars -> stringResource(R.string.barcode_hint_chars, hint.used, hint.max)
    InputHint.WpaLength -> stringResource(R.string.barcode_hint_wpa)
    is InputHint.ThinLines -> stringResource(R.string.barcode_hint_thin, hint.px)
}

/** 规格读数卡的一格；[numeric] 为 false 时是文字（「自动」），用系统字体，和旁边的数字对齐。 */
private class Spec(val label: String, val value: String, val numeric: Boolean = true)

/** 规格三张读数卡：二维码写版本、数据量、全屏每格；一维码写模块数、全屏线宽、校验位。没有结果时值都是「—」。 */
@Composable
private fun specItems(kind: CodeKind, result: CodeResult, fullscreenPx: Int?, screen: ScreenSpec): List<Spec> {
    val missing = stringResource(R.string.value_missing)
    val px = fullscreenPx?.takeIf { it > 0 }
    val pxText = if (px == null) {
        missing
    } else {
        // 只写毫米，放得下一行；密度不可信时退回写像素。二维码按短边放、一维码沿长边排，换算用对应方向的密度
        val mm = BarcodeMath.mmPerPx(if (kind.isQr) screen.shortEdgeDpi else screen.longEdgeDpi)
        if (mm == null) {
            stringResource(R.string.barcode_kv_px, px)
        } else {
            stringResource(R.string.barcode_kv_mm, BarcodeMath.formatMm(px * mm))
        }
    }
    return if (kind.isQr) {
        val qr = result as? CodeResult.Qr
        listOf(
            Spec(stringResource(R.string.barcode_kv_version), qr?.version?.toString() ?: missing),
            Spec(stringResource(R.string.barcode_kv_data), qr?.let { stringResource(R.string.barcode_kv_bytes, it.bytes) } ?: missing),
            Spec(stringResource(R.string.barcode_kv_cell), pxText),
        )
    } else {
        val linear = result as? CodeResult.Linear
        listOf(
            Spec(stringResource(R.string.barcode_kv_modules), linear?.grid?.width?.toString() ?: missing),
            Spec(stringResource(R.string.barcode_kv_line), pxText),
            if (linear != null && linear.checkDigit == null) {
                Spec(stringResource(R.string.barcode_kv_check), stringResource(R.string.barcode_kv_check_auto), numeric = false)
            } else {
                Spec(stringResource(R.string.barcode_kv_check), linear?.checkDigit?.toString() ?: missing)
            },
        )
    }
}

// ── 全屏 ──

/**
 * 全屏白底显示码：点任意处或按返回退出。进入、退出时整块淡入淡出（「减少动态效果」时直接出现、消失）。
 * 开头几秒显示退出提示，随后淡出。白底不跟主题：扫码要最大对比。
 * 一维码沿屏幕长边排（竖屏时从上往下），线宽不超过标称的两倍；不转屏。
 */
@Composable
private fun FullscreenCode(
    visible: Boolean,
    currentGrid: State<ModuleGrid?>,
    kind: CodeKind,
    screen: ScreenSpec,
    description: State<String?>,
    onExit: () -> Unit,
) {
    BackHandler(enabled = visible, onBack = onExit)
    val motion = ToolboxTheme.motion
    AnimatedVisibility(visible = visible, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
        val grid = currentGrid.value
        val contentDescription = description.value
        var hint by remember { mutableStateOf(true) }
        LaunchedEffect(Unit) {
            delay(HINT_MILLIS)
            hint = false
        }
        val exitLabel = stringResource(R.string.barcode_exit_fullscreen)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.White)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClickLabel = exitLabel,
                    onClick = onExit,
                )
                // 不含输入法区域：万一键盘还在，码也不被挤小；也更接近规格格里按整个窗口估算的「全屏时每格」
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
                .padding(FullscreenMargin),
            contentAlignment = Alignment.BottomCenter,
        ) {
            if (grid != null) {
                val linear = !kind.isQr
                ModuleGridCanvas(
                    grid = grid,
                    quiet = BarcodeLayout.quietFor(kind),
                    modifier = Modifier.fillMaxSize(),
                    contentDescription = contentDescription,
                    alongLongEdge = true,
                    maxModulePx = if (linear) BarcodeLayout.linearMaxPx(screen.longEdgeDpi) else Int.MAX_VALUE,
                    barLengthPx = if (linear) BarcodeLayout.barLengthPx(screen.shortEdgePx.toFloat(), screen.shortEdgeDpi) else null,
                )
            }
            AnimatedVisibility(visible = hint, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
                Text(
                    stringResource(R.string.barcode_fullscreen_hint),
                    style = ToolboxTheme.typography.sectionLabel,
                    color = ToolboxTheme.colors.ink,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
        }
    }
}

private const val HINT_MILLIS = 3_000L
private val QrPreviewHeight = 208.dp
private val LinearPreviewHeight = 132.dp
private val FullscreenMargin = 16.dp

/** 输入框、设置行里的字离白底左边多远；提示行也对齐到这里。 */
private val FieldPadding = 18.dp

// ── 预览 ──

private val PreviewScreen = ScreenSpec(1080, 2400, 428f, 428f, 42)

@Composable
private fun BarcodePreviewFrame(inputs: BarcodeInputs) {
    ToolboxTheme(reducedMotion = true) {
        BarcodeScreen(state = BarcodeUiState(inputs), screen = PreviewScreen, actions = BarcodeActions())
    }
}

@Preview(name = "文字 · 示例", widthDp = 390, heightDp = 1100)
@Composable
private fun BarcodeSamplePreview() = BarcodePreviewFrame(BarcodeInputs())

@Preview(name = "Wi-Fi · 有效", widthDp = 390, heightDp = 1400)
@Composable
private fun BarcodeWifiPreview() =
    BarcodePreviewFrame(BarcodeInputs(kind = CodeKind.WIFI, ssid = "Home-5G", password = "correct horse"))

@Preview(name = "文字 · 快到上限", widthDp = 390, heightDp = 1100)
@Composable
private fun BarcodeNearLimitPreview() = BarcodePreviewFrame(BarcodeInputs(text = "physical world toolbox ".repeat(19)))

@Preview(name = "EAN-13 · 缺位", widthDp = 390, heightDp = 1100)
@Composable
private fun BarcodeEanMissingPreview() = BarcodePreviewFrame(BarcodeInputs(kind = CodeKind.EAN13, ean = "69012345"))

@Preview(name = "Code 128 · 有效", widthDp = 390, heightDp = 1100)
@Composable
private fun BarcodeCode128Preview() = BarcodePreviewFrame(BarcodeInputs(kind = CodeKind.CODE128, code128 = "ABC-123"))

@Preview(name = "360 dp 大字", widthDp = 360, heightDp = 1600, fontScale = 1.3f)
@Composable
private fun BarcodeLargeFontPreview() = BarcodePreviewFrame(BarcodeInputs(kind = CodeKind.TEXT, text = "你好，世界"))

@Preview(name = "全屏 · EAN-13", widthDp = 390, heightDp = 844)
@Composable
private fun BarcodeFullscreenPreview() = ToolboxTheme(reducedMotion = true) {
    BarcodeScreen(
        state = BarcodeUiState(BarcodeInputs(kind = CodeKind.EAN13, ean = "690123456789"), fullscreen = true),
        screen = PreviewScreen,
        actions = BarcodeActions(),
    )
}
