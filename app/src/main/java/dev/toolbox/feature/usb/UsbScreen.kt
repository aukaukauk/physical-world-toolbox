package dev.toolbox.feature.usb

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.ui.color
import dev.toolbox.ui.components.CameraViewfinder
import dev.toolbox.ui.components.CameraViewfinderPlaceholder
import dev.toolbox.ui.components.CategoryIcons
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.EmptyState
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PasteClearButton
import dev.toolbox.ui.components.PasteClearWidth
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ScrollingOptionGroup
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.TitleFit
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.theme.SmoothCornerShape
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * USB 页面（无状态）。
 *
 * 版式按稿子：分类色主读数区（状态、设备名、VID / PID / USB 版本 / 速度、三段切换），下面是选中那一段的白卡，
 * 底部主按钮随段落和状态变（授权访问、打开 / 关闭串口、打开 / 关闭预览），旁边「断开设备」。
 * 稿子之外：接了几台设备时多一张设备列表；描述符段多一张「接口与端点」；串口段多一张「串口设置」。
 *
 * @param cameraPreview 外接相机的预览画面，铺满给的 Modifier；预览里给空的。
 */
@Composable
fun UsbScreen(
    state: UsbUiState,
    terminal: TerminalUi,
    previewStatus: PreviewStatus,
    cameraPermission: PermissionUiState,
    onBack: () -> Unit,
    onSelectDevice: (String) -> Unit,
    onTab: (UsbTab) -> Unit,
    onPrimary: () -> Unit,
    onDisconnect: () -> Unit,
    onSend: (String) -> Unit,
    onCoding: (LineCoding) -> Unit,
    onMode: (TerminalMode) -> Unit,
    onEnding: (LineEnding) -> Unit,
    onClear: () -> Unit,
    onSelectCamera: (String) -> Unit,
    onCameraPermission: () -> Unit,
    onRetryPreview: () -> Unit,
    modifier: Modifier = Modifier,
    cameraPreview: @Composable (ExternalCameraInfo, Modifier) -> Unit = { _, _ -> },
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.DEVICE.color
    ToolScaffold(
        title = stringResource(R.string.tool_usb),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.usb_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = { BottomBar(state, onPrimary, onDisconnect) },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.usb_info_title),
                closeContentDescription = stringResource(R.string.usb_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.usb_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.usb_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.usb_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.usb_info_failure)),
                ),
            )
        },
    ) {
        DevicePanel(state, previewStatus, onTab)
        if (!state.loaded) return@ToolScaffold
        val device = state.device
        if (device == null) {
            if (state.hostSupported) {
                EmptyState(
                    title = stringResource(R.string.usb_empty_title),
                    message = stringResource(R.string.usb_empty_message),
                    icon = CategoryIcons.Device,
                )
            } else {
                // 主读数区已经写了「不支持 USB 主机」，这里只说原因
                NoteBar(stringResource(R.string.usb_unsupported_message), label = stringResource(R.string.ui_note_limit))
            }
            return@ToolScaffold
        }
        val motion = ToolboxTheme.motion
        // 接上第二台设备时设备列表展开出来，拔到只剩一台时收起。和下面的块间距放在展开的那一块里，收起到最后不跳
        val pickerDevices = rememberLastNonNull(state.devices.takeIf { it.size > 1 })
        Column {
            AnimatedVisibility(visible = state.devices.size > 1, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                Box(Modifier.padding(bottom = ToolboxDimens.SectionGapCompact)) {
                    pickerDevices?.let { DevicePicker(it, state.selected, onSelectDevice) }
                }
            }
            // 切分页：旧的淡出、新的淡入，高度跟着过渡。终端输出、预览画面本身不加动画
            AnimatedContent(targetState = state.tab, transitionSpec = { motion.contentSwap() }, label = "usb-tab") { tab ->
                SwapPane(ToolboxDimens.SectionGapCompact) {
                    when (tab) {
                        UsbTab.DESCRIPTORS -> {
                            DescriptorCard(state, device)
                            InterfacesCard(device)
                            if (!device.hasPermission) {
                                if (state.permissionDenied) {
                                    NoteBar(stringResource(R.string.usb_note_denied), label = stringResource(R.string.ui_note_caution))
                                } else {
                                    NoteBar(stringResource(R.string.usb_note_auth), label = stringResource(R.string.ui_note_usage))
                                }
                            }
                            NoteBar(stringResource(R.string.usb_note_speed), label = stringResource(R.string.ui_note_reference))
                        }
                        UsbTab.TERMINAL -> TerminalSection(state, device, terminal, onSend, onCoding, onMode, onEnding, onClear)
                        UsbTab.CAMERA -> CameraSection(
                            state = state,
                            device = device,
                            status = previewStatus,
                            permission = cameraPermission,
                            onSelectCamera = onSelectCamera,
                            onPermission = onCameraPermission,
                            onRetry = onRetryPreview,
                            preview = cameraPreview,
                        )
                    }
                }
            }
        }
    }
}

// ── 底部按钮 ──

@Composable
private fun BottomBar(state: UsbUiState, onPrimary: () -> Unit, onDisconnect: () -> Unit) {
    // 同一个调用点：「断开设备」出现、消失时主按钮的宽度才会过渡（ToolActionRow 的宽度过渡记在这一个实例上）
    val secondary: (@Composable () -> Unit)? = if (state.devices.isEmpty()) {
        null
    } else {
        {
            SecondaryActionButton(
                text = stringResource(R.string.usb_action_disconnect),
                onClick = onDisconnect,
                enabled = state.canDisconnect,
            )
        }
    }
    ToolActionRow(primary = { PrimaryButton(state.primary, onPrimary) }, secondary = secondary)
}

@Composable
private fun PrimaryButton(action: UsbPrimary, onClick: () -> Unit) {
    val text = stringResource(
        when (action) {
            UsbPrimary.UNSUPPORTED -> R.string.usb_action_unsupported
            UsbPrimary.RESCAN -> R.string.usb_action_rescan
            UsbPrimary.AUTHORIZE -> R.string.usb_action_authorize
            UsbPrimary.OPEN_SERIAL -> R.string.usb_action_open_serial
            UsbPrimary.OPENING_SERIAL -> R.string.usb_action_opening
            UsbPrimary.CLOSE_SERIAL -> R.string.usb_action_close_serial
            UsbPrimary.CDC_ONLY -> R.string.usb_action_cdc_only
            UsbPrimary.NOT_SERIAL -> R.string.usb_action_not_serial
            UsbPrimary.OPEN_PREVIEW -> R.string.usb_action_open_preview
            UsbPrimary.CLOSE_PREVIEW -> R.string.usb_action_close_preview
            UsbPrimary.NO_CAMERA -> R.string.usb_action_no_camera
        },
    )
    val enabled = when (action) {
        UsbPrimary.UNSUPPORTED, UsbPrimary.OPENING_SERIAL, UsbPrimary.CDC_ONLY, UsbPrimary.NOT_SERIAL, UsbPrimary.NO_CAMERA -> false
        else -> true
    }
    // 「进行中」（串口开着、预览开着）和稿子一样换成分类色底、深字
    PrimaryActionButton(
        text = text,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        active = action == UsbPrimary.CLOSE_SERIAL || action == UsbPrimary.CLOSE_PREVIEW,
        activeContainerColor = Category.DEVICE.color.container,
        activeContentColor = ToolboxTheme.colors.ink,
        enabled = enabled,
    )
}

// ── 主读数区 ──

@Composable
private fun DevicePanel(state: UsbUiState, previewStatus: PreviewStatus, onTab: (UsbTab) -> Unit) {
    val category = Category.DEVICE.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val device = state.device
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(
            stringResource(
                when {
                    !state.loaded -> R.string.usb_status_loading
                    device == null -> if (state.hostSupported) R.string.usb_status_none else R.string.usb_status_unsupported
                    state.serial == SerialStatus.Open -> R.string.usb_status_serial
                    state.previewOn && previewStatus == PreviewStatus.Streaming -> R.string.usb_status_preview
                    device.hasPermission -> R.string.usb_status_ready
                    else -> R.string.usb_status_need_auth
                },
            ),
        )
        val title = when {
            device != null -> UsbClassify.displayName(device) ?: stringResource(R.string.usb_device_unnamed)
            state.hostSupported -> stringResource(R.string.usb_none_title)
            else -> stringResource(R.string.usb_unsupported_title)
        }
        Text(
            text = TitleFit.breakable(title),
            style = typography.displayTitle.copy(fontSize = 26.sp, lineHeight = 30.sp),
            color = colors.ink,
            modifier = Modifier.semantics { heading() },
        )
        if (device != null) {
            Text(idLine(device, state.details), style = typography.numericLabel.copy(fontSize = 13.sp), color = category.onContainerSecondary)
            SegmentedToggle(
                labels = listOf(
                    stringResource(R.string.usb_tab_descriptors),
                    stringResource(R.string.usb_tab_terminal),
                    stringResource(R.string.usb_tab_camera),
                ),
                selectedIndex = state.tab.ordinal,
                onSelect = { onTab(UsbTab.entries[it]) },
            )
        } else if (state.loaded) {
            Text(
                stringResource(if (state.hostSupported) R.string.usb_none_hint else R.string.usb_unsupported_hint),
                style = typography.bodyStrong,
                color = colors.ink,
            )
        }
    }
}

/** 「VID 1A86 · PID 7523 · USB 2.0 · 全速（推测）」：USB 版本授权后才有，速度推不出时不写。 */
@Composable
private fun idLine(device: UsbDeviceSnapshot, details: UsbDetails?): String {
    val parts = buildList {
        add(stringResource(R.string.usb_vid_pid, UsbVersions.hex4(device.vendorId), UsbVersions.hex4(device.productId)))
        details?.descriptors?.device?.let { add(stringResource(R.string.usb_usb_version, UsbVersions.usb(it.usbVersion))) }
        speedText(UsbClassify.speed(device, details))?.let(::add)
    }
    return parts.joinToString(" · ")
}

@Composable
private fun speedText(guess: UsbSpeedGuess): String? = when (guess) {
    UsbSpeedGuess.LOW_OR_FULL -> stringResource(R.string.usb_speed_low_or_full)
    UsbSpeedGuess.FULL -> stringResource(R.string.usb_speed_full)
    UsbSpeedGuess.HIGH -> stringResource(R.string.usb_speed_high)
    UsbSpeedGuess.SUPER -> stringResource(R.string.usb_speed_super)
    UsbSpeedGuess.UNKNOWN -> null
}

// ── 设备列表（接了不止一台时） ──

@Composable
private fun DevicePicker(devices: List<UsbDeviceSnapshot>, selected: String?, onSelect: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val category = Category.DEVICE.color
    ControlCard(
        title = stringResource(R.string.usb_devices_title),
        trailing = { Text(stringResource(R.string.usb_devices_count, devices.size), style = typography.label, color = colors.inkSecondary) },
    ) {
        val rowMotion = rememberRowMotion()
        // 插拔时新设备淡入，其余的滑到新位置
        LookaheadScope {
            val lookahead = this.takeIf { rowMotion }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                devices.forEach { d ->
                    // 键是系统的设备名（/dev/bus/usb/…），插拔、重新排列时行跟着设备走
                    key(d.name) {
                        val isSelected = d.name == selected
                        // 选中的底色过渡过去，不是一下跳过去
                        val background by animateColorAsState(
                            if (isSelected) category.container else colors.track,
                            ToolboxTheme.motion.controlColor(),
                            label = "usb-device",
                        )
                        MotionRow(lookahead) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .pressable(role = Role.RadioButton, onClick = { onSelect(d.name) })
                                    .semantics(mergeDescendants = true) { this.selected = isSelected }
                                    .clip(ToolboxTheme.shapes.row)
                                    .drawBehind { drawRect(background) }
                                    .heightIn(min = ToolboxDimens.MinTouchTarget)
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    TitleFit.breakable(UsbClassify.displayName(d) ?: stringResource(R.string.usb_device_unnamed)),
                                    style = typography.segment,
                                    color = colors.ink,
                                )
                                Text(
                                    stringResource(R.string.usb_vid_pid, UsbVersions.hex4(d.vendorId), UsbVersions.hex4(d.productId)),
                                    style = typography.numericCaption,
                                    color = colors.inkSecondary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ── 描述符 ──

@Composable
private fun classLabel(code: Int): String = UsbClass.of(code)?.let { stringResource(it.label) } ?: stringResource(R.string.usb_class_unknown)

@Composable
private fun DescriptorCard(state: UsbUiState, d: UsbDeviceSnapshot) {
    val details = state.details
    val parsed = details?.descriptors
    val deviceDescriptor = parsed?.device
    val missing = stringResource(R.string.value_missing)
    // 授权后才读得到的项：读完了没有就是「—」
    val afterAuth = when {
        details != null -> missing
        d.hasPermission || state.detailsLoading -> stringResource(R.string.usb_desc_loading)
        else -> stringResource(R.string.usb_desc_after_auth)
    }
    val chip = state.chip
    val rows = buildList {
        add(stringResource(R.string.usb_desc_class) to stringResource(R.string.usb_class_value, UsbVersions.hex2(d.deviceClass), classLabel(d.deviceClass)))
        val primary = UsbClassify.primaryClass(d)
        if (primary != d.deviceClass) add(stringResource(R.string.usb_desc_function) to classLabel(primary))
        add(stringResource(R.string.usb_desc_manufacturer) to (d.manufacturer ?: missing))
        add(stringResource(R.string.usb_desc_product) to (d.product ?: missing))
        add(stringResource(R.string.usb_desc_serial) to (details?.serial ?: afterAuth))
        add(
            stringResource(R.string.usb_desc_device_version) to
                (d.version ?: deviceDescriptor?.let { UsbVersions.device(it.deviceVersion) } ?: missing),
        )
        add(stringResource(R.string.usb_desc_usb_version) to (deviceDescriptor?.let { UsbVersions.usb(it.usbVersion) } ?: afterAuth))
        add(
            stringResource(R.string.usb_desc_ep0) to
                (deviceDescriptor?.let { stringResource(R.string.usb_desc_bytes, ep0Bytes(it)) } ?: afterAuth),
        )
        add(stringResource(R.string.usb_desc_interfaces) to d.interfaceCount.toString())
        add(stringResource(R.string.usb_desc_endpoints) to stringResource(R.string.usb_desc_endpoints_value, d.endpointCount))
        add(
            stringResource(R.string.usb_desc_max_power) to
                (UsbClassify.maxPowerMilliAmps(d, details)?.let { stringResource(R.string.usb_desc_max_power_value, it) } ?: missing),
        )
        d.configurations.firstOrNull()?.let { c ->
            val supply = stringResource(if (c.selfPowered) R.string.usb_desc_self_powered else R.string.usb_desc_bus_powered)
            add(stringResource(R.string.usb_desc_power) to if (c.remoteWakeup) stringResource(R.string.usb_desc_remote_wakeup, supply) else supply)
        }
        if (d.configurations.size > 1) add(stringResource(R.string.usb_desc_configs) to d.configurations.size.toString())
        if (chip != null) {
            val label = stringResource(chip.label)
            add(stringResource(R.string.usb_desc_serial_chip) to if (chip.supported) label else stringResource(R.string.usb_desc_chip_unsupported, label))
        }
        parsed?.let { p ->
            add(
                stringResource(R.string.usb_desc_raw) to when {
                    p.truncated -> stringResource(R.string.usb_desc_raw_truncated, p.byteCount)
                    p.skipped > 0 -> stringResource(R.string.usb_desc_raw_skipped, p.byteCount, p.skipped)
                    else -> stringResource(R.string.usb_desc_bytes, p.byteCount)
                },
            )
        }
    }
    ControlCard(title = stringResource(R.string.usb_desc_title)) {
        Column {
            rows.forEach { (label, value) -> DescriptorRow(label, value) }
        }
    }
}

/** 端点 0 的包长：USB 3 设备写的是 2 的幂次（9 → 512）。 */
private fun ep0Bytes(d: DeviceDescriptor): Int =
    if (d.usbVersion >= 0x0300 && d.maxPacketSize0 in 0..15) 1 shl d.maxPacketSize0 else d.maxPacketSize0

/** 一行：左边项目名、右边值，上面一条浅灰分隔线（稿子的样子）。 */
@Composable
private fun DescriptorRow(label: String, value: String) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind { drawLine(colors.background, Offset(0f, 0f), Offset(size.width, 0f), 2.dp.toPx()) }
            .heightIn(min = 34.dp)
            .padding(vertical = 7.dp)
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = typography.label.copy(fontSize = 13.sp), color = colors.inkSecondary)
        Text(
            TitleFit.breakable(value),
            style = typography.numericLabel,
            color = colors.ink,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun InterfacesCard(d: UsbDeviceSnapshot) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.usb_iface_title)) {
        d.interfaces.forEach { i ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind { drawLine(colors.background, Offset(0f, 0f), Offset(size.width, 0f), 2.dp.toPx()) }
                    .padding(top = 8.dp)
                    .semantics(mergeDescendants = true) { },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    if (i.alternateSetting == 0) {
                        stringResource(R.string.usb_iface_header, i.id)
                    } else {
                        stringResource(R.string.usb_iface_header_alt, i.id, i.alternateSetting)
                    },
                    style = typography.segment,
                    color = colors.ink,
                )
                Text(
                    stringResource(
                        R.string.usb_iface_class,
                        classLabel(i.interfaceClass),
                        UsbVersions.hex2(i.interfaceClass),
                        UsbVersions.hex2(i.interfaceSubclass),
                        UsbVersions.hex2(i.interfaceProtocol),
                    ),
                    style = typography.label,
                    color = colors.inkSecondary,
                )
                i.name?.let { Text(TitleFit.breakable(it), style = typography.label, color = colors.inkSecondary) }
                if (i.endpoints.isEmpty()) {
                    Text(stringResource(R.string.usb_iface_no_endpoints), style = typography.label, color = colors.ink)
                }
                i.endpoints.forEach { ep -> Text(endpointText(ep), style = typography.label, color = colors.ink) }
            }
        }
    }
}

@Composable
private fun endpointText(ep: EndpointDescriptor): String {
    val direction = stringResource(if (ep.isIn) R.string.usb_ep_in else R.string.usb_ep_out)
    val type = stringResource(
        when (ep.type) {
            EndpointType.CONTROL -> R.string.usb_ep_control
            EndpointType.ISOCHRONOUS -> R.string.usb_ep_isochronous
            EndpointType.BULK -> R.string.usb_ep_bulk
            EndpointType.INTERRUPT -> R.string.usb_ep_interrupt
        },
    )
    val address = UsbVersions.hex2(ep.address)
    return if (ep.type == EndpointType.INTERRUPT || ep.type == EndpointType.ISOCHRONOUS) {
        stringResource(R.string.usb_ep_line_interval, address, direction, type, ep.packetSize, ep.interval)
    } else {
        stringResource(R.string.usb_ep_line, address, direction, type, ep.packetSize)
    }
}

// ── 串口终端 ──

private val TerminalText = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 17.sp)

@Composable
private fun TerminalSection(
    state: UsbUiState,
    device: UsbDeviceSnapshot,
    terminal: TerminalUi,
    onSend: (String) -> Unit,
    onCoding: (LineCoding) -> Unit,
    onMode: (TerminalMode) -> Unit,
    onEnding: (LineEnding) -> Unit,
    onClear: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val chip = state.chip
    if (chip == null || !chip.supported) {
        ControlCard(title = stringResource(R.string.usb_term_title)) {
            Text(
                if (chip == null) {
                    stringResource(R.string.usb_term_not_serial)
                } else {
                    stringResource(R.string.usb_term_chip_unsupported, stringResource(chip.label))
                },
                style = typography.note,
                color = colors.ink,
            )
        }
        return
    }
    val settings = state.settings
    val open = state.serial == SerialStatus.Open
    ControlCard(
        title = stringResource(R.string.usb_term_title),
        trailing = { Text(settings.coding.summary, style = typography.label, color = colors.inkSecondary) },
    ) {
        TerminalScreen(terminal.lines, open)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.usb_term_counters, UsbFormat.bytes(terminal.rxBytes), UsbFormat.bytes(terminal.txBytes)),
                style = typography.numericCaption,
                color = colors.inkSecondary,
                modifier = Modifier.weight(1f),
            )
            SmallPillButton(
                text = stringResource(R.string.usb_term_clear),
                onClick = onClear,
                enabled = terminal.lines.isNotEmpty(),
                containerColor = colors.track,
            )
        }
        when {
            !device.hasPermission -> Text(stringResource(R.string.usb_term_need_auth), style = typography.note, color = colors.ink)
            else -> SendRow(settings, open, onSend)
        }
        serialProblem(state.serial)?.let { Text(it, style = typography.note, color = colors.ink) }
    }
    SerialSettingsCard(settings, onCoding, onMode, onEnding)
}

@Composable
private fun serialProblem(status: SerialStatus): String? = when (status) {
    is SerialStatus.Failed -> stringResource(
        when (status.reason) {
            CdcAcmPort.Failure.NO_LAYOUT -> R.string.usb_term_failed_layout
            CdcAcmPort.Failure.OPEN -> R.string.usb_term_failed_open
            CdcAcmPort.Failure.CLAIM -> R.string.usb_term_failed_claim
            CdcAcmPort.Failure.LINE_CODING -> R.string.usb_term_failed_coding
        },
    )
    SerialStatus.Lost -> stringResource(R.string.usb_term_lost)
    else -> null
}

/** 深色的终端画面：最新的一行贴着底边，往上翻能看之前的（最多 500 行）。 */
@Composable
private fun TerminalScreen(lines: List<TerminalLine>, open: Boolean) {
    val colors = ToolboxTheme.colors
    val txColor = Category.POSITION.color.container
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(210.dp)
            .clip(SmoothCornerShape(18.dp))
            .background(colors.inkFill)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        if (lines.isEmpty()) {
            Text(
                stringResource(if (open) R.string.usb_term_empty else R.string.usb_term_closed),
                style = TerminalText,
                color = colors.onViewfinder,
                modifier = Modifier.align(Alignment.BottomStart),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(lines.asReversed(), key = { it.id }) { line ->
                    Text(
                        text = lineText(line),
                        style = TerminalText,
                        color = when (line.kind) {
                            LineKind.RX -> colors.track
                            LineKind.TX -> txColor
                            LineKind.INFO -> colors.onViewfinder
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun lineText(line: TerminalLine): String = when (line.event) {
    null -> line.text
    TerminalEvent.OPENED -> stringResource(R.string.usb_term_event_opened, line.text)
    TerminalEvent.CLOSED -> stringResource(R.string.usb_term_event_closed)
    TerminalEvent.BACKGROUND -> stringResource(R.string.usb_term_event_background)
    TerminalEvent.LOST -> stringResource(R.string.usb_term_event_lost)
    TerminalEvent.CODING_CHANGED -> stringResource(R.string.usb_term_event_coding, line.text)
    TerminalEvent.CODING_REJECTED -> stringResource(R.string.usb_term_event_coding_rejected, line.text)
    TerminalEvent.WRITE_FAILED -> stringResource(R.string.usb_term_event_write_failed)
}

/** 输入框 + 「发送」。十六进制写错时下面说怎么写，按钮不可用；发出去以后清空。 */
@Composable
private fun SendRow(settings: SerialSettings, open: Boolean, onSend: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = rememberTextFieldState()
    val text = field.text.toString()
    val hex = settings.mode == TerminalMode.HEX
    val hexInvalid = hex && text.isNotBlank() && TerminalInput.hex(text) == null
    val canSend = open && if (hex) TerminalInput.hex(text) != null else text.isNotEmpty() || settings.ending != LineEnding.NONE
    val description = stringResource(R.string.usb_term_input_description)
    val send = {
        if (canSend) {
            onSend(text)
            field.clearText()
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 44.dp)
                .border(2.dp, colors.track, SmoothCornerShape(14.dp)),
            contentAlignment = Alignment.CenterStart,
        ) {
            val inset = Modifier.padding(start = 12.dp, end = PasteClearWidth, top = 11.dp, bottom = 11.dp)
            if (field.text.isEmpty()) {
                Text(
                    stringResource(if (hex) R.string.usb_term_input_hex else R.string.usb_term_input_text),
                    style = TerminalText.copy(fontSize = 14.sp),
                    color = colors.inkSecondary,
                    modifier = inset,
                )
            }
            BasicTextField(
                state = field,
                textStyle = TerminalText.copy(fontSize = 14.sp, color = colors.ink),
                lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(colors.ink),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Send),
                onKeyboardAction = { send() },
                modifier = Modifier
                    .fillMaxWidth()
                    .then(inset)
                    .semantics { contentDescription = description },
            )
            PasteClearButton(field, Modifier.align(Alignment.CenterEnd), height = 44.dp, singleLine = true)
        }
        SendButton(enabled = canSend, onClick = send)
    }
    if (hexInvalid) Text(stringResource(R.string.usb_term_hex_invalid), style = typography.label, color = colors.ink)
}

/** 「发送」：深色胶囊，44 高（可点区域 48）。 */
@Composable
private fun SendButton(enabled: Boolean, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    Box(
        modifier = Modifier
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .pressable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.usb_term_send),
            style = ToolboxTheme.typography.pillButton.copy(fontSize = 14.sp, fontWeight = FontWeight.ExtraBold),
            color = if (enabled) colors.onInk else colors.inkSecondary,
            modifier = Modifier
                .clip(ToolboxTheme.shapes.pill)
                .background(if (enabled) colors.inkFill else colors.track)
                .heightIn(min = 44.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun SerialSettingsCard(
    settings: SerialSettings,
    onCoding: (LineCoding) -> Unit,
    onMode: (TerminalMode) -> Unit,
    onEnding: (LineEnding) -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val coding = settings.coding
    ControlCard(title = stringResource(R.string.usb_term_settings)) {
        Text(stringResource(R.string.usb_term_baud), style = typography.label, color = colors.inkSecondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LineCoding.BAUD_RATES.forEach { baud ->
                ChoiceChip(baud.toString(), selected = baud == coding.baudRate, onClick = { onCoding(coding.copy(baudRate = baud)) })
            }
        }
        Text(stringResource(R.string.usb_term_frame), style = typography.label, color = colors.inkSecondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LineCoding.FRAMES.forEach { frame ->
                val selected = frame.dataBits == coding.dataBits && frame.parity == coding.parity && frame.stopBits == coding.stopBits
                ChoiceChip(frame.frameLabel, selected = selected, onClick = { onCoding(frame.copy(baudRate = coding.baudRate)) })
            }
        }
        Text(stringResource(R.string.usb_term_mode), style = typography.label, color = colors.inkSecondary)
        OptionGroup(
            labels = listOf(stringResource(R.string.usb_term_mode_text), stringResource(R.string.usb_term_mode_hex)),
            selectedIndex = settings.mode.ordinal,
            onSelect = { onMode(TerminalMode.entries[it]) },
        )
        if (settings.mode == TerminalMode.TEXT) {
            Text(stringResource(R.string.usb_term_ending), style = typography.label, color = colors.inkSecondary)
            ScrollingOptionGroup(
                labels = listOf(
                    stringResource(R.string.usb_term_ending_none),
                    stringResource(R.string.usb_term_ending_cr),
                    stringResource(R.string.usb_term_ending_lf),
                    stringResource(R.string.usb_term_ending_crlf),
                ),
                selectedIndex = settings.ending.ordinal,
                onSelect = { onEnding(LineEnding.entries[it]) },
            )
        }
    }
}

/** 单选小胶囊（波特率、帧格式）：选中深底白字，没选中浅灰底。可点区域 48 高。 */
@Composable
private fun ChoiceChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    Box(
        modifier = Modifier
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .pressable(role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = ToolboxTheme.typography.pillButton,
            color = if (selected) colors.onInk else colors.ink,
            modifier = Modifier
                .clip(ToolboxTheme.shapes.pill)
                .background(if (selected) colors.inkFill else colors.track)
                .heightIn(min = 38.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

// ── UVC 摄像头 ──

@Composable
private fun CameraSection(
    state: UsbUiState,
    device: UsbDeviceSnapshot,
    status: PreviewStatus,
    permission: PermissionUiState,
    onSelectCamera: (String) -> Unit,
    onPermission: () -> Unit,
    onRetry: () -> Unit,
    preview: @Composable (ExternalCameraInfo, Modifier) -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val camera = state.camera
    if (camera != null && !permission.isReady) {
        PermissionPrompt(
            state = permission,
            rationale = stringResource(R.string.usb_camera_rationale),
            onAction = onPermission,
            containerColor = Category.DEVICE.color.container,
        )
    }
    ControlCard(title = stringResource(R.string.usb_camera_title)) {
        if (camera == null) {
            Text(stringResource(R.string.usb_camera_none), style = typography.note, color = colors.ink)
            if (UsbClassify.isVideo(device)) {
                Text(stringResource(R.string.usb_camera_device_is_video), style = typography.note, color = colors.ink)
            }
            return@ControlCard
        }
        if (state.cameras.size > 1) {
            OptionGroup(
                labels = state.cameras.map { stringResource(R.string.usb_camera_name, it.id) },
                selectedIndex = state.cameras.indexOf(camera),
                onSelect = { onSelectCamera(state.cameras[it].id) },
            )
        }
        if (permission.isReady) {
            val description = stringResource(
                when {
                    !state.previewOn -> R.string.usb_camera_label_off
                    status == PreviewStatus.Streaming -> R.string.usb_camera_label_live
                    else -> R.string.usb_camera_label_opening
                },
            )
            // 画面上只在关着预览时写一句；打开中、有画面时不写字，读屏照样念状态
            CameraViewfinder(
                height = 220.dp,
                label = description.takeIf { !state.previewOn },
                contentDescription = description,
            ) {
                preview(camera, Modifier.matchParentSize())
                if (status != PreviewStatus.Streaming) CameraViewfinderPlaceholder(Modifier.matchParentSize())
            }
        }
        camera.preview?.let { size ->
            Text(
                if (camera.previewFps != null) {
                    stringResource(R.string.usb_camera_mode, size.width, size.height, camera.previewFps)
                } else {
                    stringResource(R.string.usb_camera_mode_no_fps, size.width, size.height)
                },
                style = typography.numericLabel.copy(fontSize = 13.sp),
                color = colors.inkSecondary,
            )
        }
        if (status is PreviewStatus.Failed && state.previewOn) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(
                        when (status.reason) {
                            PreviewFailure.IN_USE -> R.string.usb_camera_failed_in_use
                            PreviewFailure.DISABLED -> R.string.usb_camera_failed_disabled
                            PreviewFailure.DISCONNECTED -> R.string.usb_camera_failed_disconnected
                            PreviewFailure.ERROR -> R.string.usb_camera_failed_error
                        },
                    ),
                    style = typography.note,
                    color = colors.ink,
                    modifier = Modifier.weight(1f),
                )
                SmallPillButton(stringResource(R.string.usb_camera_retry), onClick = onRetry, containerColor = colors.track)
            }
        }
        Text(stringResource(R.string.usb_camera_format_note), style = typography.note, color = colors.inkSecondary)
    }
}

// ── 预览 ──

private val previewSerial = UsbDeviceSnapshot(
    name = "/dev/bus/usb/001/002",
    vendorId = 0x2E8A,
    productId = 0x000A,
    deviceClass = 0xEF,
    deviceSubclass = 0x02,
    deviceProtocol = 0x01,
    manufacturer = "Raspberry Pi",
    product = "Pico",
    version = "1.00",
    configurations = listOf(UsbConfigInfo(1, 250, selfPowered = false, remoteWakeup = true, interfaceCount = 2)),
    interfaces = listOf(
        UsbInterfaceInfo(0, 0, 0x02, 0x02, 0x00, "Board CDC", listOf(EndpointDescriptor(0x81, 0x03, 8, 16))),
        UsbInterfaceInfo(
            1, 0, 0x0A, 0x00, 0x00, null,
            listOf(EndpointDescriptor(0x02, 0x02, 64, 0), EndpointDescriptor(0x82, 0x02, 64, 0)),
        ),
    ),
    hasPermission = true,
)

private val previewCh340 = UsbDeviceSnapshot(
    name = "/dev/bus/usb/001/003",
    vendorId = 0x1A86,
    productId = 0x7523,
    deviceClass = 0xFF,
    deviceSubclass = 0,
    deviceProtocol = 0,
    product = "USB Serial",
    configurations = listOf(UsbConfigInfo(1, 98, selfPowered = false, remoteWakeup = false, interfaceCount = 1)),
    interfaces = listOf(
        UsbInterfaceInfo(
            0, 0, 0xFF, 0x01, 0x02, null,
            listOf(EndpointDescriptor(0x82, 0x02, 32, 0), EndpointDescriptor(0x02, 0x02, 32, 0), EndpointDescriptor(0x81, 0x03, 8, 1)),
        ),
    ),
)

private val previewLines = listOf(
    TerminalLine(0, LineKind.INFO, "115200 · 8N1", TerminalEvent.OPENED),
    TerminalLine(1, LineKind.TX, "> AT␍␊"),
    TerminalLine(2, LineKind.RX, "OK"),
    TerminalLine(3, LineKind.RX, "T=23.41 H=48"),
    TerminalLine(4, LineKind.RX, "T=23.44 H=49"),
)

@Composable
private fun UsbPreviewFrame(state: UsbUiState, terminal: TerminalUi = TerminalUi()) {
    ToolboxTheme(reducedMotion = true) {
        UsbScreen(
            state = state,
            terminal = terminal,
            previewStatus = PreviewStatus.Idle,
            cameraPermission = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Granted),
            onBack = {},
            onSelectDevice = {},
            onTab = {},
            onPrimary = {},
            onDisconnect = {},
            onSend = {},
            onCoding = {},
            onMode = {},
            onEnding = {},
            onClear = {},
            onSelectCamera = {},
            onCameraPermission = {},
            onRetryPreview = {},
        )
    }
}

@Preview(name = "USB · 描述符", widthDp = 390, heightDp = 1500)
@Composable
private fun UsbDescriptorsPreview() = UsbPreviewFrame(
    UsbUiState(loaded = true, devices = listOf(previewSerial, previewCh340), selected = previewSerial.name, details = UsbDetails(serial = "E6614C311B4A2F21")),
)

@Preview(name = "USB · 串口终端", widthDp = 390, heightDp = 1200)
@Composable
private fun UsbTerminalPreview() = UsbPreviewFrame(
    UsbUiState(loaded = true, devices = listOf(previewSerial), selected = previewSerial.name, tab = UsbTab.TERMINAL, serial = SerialStatus.Open),
    TerminalUi(previewLines, rxBytes = 1_286, txBytes = 4),
)

@Preview(name = "USB · 不支持的串口芯片（窄屏大字）", widthDp = 360, heightDp = 900, fontScale = 1.5f)
@Composable
private fun UsbCh340Preview() = UsbPreviewFrame(
    UsbUiState(loaded = true, devices = listOf(previewCh340), selected = previewCh340.name, tab = UsbTab.TERMINAL),
)

@Preview(name = "USB · UVC 摄像头（系统没有外接相机）", widthDp = 390, heightDp = 900)
@Composable
private fun UsbCameraPreview() = UsbPreviewFrame(
    UsbUiState(loaded = true, devices = listOf(previewSerial), selected = previewSerial.name, tab = UsbTab.CAMERA),
)

@Preview(name = "USB · 没有设备", widthDp = 390, heightDp = 844)
@Composable
private fun UsbEmptyPreview() = UsbPreviewFrame(UsbUiState(loaded = true))

@Preview(name = "USB · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun UsbUnsupportedPreview() = UsbPreviewFrame(UsbUiState(hostSupported = false, loaded = true))
