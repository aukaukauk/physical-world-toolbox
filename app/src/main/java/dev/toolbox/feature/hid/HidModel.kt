package dev.toolbox.feature.hid

/*
 * 蓝牙键鼠页的状态和几处纯判断：读数区放什么、状态标签、主按钮、键入进度。单元测试覆盖。
 */

/** 一台配对过的主机。[address] 只用来连接和当列表的键，界面上只显示末两段。 */
data class HidHost(val name: String?, val address: String)

/** 一条三轴读数（陀螺仪 rad/s 或重力 m/s²），时间戳同数据源（`elapsedRealtimeNanos` 基准）。 */
class MotionSample(val x: Float, val y: Float, val z: Float, val timestampNanos: Long)

/** 连上以后的四种用法，顺序同页签。 */
enum class HidTab { PRESENTER, MEDIA, MOUSE, TYPING }

/** 鼠标页签的两种输入，顺序同选项。 */
enum class PointerMode { TOUCHPAD, AIR }

/** 「让新设备搜到本机」的结果。 */
enum class Discoverable { NONE, ON, REFUSED }

/** 一页最多列多少台配对过的设备。 */
const val MAX_HOST_ROWS = 12

/** 请系统「允许被发现」多久（秒）。 */
const val DISCOVERABLE_SECONDS = 120

/** 系统对话框被拒绝时的结果码（`Activity.RESULT_CANCELED`）；允许时结果码是可被发现的秒数。 */
private const val RESULT_CANCELED = 0

/** 「允许被发现」对话框的结果码换成页面上的结果。 */
fun discoverableResult(resultCode: Int): Discoverable =
    if (resultCode == RESULT_CANCELED) Discoverable.REFUSED else Discoverable.ON

/** 配对过的设备按名字排，忽略大小写；没有名字的排在最后，同名的按地址排，顺序稳定。 */
fun sortHosts(hosts: Collection<HidHost>): List<HidHost> = hosts.sortedWith(
    compareBy<HidHost> { it.name == null }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name.orEmpty() }
        .thenBy { it.address },
)

/**
 * 页面的全部状态。
 *
 * @property bluetoothName 本机的蓝牙名，告诉用户在电脑上该选哪一个；读不到时为 null。只显示在本机屏幕上。
 * @property typingText 键入页签里的文字。
 * @property typingSent 这一次已经发出去的字符数。
 * @property typing 正在逐字发送。
 * @property typingSending 这一次按下「发送」时定下的字符数；发送期间进度按它算，不跟着框里的文字变。
 */
data class HidUiState(
    val link: HidLinkState = HidLinkState(),
    val hasGyroscope: Boolean = false,
    val bluetoothName: String? = null,
    val hosts: List<HidHost> = emptyList(),
    val tab: HidTab = HidTab.PRESENTER,
    val pointerMode: PointerMode = PointerMode.TOUCHPAD,
    val speed: PointerSpeed = PointerSpeed.MEDIUM,
    val discoverable: Discoverable = Discoverable.NONE,
    val typingText: String = "",
    val typingSent: Int = 0,
    val typing: Boolean = false,
    val typingSending: Int = 0,
) {
    val phase: HidPhase get() = link.phase

    /** 键入页签里这段文字能发出去的字符数（只算前 [MAX_TYPING_CHARS] 个）；发送期间是这一次实际要发的数。 */
    val typingTotal: Int get() = if (typing) typingSending else typeableCount(typingText.take(MAX_TYPING_CHARS))

    /** 「连到哪台设备」那张卡：等主机或正在连时出现。 */
    val showHosts: Boolean get() = phase == HidPhase.WAITING_HOST || phase == HidPhase.CONNECTING

    /** 列表里的设备，最多 [MAX_HOST_ROWS] 台。 */
    val shownHosts: List<HidHost> get() = hosts.take(MAX_HOST_ROWS)
}

/** 主读数区放什么，按顺序排查。 */
enum class HidPanel { UNSUPPORTED, PROMPT, BLUETOOTH_OFF, MAIN }

/** @param permissionReady 权限闸门放行了（Android 11 及以下恒为真）。 */
fun hidPanel(state: HidUiState, permissionReady: Boolean): HidPanel = when {
    state.phase == HidPhase.UNSUPPORTED -> HidPanel.UNSUPPORTED
    !permissionReady -> HidPanel.PROMPT
    state.phase == HidPhase.BLUETOOTH_OFF -> HidPanel.BLUETOOTH_OFF
    else -> HidPanel.MAIN
}

/** 状态标签的种类。 */
enum class HidChip { IDLE, REGISTERING, WAITING, CONNECTING, CONNECTED, FAILED }

fun hidChip(link: HidLinkState): HidChip = when (link.phase) {
    HidPhase.REGISTERING -> HidChip.REGISTERING
    HidPhase.WAITING_HOST -> HidChip.WAITING
    HidPhase.CONNECTING -> HidChip.CONNECTING
    HidPhase.CONNECTED -> HidChip.CONNECTED
    HidPhase.FAILED -> HidChip.FAILED
    HidPhase.IDLE, HidPhase.BLUETOOTH_OFF, HidPhase.UNSUPPORTED -> HidChip.IDLE
}

/** 读数区那行提示说什么。 */
enum class HidHint { IDLE, REGISTERING, WAITING, CONNECTING, CONNECTED, FAILED_BUSY, FAILED_TIMEOUT }

fun hidHint(link: HidLinkState): HidHint = when (link.phase) {
    HidPhase.REGISTERING -> HidHint.REGISTERING
    HidPhase.WAITING_HOST -> HidHint.WAITING
    HidPhase.CONNECTING -> HidHint.CONNECTING
    HidPhase.CONNECTED -> HidHint.CONNECTED
    HidPhase.FAILED -> if (link.failure == HidFailure.TIMEOUT) HidHint.FAILED_TIMEOUT else HidHint.FAILED_BUSY
    HidPhase.IDLE, HidPhase.BLUETOOTH_OFF, HidPhase.UNSUPPORTED -> HidHint.IDLE
}

/** 主按钮能不能点：注册着总能点「断开」；否则要权限到位、代理到了、没在别的阶段。 */
fun hidToggleEnabled(state: HidUiState, permissionReady: Boolean): Boolean =
    state.link.registered || (permissionReady && state.link.canStart)
