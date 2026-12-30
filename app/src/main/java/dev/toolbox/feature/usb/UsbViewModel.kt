package dev.toolbox.feature.usb

import android.app.PendingIntent
import android.hardware.camera2.CameraManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.int
import dev.toolbox.core.settings.put
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 页面下半部分看哪一块。 */
enum class UsbTab { DESCRIPTORS, TERMINAL, CAMERA }

sealed interface SerialStatus {
    data object Closed : SerialStatus
    data object Opening : SerialStatus
    data object Open : SerialStatus
    data class Failed(val reason: CdcAcmPort.Failure) : SerialStatus

    /** 开着的时候设备被拔掉或读取出错，已经关了。 */
    data object Lost : SerialStatus
}

/** 串口设置：线路编码、收到的数据怎么显示、文本发送时加什么行尾。 */
data class SerialSettings(
    val coding: LineCoding = LineCoding(),
    val mode: TerminalMode = TerminalMode.TEXT,
    val ending: LineEnding = LineEnding.CRLF,
)

/**
 * 终端画面：行和这次打开以来收发的字节数。
 *
 * @property cleared 点过几次「清屏」；设备自己发的清屏码不算。
 */
data class TerminalUi(
    val lines: List<TerminalLine> = emptyList(),
    val rxBytes: Long = 0,
    val txBytes: Long = 0,
    val cleared: Int = 0,
)

/** 底部主按钮现在是什么。没有能做的事时没有按钮。 */
enum class UsbPrimary { AUTHORIZE, OPEN_SERIAL, OPENING_SERIAL, CLOSE_SERIAL, OPEN_PREVIEW, CLOSE_PREVIEW }

/**
 * USB 页面的状态（纯数据）。
 *
 * @property hostSupported 系统声明了 USB 主机功能（并且拿得到 UsbManager）。
 * @property loaded 第一次列设备做完了；之前不显示「没有设备」。
 * @property selected 选中设备的路径（[UsbDeviceSnapshot.name]）。
 * @property details 选中设备授权后读到的信息；没授权、还没读完时为 null。
 * @property permissionDenied 刚才对选中设备的授权申请被拒绝了。
 * @property selectedCamera 选中的外接相机；null 时用第一个。
 * @property tab 上次选的那一栏；这台设备没有时看 [shownTab]。
 * @property previewOn 用户打开了预览（实际是否在出画面看预览会话的状态）。
 */
data class UsbUiState(
    val hostSupported: Boolean = true,
    val loaded: Boolean = false,
    val devices: List<UsbDeviceSnapshot> = emptyList(),
    val selected: String? = null,
    val details: UsbDetails? = null,
    val detailsLoading: Boolean = false,
    val permissionDenied: Boolean = false,
    val tab: UsbTab = UsbTab.DESCRIPTORS,
    val serial: SerialStatus = SerialStatus.Closed,
    val settings: SerialSettings = SerialSettings(),
    val cameras: List<ExternalCameraInfo> = emptyList(),
    val selectedCamera: String? = null,
    val previewOn: Boolean = false,
) {
    val device: UsbDeviceSnapshot? get() = devices.firstOrNull { it.name == selected }

    val chip: SerialChip? get() = device?.let { SerialChips.identify(it.vendorId, it.productId, it.interfaces) }

    val camera: ExternalCameraInfo? get() = cameras.firstOrNull { it.id == selectedCamera } ?: cameras.firstOrNull()

    /** 这台设备有哪几栏：像串口的才有「串口」，有视频接口或系统列出了外接相机才有「摄像头」。 */
    val tabs: List<UsbTab>
        get() = buildList {
            val d = device ?: return@buildList
            add(UsbTab.DESCRIPTORS)
            if (chip != null) add(UsbTab.TERMINAL)
            if (UsbClassify.isVideo(d) || cameras.isNotEmpty()) add(UsbTab.CAMERA)
        }

    /** 现在显示的那一栏。 */
    val shownTab: UsbTab get() = tab.takeIf { it in tabs } ?: UsbTab.DESCRIPTORS

    val primary: UsbPrimary?
        get() = when {
            device == null -> null
            shownTab == UsbTab.CAMERA -> when {
                cameras.isEmpty() -> null
                previewOn -> UsbPrimary.CLOSE_PREVIEW
                else -> UsbPrimary.OPEN_PREVIEW
            }
            serial == SerialStatus.Open -> UsbPrimary.CLOSE_SERIAL
            serial == SerialStatus.Opening -> UsbPrimary.OPENING_SERIAL
            device?.hasPermission != true -> UsbPrimary.AUTHORIZE
            else -> UsbPrimary.OPEN_SERIAL.takeIf { chip == SerialChip.CDC_ACM }
        }
}

/**
 * USB 页面。
 *
 * - 设备列表：进入页面、插拔广播、授权结果、回到前台时重新列。
 * - 授权：系统按设备弹窗；页面给 PendingIntent（要 Context，由页面建），这里调 `requestPermission`。
 * - 描述符：授权后打开一次连接读原始描述符和序列号，按设备缓存，拔掉就丢。
 * - 串口：只支持 CDC-ACM（[CdcAcmPort]）。读线程收到的数据进终端缓冲，每 [PUMP_MILLIS] 毫秒发布一次画面，
 *   数据再快界面也不会被淹没。退到后台、换设备、离开页面时关掉；不自动重开（重开会再拉一次 DTR，有些开发板因此复位）。
 * - 外接相机：只列出来；预览的打开关闭跟着页面组合和前后台走（[ExternalCameraPreview]），这里只记用户要不要看。
 *
 * @param usb 系统的 [UsbManager]；没有 USB 主机功能时为 null。
 * @param cameraManager 系统的 [CameraManager]，列外接相机用。
 */
class UsbViewModel(
    private val usb: UsbManager?,
    private val cameraManager: CameraManager?,
    hostSupported: Boolean,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private val _state = MutableStateFlow(UsbUiState(hostSupported = hostSupported && usb != null, settings = savedSettings()))
    val state: StateFlow<UsbUiState> = _state.asStateFlow()

    private val _terminal = MutableStateFlow(TerminalUi())

    /** 终端画面，单独一条流：收数据时只有终端重组。 */
    val terminal: StateFlow<TerminalUi> = _terminal.asStateFlow()

    private var devices: Map<String, UsbDevice> = emptyMap()
    private val detailsCache = mutableMapOf<String, UsbDetails>()
    private var refreshJob: Job? = null
    private var detailsJob: Job? = null
    private var camerasJob: Job? = null

    // ── 串口 ──
    private var port: CdcAcmPort? = null
    private var portDevice: String? = null
    private var wantOpen = false
    private var openJob: Job? = null
    private var pumpJob: Job? = null
    private val bufferLock = Any()
    private val buffer = TerminalBuffer(MAX_LINES)

    @Volatile
    private var receiveMode = _state.value.settings.mode

    /** 收到了还没画出来的数据：读线程放一个进去，[startPump] 取走。 */
    private val arrived = Channel<Unit>(Channel.CONFLATED)
    private val rxBytes = AtomicLong()
    private val txBytes = AtomicLong()

    init {
        refresh()
        refreshCameras()
    }

    // ── 设备列表 ──

    fun refresh() {
        val m = usb ?: run {
            _state.update { it.copy(loaded = true) }
            return
        }
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val found = withContext(Dispatchers.IO) { UsbHost.devices(m).map { it to UsbHost.snapshot(m, it) } }
            devices = found.associate { (device, snapshot) -> snapshot.name to device }
            detailsCache.keys.retainAll(devices.keys)
            if (portDevice != null && portDevice !in devices) closePort(TerminalEvent.LOST, SerialStatus.Lost)
            val snapshots = found.map { it.second }
            _state.update { s ->
                val keep = s.selected?.takeIf { name -> snapshots.any { it.name == name } }
                val selected = keep ?: snapshots.firstOrNull()?.name
                s.copy(
                    loaded = true,
                    devices = snapshots,
                    selected = selected,
                    details = selected?.let(detailsCache::get),
                    permissionDenied = s.permissionDenied && keep != null,
                )
            }
            Log.i(TAG, "devices: ${snapshots.size}")
            loadDetailsIfNeeded()
        }
    }

    fun select(name: String) {
        if (_state.value.selected == name || devices[name] == null) return
        closePort(TerminalEvent.CLOSED, SerialStatus.Closed)
        _state.update {
            it.copy(selected = name, details = detailsCache[name], detailsLoading = false, permissionDenied = false, previewOn = false)
        }
        loadDetailsIfNeeded()
    }

    fun setTab(tab: UsbTab) = _state.update { it.copy(tab = tab) }

    /** 弹系统的授权窗。结果从广播回来（[onPermissionResult]）。 */
    fun requestPermission(intent: PendingIntent) {
        val m = usb ?: return
        val device = _state.value.selected?.let(devices::get) ?: return
        _state.update { it.copy(permissionDenied = false) }
        runCatching { m.requestPermission(device, intent) }.onFailure { Log.w(TAG, "requestPermission failed", it) }
    }

    fun onPermissionResult(deviceName: String?, granted: Boolean) {
        Log.i(TAG, "permission ${if (granted) "granted" else "denied"}")
        if (!granted && (deviceName == null || deviceName == _state.value.selected)) {
            _state.update { it.copy(permissionDenied = true) }
        }
        refresh()
    }

    private fun loadDetailsIfNeeded() {
        val m = usb ?: return
        val snapshot = _state.value.device ?: return
        val name = snapshot.name
        if (!snapshot.hasPermission || detailsCache.containsKey(name)) return
        val device = devices[name] ?: return
        if (detailsJob?.isActive == true) return
        _state.update { it.copy(detailsLoading = true) }
        detailsJob = viewModelScope.launch {
            val details = withContext(Dispatchers.IO) { UsbHost.readDetails(m, device) } ?: UsbDetails()
            detailsCache[name] = details
            _state.update { if (it.selected == name) it.copy(details = details, detailsLoading = false) else it.copy(detailsLoading = false) }
            // 读的时候用户换了设备：接着读新选中的
            if (_state.value.selected != name) loadDetailsIfNeeded()
        }
    }

    // ── 串口 ──

    /** 打开串口。从「设备」那一栏点的，顺便切到终端。 */
    fun openSerial() {
        val m = usb ?: return
        val s = _state.value
        val name = s.selected ?: return
        val device = devices[name] ?: return
        if (port != null || openJob?.isActive == true || s.chip != SerialChip.CDC_ACM) return
        wantOpen = true
        val coding = s.settings.coding
        _state.update { it.copy(serial = SerialStatus.Opening, tab = UsbTab.TERMINAL) }
        openJob = viewModelScope.launch(Dispatchers.IO) {
            val result = CdcAcmPort.open(m, device, coding)
            // 不可取消：打开了就一定要么交给页面、要么关掉，不能丢在半路
            withContext(Dispatchers.Main.immediate + NonCancellable) { onOpenResult(name, coding, result) }
        }
    }

    private fun onOpenResult(name: String, coding: LineCoding, result: CdcAcmPort.OpenResult) {
        when (result) {
            is CdcAcmPort.OpenResult.Opened -> {
                val p = result.port
                if (!wantOpen || _state.value.selected != name || devices[name] == null) {
                    closeInBackground(p)
                    return
                }
                port = p
                portDevice = name
                rxBytes.set(0)
                txBytes.set(0)
                p.start(onData = ::onData, onError = { onPortError(p) })
                log(TerminalEvent.OPENED, coding.summary)
                _state.update { it.copy(serial = SerialStatus.Open) }
                startPump()
            }
            is CdcAcmPort.OpenResult.Failed -> {
                Log.w(TAG, "open failed: ${result.reason}")
                if (wantOpen) _state.update { it.copy(serial = SerialStatus.Failed(result.reason)) }
                wantOpen = false
            }
        }
    }

    fun closeSerial() = closePort(TerminalEvent.CLOSED, SerialStatus.Closed)

    /** 页面退到后台：串口关掉（预览由预览会话自己按前后台开关）。 */
    fun onBackground() {
        if (port != null || wantOpen) closePort(TerminalEvent.BACKGROUND, SerialStatus.Closed)
    }

    /** 发送。十六进制写错了、文本模式什么都没有（也没有行尾）时不发。 */
    fun send(text: String) {
        val p = port ?: return
        val settings = _state.value.settings
        val bytes = when (settings.mode) {
            TerminalMode.TEXT -> TerminalInput.text(text, settings.ending)
            TerminalMode.HEX -> TerminalInput.hex(text)
        } ?: return
        if (bytes.isEmpty()) return
        synchronized(bufferLock) { buffer.sent(TerminalInput.display(bytes, settings.mode, text, settings.ending)) }
        publish()
        viewModelScope.launch {
            val n = withContext(Dispatchers.IO) { p.write(bytes) }
            when {
                n >= 0 -> txBytes.addAndGet(n.toLong())
                // 发到一半关掉了、拔了线的，前面已经写过「已关闭」，不再写一行「写入失败」
                port === p -> log(TerminalEvent.WRITE_FAILED)
            }
            publish()
        }
    }

    /** 上次用的串口参数。拼不出合法的线路编码时用默认的。 */
    private fun savedSettings(): SerialSettings {
        val d = SerialSettings()
        val coding = runCatching {
            LineCoding(
                baudRate = options.int(OptionKey.BAUD_RATE, d.coding.baudRate, 1..Int.MAX_VALUE),
                dataBits = options.int(OptionKey.DATA_BITS, d.coding.dataBits, 1..Int.MAX_VALUE),
                parity = options.choice(OptionKey.PARITY, d.coding.parity),
                stopBits = options.choice(OptionKey.STOP_BITS, d.coding.stopBits),
            )
        }.getOrDefault(d.coding)
        return SerialSettings(coding, options.choice(OptionKey.MODE, d.mode), options.choice(OptionKey.ENDING, d.ending))
    }

    fun setCoding(coding: LineCoding) {
        if (coding == _state.value.settings.coding) return
        options.put(OptionKey.BAUD_RATE, coding.baudRate)
        options.put(OptionKey.DATA_BITS, coding.dataBits)
        options.put(OptionKey.PARITY, coding.parity)
        options.put(OptionKey.STOP_BITS, coding.stopBits)
        _state.update { it.copy(settings = it.settings.copy(coding = coding)) }
        val p = port ?: return
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { p.setLineCoding(coding) }
            if (port === p) log(if (ok) TerminalEvent.CODING_CHANGED else TerminalEvent.CODING_REJECTED, coding.summary)
        }
    }

    fun setMode(mode: TerminalMode) {
        receiveMode = mode
        options.put(OptionKey.MODE, mode)
        _state.update { it.copy(settings = it.settings.copy(mode = mode)) }
    }

    fun setEnding(ending: LineEnding) {
        _state.update { it.copy(settings = it.settings.copy(ending = ending)) }
        options.put(OptionKey.ENDING, ending)
    }

    private var cleared = 0

    fun clearTerminal() {
        synchronized(bufferLock) { buffer.clear() }
        cleared++
        publish()
    }

    /** 读线程上调用。 */
    private fun onData(bytes: ByteArray) {
        synchronized(bufferLock) { buffer.receive(bytes, receiveMode) }
        rxBytes.addAndGet(bytes.size.toLong())
        arrived.trySend(Unit)
    }

    /** 读线程上调用：设备拔掉或读出错。 */
    private fun onPortError(p: CdcAcmPort) {
        viewModelScope.launch {
            if (port === p) closePort(TerminalEvent.LOST, SerialStatus.Lost)
        }
    }

    private fun closePort(event: TerminalEvent, status: SerialStatus) {
        val wasActive = port != null || wantOpen
        wantOpen = false
        val p = port
        port = null
        portDevice = null
        pumpJob?.cancel()
        pumpJob = null
        if (p != null) {
            closeInBackground(p)
            log(event)
        }
        if (wasActive || _state.value.serial !is SerialStatus.Closed) _state.update { it.copy(serial = status) }
    }

    /** 关串口要等读线程停下（最多几百毫秒），不在主线程上等。 */
    private fun closeInBackground(p: CdcAcmPort) {
        Thread({ p.close() }, "usb-serial-close").start()
    }

    /** 每 [PUMP_MILLIS] 毫秒一个时刻，收到过东西的才发布一次；串口开着没数据时一直睡着，不每秒醒二十次来看。 */
    private fun startPump() {
        pumpJob?.cancel()
        pumpJob = viewModelScope.launch {
            val started = SystemClock.elapsedRealtime()
            while (true) {
                arrived.receive()
                delay(PUMP_MILLIS - (SystemClock.elapsedRealtime() - started) % PUMP_MILLIS)
                publish()
            }
        }
    }

    private fun log(event: TerminalEvent, detail: String = "") {
        synchronized(bufferLock) { buffer.info(event, detail) }
        publish()
    }

    private fun publish() {
        val lines = synchronized(bufferLock) { buffer.snapshot() }
        _terminal.value = TerminalUi(lines, rxBytes.get(), txBytes.get(), cleared)
    }

    // ── 外接相机 ──

    /** 重新列外接相机。相机增减的回调会连着来好几次，合并成一次。 */
    fun refreshCameras() {
        val m = cameraManager ?: return
        camerasJob?.cancel()
        camerasJob = viewModelScope.launch {
            delay(CAMERA_DEBOUNCE_MILLIS)
            val cameras = withContext(Dispatchers.IO) { ExternalCameras.list(m) }
            _state.update { s ->
                val keep = s.selectedCamera?.takeIf { id -> cameras.any { it.id == id } }
                s.copy(cameras = cameras, selectedCamera = keep, previewOn = s.previewOn && cameras.isNotEmpty())
            }
        }
    }

    fun selectCamera(id: String) = _state.update { it.copy(selectedCamera = id) }

    fun setPreview(on: Boolean) = _state.update { it.copy(previewOn = on && it.cameras.isNotEmpty()) }

    override fun onCleared() {
        wantOpen = false
        port?.let(::closeInBackground)
        port = null
    }

    private companion object {
        const val TAG = "UsbTool"
        const val MAX_LINES = 500
        const val PUMP_MILLIS = 50L
        const val CAMERA_DEBOUNCE_MILLIS = 300L
    }
}
