package dev.toolbox.feature.doppler

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.source.audio.MicFailure

/**
 * 页签：听另一台手机（双机）、本机放本机听手的反射（单机）、自己当声源。顺序就是页签的顺序（`doppler_modes`）。
 */
enum class DopplerMode { LISTEN, REFLECT, EMIT }

/** 主读数区左上角的状态。[WEAK] 只在单机：本机收发的载波太弱。 */
enum class DopplerPhase { IDLE, SEARCHING, ZEROING, TRACKING, LOST, EMITTING, WEAK }

/** 用户设定：页签、载波档、发声电平。 */
data class DopplerSettings(
    val mode: DopplerMode = DopplerMode.LISTEN,
    val carrierIndex: Int = DopplerMath.DEFAULT_CARRIER,
    val levelDb: Int = DopplerMath.DEFAULT_LEVEL_DB,
)

/**
 * 听的那一路的状态。
 *
 * @property listening 正在听（麦克风开着）。
 * @property readout 最近一次的读数；停下后保留，大读数停在最后的值。
 * @property failure 麦克风打不开或中途断了。
 * @property mode 这份读数是哪个页签测的：双机和单机的读数意思不同，换了页签就不显示另一格的。
 */
data class DopplerListen(
    val listening: Boolean = false,
    val readout: DopplerReadout? = null,
    val failure: MicFailure? = null,
    val mode: DopplerMode = DopplerMode.LISTEN,
)

/** 说明里一句话要填什么：载波的名字（「18 kHz」）、频移的数。 */
enum class NoteArg { NONE, CARRIER, SHIFT }

/** 说明里的一句话：资源 id 加上要填的参数。 */
data class NoteLine(@StringRes val res: Int, val arg: NoteArg = NoteArg.NONE)

/** 说明换了「种类」才过渡；同一种里的文字（频移）直接更新。 */
enum class NoteKind {
    IDLE_LISTEN, IDLE_EMIT, NO_SIGNAL, SEARCHING, ZEROING, ZEROING_SLOW, TRACKING, LOST, EMITTING,
    IDLE_REFLECT, SELF_TEST, WEAK, REFLECT_ZEROING, REFLECT_ZEROING_SLOW, REFLECT_TRACKING, CLIPPED,
}

/**
 * 主读数区下面那段说明：一句粗体、下面几句小字（拼在一起）。[NoteKind.NO_SIGNAL] 时页面用声学秒表那一句（`noSignalNoteText`），
 * [title] 不用。
 */
data class DopplerNote(val kind: NoteKind, val title: NoteLine, val details: List<NoteLine> = emptyList())

/**
 * 多普勒测速的界面状态（纯数据）。
 *
 * @property available 本机有麦克风。
 * @property hasSpeaker 本机有扬声器：没有时「单机」「当声源」两格不能点。
 * @property emitting 扬声器正在发声（当声源，或单机模式里放的载波）。
 * @property route 声音从哪里出来：在放时是实际路由，没在放时是系统给媒体声音选的设备。
 * @property stopReason 发声不是用户自己停的原因（拔耳机、被抢焦点、打不开）。
 * @property speakerNearUltrasound 系统声明了扬声器能放近超声（参考信息，不参与判定）。
 * @property micNearUltrasound 系统声明了麦克风能收近超声（参考信息，不参与判定）。
 */
data class DopplerUiState(
    val settings: DopplerSettings = DopplerSettings(),
    val listen: DopplerListen = DopplerListen(),
    val emitting: Boolean = false,
    val available: Boolean = true,
    val hasSpeaker: Boolean = true,
    val route: OutputRoute = OutputRoute.SPEAKER,
    val stopReason: StopReason? = null,
    val speakerNearUltrasound: Boolean = false,
    val micNearUltrasound: Boolean = false,
) {
    val mode: DopplerMode get() = settings.mode
    val carrierHz: Double get() = DopplerMath.carrierHz(settings.carrierIndex)
    val nearUltrasound: Boolean get() = DopplerMath.isNearUltrasound(settings.carrierIndex)

    /** 当前页签要用麦克风（双机、单机）。 */
    val listensHere: Boolean get() = mode != DopplerMode.EMIT

    /** 开始 / 停止按钮这时是「停止」。 */
    val running: Boolean get() = listen.listening || emitting

    /** 在听（双机或单机）。整个界面这时不出触感：马达那一下会混进录音。 */
    val measuring: Boolean get() = listen.listening

    /** 当声源那一格在发声：和音调发生器一样给开关触感（单机放的载波不算，那时在听）。 */
    val emitToggle: Boolean get() = emitting && mode == DopplerMode.EMIT

    /** 上次听的读数和曲线是这个页签测的：只在这时显示，别的页签留下的不算（当声源那一格从来不是）。 */
    val measuredHere: Boolean get() = listen.mode == mode

    /** 这个页签测出来的读数；别的页签留下的不算。 */
    val readout: DopplerReadout? get() = listen.readout?.takeIf { measuredHere }

    /** 曲线卡空着时那句话：当声源这一格不测速，曲线在听的那台上。 */
    @get:StringRes
    val trendEmptyText: Int
        get() = if (mode == DopplerMode.EMIT) R.string.doppler_trend_empty_emit else R.string.doppler_trend_empty

    val phase: DopplerPhase
        get() = when {
            listen.listening -> readout?.phase ?: DopplerPhase.SEARCHING
            emitting && mode == DopplerMode.EMIT -> DopplerPhase.EMITTING
            else -> DopplerPhase.IDLE
        }

    /** 主读数区要换成出错面板的麦克风错误：只属于听的两格，当声源用不着麦克风。 */
    val micFailure: MicFailure? get() = listen.failure.takeIf { listensHere }

    /** 「重新校零」只在听的时候能点。 */
    val canRezero: Boolean get() = listen.listening && listensHere

    /** 页签里不能点的格：没有扬声器时单机和当声源都做不了。 */
    val disabledModes: Set<Int>
        get() = if (hasSpeaker) emptySet() else setOf(DopplerMode.REFLECT.ordinal, DopplerMode.EMIT.ordinal)

    /** 本机发声时声音走耳机、蓝牙：当声源时另一台可能听不到，单机时本机麦克风听不到。 */
    val warnExternal: Boolean get() = route.external && mode != DopplerMode.LISTEN

    val canLevelDown: Boolean get() = settings.levelDb > AudioLevel.MIN_DB
    val canLevelUp: Boolean get() = settings.levelDb < AudioLevel.MAX_DB

    /** 削波提示（只在听的时候）。 */
    val clipping: Boolean get() = listen.listening && listen.readout?.clipping == true

    /** 大读数：听的时候是速度（停下后保留最后的值），当声源时是千赫数。没有读数为 null。 */
    val heroValue: String?
        get() = if (mode == DopplerMode.EMIT) DopplerMath.formatKhz(carrierHz) else DopplerMath.formatSpeed(readout?.velocity)

    /** 「最快靠近」「最快离开」「载波电平」三格的数字（单位由页面从资源拼上）；当声源时都没有。 */
    val maxApproachText: String? get() = readout?.takeIf { listensHere }?.maxApproach.let(DopplerMath::formatSpeed)
    val maxRecedeText: String? get() = readout?.takeIf { listensHere }?.maxRecede.let(DopplerMath::formatSpeed)

    /** 载波电平：双机是听到的最强谱线，单机是本机扬声器直接传到麦克风的载波（这台手机行不行的直接证据）。 */
    val levelText: String? get() = readout?.takeIf { listensHere && listen.listening }?.level.let(DopplerMath::formatDbfs)

    /** 状态标签。 */
    @get:StringRes
    val statusLabel: Int
        get() = when (phase) {
            DopplerPhase.IDLE -> if (listensHere && readout?.velocity != null) R.string.doppler_status_stopped else R.string.doppler_status_idle
            DopplerPhase.SEARCHING -> if (mode == DopplerMode.REFLECT) R.string.doppler_status_self_test else R.string.doppler_status_searching
            DopplerPhase.WEAK -> if (mode == DopplerMode.REFLECT) R.string.doppler_status_weak else R.string.doppler_status_searching
            DopplerPhase.ZEROING -> R.string.doppler_status_zeroing
            DopplerPhase.TRACKING -> if (mode == DopplerMode.REFLECT) directionLabel(readout?.direction) else R.string.doppler_status_tracking
            DopplerPhase.LOST -> R.string.doppler_status_lost
            DopplerPhase.EMITTING -> R.string.doppler_status_emitting
        }

    /**
     * 主读数区下面那段说明。近超声声明只在双机「找声源」（麦克风）、「发声中」（扬声器）和单机「太弱」（两句都有）三处，
     * 且只在 18 / 20 kHz 档出现。
     */
    val note: DopplerNote
        get() = if (mode == DopplerMode.REFLECT) reflectNote else listenOrEmitNote

    private val listenOrEmitNote: DopplerNote
        get() = when (phase) {
            DopplerPhase.IDLE -> if (mode == DopplerMode.EMIT) {
                DopplerNote(NoteKind.IDLE_EMIT, NoteLine(R.string.doppler_hint_idle_emit))
            } else {
                DopplerNote(NoteKind.IDLE_LISTEN, NoteLine(R.string.doppler_hint_idle_listen))
            }
            DopplerPhase.SEARCHING, DopplerPhase.WEAK -> if (readout?.noSignal == true) {
                DopplerNote(NoteKind.NO_SIGNAL, NoteLine(R.string.doppler_searching, NoteArg.CARRIER))
            } else {
                val details = buildList {
                    add(NoteLine(R.string.doppler_searching_hint))
                    if (nearUltrasound) {
                        add(NoteLine(R.string.doppler_searching_high))
                        add(NoteLine(if (micNearUltrasound) R.string.doppler_mic_declared else R.string.doppler_mic_undeclared))
                    }
                }
                DopplerNote(NoteKind.SEARCHING, NoteLine(R.string.doppler_searching, NoteArg.CARRIER), details)
            }
            DopplerPhase.ZEROING -> if (readout?.zeroingSlow == true) {
                DopplerNote(NoteKind.ZEROING_SLOW, NoteLine(R.string.doppler_zeroing), listOf(NoteLine(R.string.doppler_zeroing_slow)))
            } else {
                DopplerNote(NoteKind.ZEROING, NoteLine(R.string.doppler_zeroing), listOf(NoteLine(R.string.doppler_zeroing_hint)))
            }
            DopplerPhase.TRACKING -> DopplerNote(
                NoteKind.TRACKING,
                NoteLine(R.string.doppler_tracking),
                listOf(NoteLine(R.string.doppler_tracking_shift, NoteArg.SHIFT)),
            )
            DopplerPhase.LOST -> DopplerNote(NoteKind.LOST, NoteLine(R.string.doppler_lost))
            DopplerPhase.EMITTING -> DopplerNote(
                NoteKind.EMITTING,
                NoteLine(R.string.doppler_emitting, NoteArg.CARRIER),
                if (nearUltrasound) {
                    listOf(NoteLine(if (speakerNearUltrasound) R.string.doppler_speaker_declared else R.string.doppler_speaker_undeclared))
                } else {
                    emptyList()
                },
            )
        }

    /** 单机模式的说明。削波时先说削波：读数在这时不可信。 */
    private val reflectNote: DopplerNote
        get() = when {
            listen.listening && readout?.clipping == true -> DopplerNote(NoteKind.CLIPPED, NoteLine(R.string.doppler_clipped))
            // 数字静音（麦克风被关掉、被占着）时说「太弱」是误导，和双机一样换成「没有收到声音信号」
            (phase == DopplerPhase.SEARCHING || phase == DopplerPhase.WEAK) && readout?.noSignal == true ->
                DopplerNote(NoteKind.NO_SIGNAL, NoteLine(R.string.doppler_self_test, NoteArg.CARRIER))
            else -> when (phase) {
                DopplerPhase.IDLE -> DopplerNote(NoteKind.IDLE_REFLECT, NoteLine(R.string.doppler_hint_idle_reflect))
                DopplerPhase.WEAK -> {
                    val details = buildList {
                        add(NoteLine(if (nearUltrasound) R.string.doppler_weak_hint else R.string.doppler_weak_hint_low))
                        if (nearUltrasound) {
                            add(NoteLine(if (speakerNearUltrasound) R.string.doppler_speaker_declared else R.string.doppler_speaker_undeclared))
                            add(NoteLine(if (micNearUltrasound) R.string.doppler_mic_declared else R.string.doppler_mic_undeclared))
                        }
                    }
                    DopplerNote(NoteKind.WEAK, NoteLine(R.string.doppler_weak, NoteArg.CARRIER), details)
                }
                DopplerPhase.ZEROING -> if (readout?.zeroingSlow == true) {
                    DopplerNote(
                        NoteKind.REFLECT_ZEROING_SLOW,
                        NoteLine(R.string.doppler_reflect_zeroing),
                        listOf(NoteLine(R.string.doppler_reflect_zeroing_slow)),
                    )
                } else {
                    DopplerNote(NoteKind.REFLECT_ZEROING, NoteLine(R.string.doppler_reflect_zeroing))
                }
                DopplerPhase.TRACKING, DopplerPhase.LOST -> DopplerNote(
                    NoteKind.REFLECT_TRACKING,
                    NoteLine(R.string.doppler_reflect_tracking),
                    listOf(NoteLine(R.string.doppler_reflect_tracking_hint)),
                )
                // 自检中；单机不会出现「发声中」，按自检算
                DopplerPhase.SEARCHING, DopplerPhase.EMITTING ->
                    DopplerNote(NoteKind.SELF_TEST, NoteLine(R.string.doppler_self_test, NoteArg.CARRIER))
            }
        }
}

/** 单机测速中的状态标签：按手的动向。 */
@StringRes
private fun directionLabel(direction: GestureDirection?): Int = when (direction) {
    GestureDirection.APPROACH -> R.string.doppler_status_approach
    GestureDirection.RECEDE -> R.string.doppler_status_recede
    GestureDirection.MOVING -> R.string.doppler_status_moving
    GestureDirection.STILL, null -> R.string.doppler_status_still
}
