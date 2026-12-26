package dev.toolbox.feature.satpass

import dev.toolbox.core.measure.AngleMath
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.feature.attitude.Attitude
import dev.toolbox.feature.attitude.AttitudeMath
import dev.toolbox.ui.haptics.HapticKind

/** 位置从哪来、到了没有。 */
internal sealed interface PlaceState {
    /** 还没开始拿（没有权限、定位开关关着，或者页面还没展开）。 */
    data object Waiting : PlaceState

    data object Locating : PlaceState

    data class Located(val latitude: Double, val longitude: Double) : PlaceState

    /** 定位没有返回结果（超时、没有可用的定位方式）。 */
    data object Unavailable : PlaceState
}

/**
 * 手里的根数。
 *
 * @property loaded 已经从磁盘读过（读之前不说「还没有根数」，免得一闪）。
 * @property all 全部（已截到上限），原文顺序。
 * @property selected 选中的那颗的编号；为 null 或不在 [all] 里时用 [SatPassModel.choices] 的第一颗。
 * @property downloadedAt 上次下载成功的时刻；没下载过为 null。
 * @property fetch 下载进行到哪了。和根数放在一起换，不会有一瞬间「下载完了、根数还没到」。
 */
internal data class ElementSet(
    val loaded: Boolean = false,
    val all: List<Tle> = emptyList(),
    val selected: Int? = null,
    val downloadedAt: Long? = null,
    val fetch: Fetch = Fetch.Idle,
) {
    val choices: List<Tle> get() = SatPassModel.choices(all)

    val current: Tle? get() = all.firstOrNull { it.catalogNumber == selected } ?: choices.firstOrNull()
}

/** 一颗卫星对当前位置的预报。 */
internal sealed interface Forecast {
    /** 还没有根数或位置。 */
    data object None : Forecast

    data object Computing : Forecast

    /** 周期太长（要深空摄动），不支持。 */
    data object Unsupported : Forecast

    /** 根数太旧（或历元在很远的将来），算出来没有意义。 */
    data object Expired : Forecast

    data class Ready(val passes: List<SatPass>, val predictor: PassPredictor) : Forecast
}

/** 下载轨道数据进行到哪了。 */
internal sealed interface Fetch {
    /** 没在下载；上一次（有的话）是成功的。 */
    data object Idle : Fetch

    data object Running : Fetch

    data class Failed(val reason: DownloadFailure) : Fetch
}

/** 下载、粘贴、导入、复制网址的结果，写在轨道数据卡里。 */
internal sealed interface ImportNotice {
    /**
     * 读到了。
     *
     * @property skipped 有问题被跳过的组数；[problem] 是其中第一个。
     * @property truncated 文件太大，只读了前面一部分。
     */
    data class Loaded(
        val count: Int,
        val dropped: Int,
        val skipped: Int,
        val problem: TleProblem?,
        val truncated: Boolean,
    ) : ImportNotice {
        /** 全部读进来了，没有什么要告诉用户的。 */
        val clean: Boolean get() = dropped == 0 && skipped == 0 && !truncated
    }

    /** 一颗也没读出来；手里原来的根数不动。 */
    data class Failed(val problem: TleProblem) : ImportNotice

    /** 用户点了更新，没下载成；手里原来的根数不动。 */
    data class DownloadFailed(val reason: DownloadFailure) : ImportNotice

    data object ClipboardEmpty : ImportNotice

    data object FileUnreadable : ImportNotice

    /** 系统里没有能选文件的应用。 */
    data object PickerMissing : ImportNotice

    data object UrlCopied : ImportNotice

    /** 顺利的提示过几秒自己收起；出错的、读到了但有跳过或丢掉的留着让人看完。 */
    val transient: Boolean get() = (this is Loaded && clean) || this is UrlCopied
}

/**
 * 显示出来的一次提示。[seq] 每显示一次加一：同样的提示连着出两次（比如剪贴板空着连点两下）
 * 也是两个不同的值，触感照样再给一次，不会像按钮没反应。
 */
internal data class ShownNotice(val notice: ImportNotice, val seq: Long)

/** 选中的那次过境此刻处在哪一段。 */
internal enum class PassPhase {
    /** 离升起还有 10 分钟以上。 */
    UPCOMING,

    /** 离升起不到 10 分钟：出对准读数，开始订阅姿态传感器。 */
    GUIDE,

    IN_PROGRESS,
    ENDED,
}

/** 主读数区放什么。 */
internal enum class PassPanel {
    /** 还没有位置，也没有权限。 */
    PROMPT,

    /** 还没有根数。 */
    EMPTY,

    /** 定位没有返回结果。 */
    FAILED,
    UNSUPPORTED,
    EXPIRED,
    NO_PASS,

    /** 倒计时和那道弧；还在定位、计算时也是它，读数空着。 */
    PASS,
}

/** 预报此刻的状态，决定主读数区画什么；读屏念主读数区时带上这一句。 */
internal sealed interface PassChip {
    data object Computing : PassChip
    data object Unsupported : PassChip
    data object Expired : PassChip
    data object NoPass : PassChip
    data class Countdown(val millis: Long) : PassChip
    data object InProgress : PassChip
    data object Aligned : PassChip
    data object NotVisible : PassChip
}

/** 过境中倒计时数到哪里：落下，还是（看得见的那段先结束时）进入地影。 */
internal data class EndEvent(val millis: Long, val azimuthDeg: Double, val intoShadow: Boolean)

/** 手机顶边此刻指着哪里（真方位、仰角）。 */
internal data class Pointing(val azimuthDeg: Double, val elevationDeg: Double)

/**
 * 对准读数（转向、俯仰、距离）要的数据。
 *
 * @property target 要对准的地方：已经升起时是它此刻的位置，还没升起时是升起的那一点（仰角 0）。
 * @property beforeRise 还没升起。
 * @property aim 怎么转；没有姿态传感器、还没有读数或手机接近竖直时为 null。
 * @property hasSensors 本机有旋转向量传感器和磁力计。
 * @property nearVertical 手机接近竖直，方位不准。
 * @property needsCalibration 旋转向量的精度报低或不可靠：指南针要校准。
 */
internal data class GuideUi(
    val target: LookAngle,
    val beforeRise: Boolean,
    val aim: Aim?,
    val hasSensors: Boolean,
    val nearVertical: Boolean,
    val needsCalibration: Boolean,
)

/** 手里这份根数的事实。 */
internal data class ElementsInfo(
    val name: String?,
    val catalogNumber: Int,
    val ageDays: Int,
    val age: TleAge,
    val periodMinutes: Double,
    val inclinationDeg: Double,
)

/**
 * 空间站过境的界面状态（纯数据，预览能直接构造）。
 *
 * @property choices 可选的卫星（最多 [SatPassModel.MAX_CHOICES] 颗），[selectedChoice] 是选中的那颗的下标。
 * @property passes 接下来的过境（已过去的不在里面，最多 [SatPassModel.MAX_LISTED] 次）。
 * @property selectedPass 画在主读数区、读数显示的那一次。
 * @property live 选中的那次正在过境时它此刻的位置。
 * @property fetch 下载轨道数据进行到哪了。
 * @property upToDate 刚下载过，网站上还不会有更新的。
 * @property hasExtras 空间站之外还有自己导入的卫星。
 */
internal data class SatPassUiState(
    val loaded: Boolean = false,
    val place: PlaceState = PlaceState.Waiting,
    val choices: List<Tle> = emptyList(),
    val selectedChoice: Int = 0,
    val elements: ElementsInfo? = null,
    val passes: List<SatPass> = emptyList(),
    val selectedPass: SatPass? = null,
    val phase: PassPhase? = null,
    val live: LookAngle? = null,
    val guide: GuideUi? = null,
    val chip: PassChip = PassChip.Computing,
    val shownNotice: ShownNotice? = null,
    val nowMillis: Long = 0L,
    val fetch: Fetch = Fetch.Idle,
    val upToDate: Boolean = false,
    val hasExtras: Boolean = false,
) {
    val hasElements: Boolean get() = elements != null

    val notice: ImportNotice? get() = shownNotice?.notice

    val located: Boolean get() = place is PlaceState.Located

    /** 从离升起 10 分钟起到落下，人在看天不碰屏幕：保持亮屏。 */
    val keepScreenOn: Boolean get() = guide != null

    val endEvent: EndEvent? get() = selectedPass?.let(SatPassModel::endEvent)

    /** 过境中、还照着太阳，而且看得见的那段会先结束于地影：大字数到进入地影。 */
    val countingToShadow: Boolean
        get() = phase == PassPhase.IN_PROGRESS && endEvent?.let { it.intoShadow && nowMillis < it.millis } == true

    /** 大字倒数到哪一刻：升起；过境中是落下或进入地影，进了地影以后接着数到落下。没有选中的过境时为 null。 */
    val countdownTarget: Long?
        get() = when {
            selectedPass == null || phase == PassPhase.ENDED -> null
            countingToShadow -> endEvent?.millis
            phase == PassPhase.IN_PROGRESS -> selectedPass.setMillis
            else -> selectedPass.riseMillis
        }
}

/** 把根数、位置、时刻、姿态变成界面要的结果。纯函数，单元测试覆盖。 */
internal object SatPassModel {

    /** 选择列表最多几颗。 */
    const val MAX_CHOICES = 12

    /**
     * 过境列表最多几行。列的是接下来三天，所以要能装下 [SPAN_MILLIS] 里的全部过境：
     * 近地卫星一天最多绕十六七圈、每圈最多过一次，三天不到 50 次，这个上限只防意外，不会真的截掉。
     */
    const val MAX_LISTED = 60

    /** 往后算多久。 */
    const val SPAN_MILLIS = 72 * 3_600_000L

    /** 离升起多久开始出对准读数。 */
    const val GUIDE_LEAD_MILLIS = 10 * 60_000L

    /** 隔多久自动下载一次。空间站的根数一天更新几次，隔一天时刻只差几秒到半分钟。 */
    const val DOWNLOAD_EVERY_MILLIS = 24 * 3_600_000L

    /** 下载成功后这么久之内不再下载：CelesTrak 两小时更新一次，要求同一份数据只取一次。 */
    const val DOWNLOAD_MIN_GAP_MILLIS = 2 * 3_600_000L

    /** 导入文件最多读这么多字节（全部在轨卫星的根数约 2 MB）。 */
    const val MAX_FILE_BYTES = 4 * 1024 * 1024

    /** 选择列表：[TleParser.PREFERRED] 里有的排最前，其余按原文顺序，最多 [MAX_CHOICES] 颗。 */
    fun choices(all: List<Tle>): List<Tle> {
        val preferred = TleParser.PREFERRED.mapNotNull { n -> all.firstOrNull { it.catalogNumber == n } }
        return (preferred + all.filter { it.catalogNumber !in TleParser.PREFERRED }).take(MAX_CHOICES)
    }

    /**
     * 换了一份根数后选哪颗：原来选的还在选择列表里就留着，否则选列表第一颗。只在全部根数里、排不进选择列表的
     * 不留：选项里高亮不了它，看着像选的是第一颗、算的却是它。
     */
    fun selectionAfter(all: List<Tle>, previous: Int?): Int? {
        val choices = choices(all)
        return previous?.takeIf { p -> choices.any { it.catalogNumber == p } } ?: choices.firstOrNull()?.catalogNumber
    }

    /** 打开页面时要不要自动下载：没下载过、满一天了，或者手机时钟往回调过。 */
    fun downloadDue(downloadedAt: Long?, nowMillis: Long): Boolean =
        downloadedAt == null || nowMillis - downloadedAt !in 0L until DOWNLOAD_EVERY_MILLIS

    /** 刚下载过，再下载也不会有新的。 */
    fun upToDate(downloadedAt: Long?, nowMillis: Long): Boolean =
        downloadedAt != null && nowMillis - downloadedAt in 0L until DOWNLOAD_MIN_GAP_MILLIS

    /** 网站返回的文字 → 国际空间站和天宫的根数。对接在上面的飞船、舱段和空间站走同一条路，不留。 */
    fun stationsFrom(text: String): DownloadResult {
        val stations = stationsOf(TleParser.parse(text).elements)
        return if (stations.isEmpty()) DownloadResult.Failed(DownloadFailure.NO_DATA) else DownloadResult.Ok(stations)
    }

    fun stationsOf(all: List<Tle>): List<Tle> = all.filter { it.catalogNumber in TleParser.PREFERRED }

    /** 新来的根数并进手里的：同一颗留历元新的那份；手里已经过期、算不了的顺手丢掉。 */
    fun merge(current: List<Tle>, incoming: List<Tle>, nowMillis: Long): List<Tle> =
        TleParser.keep(incoming + current.filter { PassFormat.age(it.epochMillis, nowMillis) != TleAge.EXPIRED })

    /** 存盘用的原文。 */
    fun serialize(all: List<Tle>): String = all.joinToString("") { it.toText() }

    /**
     * 读到的文件字节 → 文本：UTF-8，去掉开头的 BOM；[truncated]（超过上限被截断）时丢掉最后不完整的一行。
     */
    fun decode(bytes: ByteArray, truncated: Boolean): String {
        var text = String(bytes, Charsets.UTF_8)
        if (text.startsWith('\uFEFF')) text = text.substring(1)
        if (truncated) {
            val cut = text.lastIndexOf('\n')
            text = if (cut >= 0) text.substring(0, cut + 1) else ""
        }
        return text
    }

    /** 根数的新旧和这颗星能不能算，按 [nowMillis] 判；能算时给出预报器。 */
    fun predictor(tle: Tle, latitude: Double, longitude: Double, nowMillis: Long): Forecast {
        if (PassFormat.age(tle.epochMillis, nowMillis) == TleAge.EXPIRED) return Forecast.Expired
        val sgp4 = Sgp4.create(tle) ?: return Forecast.Unsupported
        return Forecast.Ready(emptyList(), PassPredictor(sgp4, tle.epochMillis, Observer(latitude, longitude)))
    }

    /** 从 [nowMillis] 起 [SPAN_MILLIS] 内的过境。 */
    fun forecast(tle: Tle, latitude: Double, longitude: Double, nowMillis: Long): Forecast {
        val f = predictor(tle, latitude, longitude, nowMillis)
        if (f !is Forecast.Ready) return f
        return f.copy(passes = f.predictor.find(nowMillis, SPAN_MILLIS))
    }

    fun phase(pass: SatPass, nowMillis: Long): PassPhase = when {
        nowMillis > pass.setMillis -> PassPhase.ENDED
        nowMillis >= pass.riseMillis -> PassPhase.IN_PROGRESS
        pass.riseMillis - nowMillis <= GUIDE_LEAD_MILLIS -> PassPhase.GUIDE
        else -> PassPhase.UPCOMING
    }

    /** 还没结束的过境，最多 [MAX_LISTED] 次。 */
    fun upcoming(passes: List<SatPass>, nowMillis: Long): List<SatPass> =
        passes.filter { it.setMillis >= nowMillis }.take(MAX_LISTED)

    /**
     * 用户点过的那次（点的时候记下的升起时刻 [selectedRise]）还在列表里就用它，否则用最近的一次。
     *
     * 不能按升起时刻相等来认：每次重算的起点是当时的「现在」，同一次过境算出来的升起时刻会差零点几秒到一秒
     * （已经在过境中途的那次往回找升起，也一样）。过境彼此不重叠，所以落下不早于 [selectedRise]
     * 的第一次就是原来那一次；它已经结束、从列表里拿掉了，这样认出来的也正好是紧接着的下一次。
     */
    fun selectPass(upcoming: List<SatPass>, selectedRise: Long?): SatPass? =
        selectedRise?.let { rise -> upcoming.firstOrNull { it.setMillis >= rise } } ?: upcoming.firstOrNull()

    fun endEvent(pass: SatPass): EndEvent {
        val end = pass.visibleEndMillis
        val az = pass.visibleEndAzimuthDeg
        return if (pass.endsInShadow && end != null && az != null) {
            EndEvent(end, az, intoShadow = true)
        } else {
            EndEvent(pass.setMillis, pass.setAzimuthDeg, intoShadow = false)
        }
    }

    /** 手机姿态（磁方位）+ 磁偏角 → 顶边指向的真方位和仰角；手机接近竖直、没有航向时为 null。 */
    fun pointing(attitude: Attitude?, declinationDeg: Double): Pointing? {
        val a = attitude ?: return null
        if (AttitudeMath.isNearVertical(a.pitch)) return null
        val heading = a.heading ?: return null
        return Pointing(AngleMath.normalize((heading + declinationDeg).toFloat()).toDouble(), a.pitch.toDouble())
    }

    /**
     * 对准读数；不在「离升起不到 10 分钟到落下」之间时为 null。
     *
     * @param live 此刻的位置（已经升起时用它）。
     */
    fun guide(
        pass: SatPass,
        phase: PassPhase,
        live: LookAngle?,
        attitude: Attitude?,
        declinationDeg: Double,
        hasSensors: Boolean,
        accuracy: SensorAccuracy?,
    ): GuideUi? {
        if (phase != PassPhase.GUIDE && phase != PassPhase.IN_PROGRESS) return null
        val liveTarget = live?.takeIf { phase == PassPhase.IN_PROGRESS }
        val beforeRise = liveTarget == null
        val target = liveTarget ?: LookAngle(pass.riseAzimuthDeg, 0.0, Double.NaN)
        val nearVertical = hasSensors && attitude != null && AttitudeMath.isNearVertical(attitude.pitch)
        val aim = if (hasSensors) {
            pointing(attitude, declinationDeg)?.let { PassMath.aim(it.azimuthDeg, it.elevationDeg, target.azimuthDeg, target.elevationDeg) }
        } else {
            null
        }
        val calibrate = hasSensors && (accuracy == SensorAccuracy.LOW || accuracy == SensorAccuracy.UNRELIABLE)
        return GuideUi(target, beforeRise, aim, hasSensors, nearVertical, calibrate)
    }

    /** 主读数区放什么：没有位置又没有权限 → 没有根数 → 没定到位 → 算不了、没有过境 → 过境。正在下载时不说没有数据、数据太旧。 */
    fun panel(state: SatPassUiState, permissionReady: Boolean): PassPanel = when {
        !state.located && !permissionReady -> PassPanel.PROMPT
        state.loaded && !state.hasElements -> if (state.fetch == Fetch.Running) PassPanel.PASS else PassPanel.EMPTY
        state.place == PlaceState.Unavailable -> PassPanel.FAILED
        state.chip == PassChip.Unsupported -> PassPanel.UNSUPPORTED
        // 新的根数到了、还没算完时，预报说的还是上一份：再看一眼手里这份是不是真的过期
        state.chip == PassChip.Expired && state.elements?.age == TleAge.EXPIRED ->
            if (state.fetch == Fetch.Running) PassPanel.PASS else PassPanel.EXPIRED
        state.chip == PassChip.NoPass -> PassPanel.NO_PASS
        else -> PassPanel.PASS
    }

    /** 预报的状态，按优先级：算不了 → 没有过境 → 对准了 → 正在过境 → 这次看不见 → 倒计时。 */
    fun chip(forecast: Forecast, pass: SatPass?, phase: PassPhase?, guide: GuideUi?, nowMillis: Long): PassChip = when {
        forecast is Forecast.Unsupported -> PassChip.Unsupported
        forecast is Forecast.Expired -> PassChip.Expired
        forecast !is Forecast.Ready -> PassChip.Computing
        pass == null || phase == null -> PassChip.NoPass
        guide?.aim?.aligned == true -> PassChip.Aligned
        phase == PassPhase.IN_PROGRESS -> PassChip.InProgress
        pass.kind != PassKind.VISIBLE -> PassChip.NotVisible
        else -> PassChip.Countdown((pass.riseMillis - nowMillis).coerceAtLeast(0L))
    }

    /** 接着 [previous] 显示 [notice]：序号比上一次大，同样的提示也是一次新的显示。 */
    fun nextNotice(previous: ShownNotice?, notice: ImportNotice): ShownNotice = ShownNotice(notice, (previous?.seq ?: 0L) + 1)

    /** 下载、粘贴、导入的结果给什么触感：读到了确认，读不了拒绝；复制网址系统自己有提示，不振。 */
    fun noticeHaptic(notice: ImportNotice?): HapticKind? = when (notice) {
        is ImportNotice.Loaded -> HapticKind.CONFIRM
        is ImportNotice.Failed, is ImportNotice.DownloadFailed, ImportNotice.ClipboardEmpty, ImportNotice.FileUnreadable, ImportNotice.PickerMissing -> HapticKind.REJECT
        ImportNotice.UrlCopied, null -> null
    }

    fun elementsInfo(tle: Tle, nowMillis: Long): ElementsInfo = ElementsInfo(
        name = tle.name,
        catalogNumber = tle.catalogNumber,
        ageDays = PassFormat.ageDays(tle.epochMillis, nowMillis),
        age = PassFormat.age(tle.epochMillis, nowMillis),
        periodMinutes = tle.periodMinutes,
        inclinationDeg = tle.inclinationDeg,
    )

    /**
     * 汇总成界面状态。
     *
     * @param forecast 当前选中那颗对当前位置的预报（换星、换位置后的第一次计算出来之前是 [Forecast.Computing]）。
     */
    fun build(
        place: PlaceState,
        elements: ElementSet,
        forecast: Forecast,
        selectedRise: Long?,
        notice: ShownNotice?,
        nowMillis: Long,
        attitude: Attitude?,
        accuracy: SensorAccuracy?,
        declinationDeg: Double,
        hasSensors: Boolean,
    ): SatPassUiState {
        val tle = elements.current
        val choices = elements.choices
        val base = SatPassUiState(
            loaded = elements.loaded,
            place = place,
            choices = choices,
            selectedChoice = choices.indexOfFirst { it.catalogNumber == tle?.catalogNumber }.coerceAtLeast(0),
            elements = tle?.let { elementsInfo(it, nowMillis) },
            shownNotice = notice,
            nowMillis = nowMillis,
            fetch = elements.fetch,
            upToDate = upToDate(elements.downloadedAt, nowMillis),
            hasExtras = stationsOf(elements.all).size in 1 until elements.all.size,
        )
        val ready = forecast as? Forecast.Ready
        val passes = ready?.let { upcoming(it.passes, nowMillis) }.orEmpty()
        val pass = selectPass(passes, selectedRise)
        val phase = pass?.let { phase(it, nowMillis) }
        val live = if (phase == PassPhase.IN_PROGRESS) ready?.predictor?.look(nowMillis) else null
        val guide = if (pass != null && phase != null) {
            guide(pass, phase, live, attitude, declinationDeg, hasSensors, accuracy)
        } else {
            null
        }
        return base.copy(
            passes = passes,
            selectedPass = pass,
            phase = phase,
            live = live,
            guide = guide,
            chip = chip(forecast, pass, phase, guide, nowMillis),
        )
    }
}
