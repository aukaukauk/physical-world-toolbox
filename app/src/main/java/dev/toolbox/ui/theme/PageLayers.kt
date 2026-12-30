package dev.toolbox.ui.theme

import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorConverter
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.GraphicsLayer
import dev.toolbox.core.perf.traceMotion
import kotlinx.coroutines.currentCoroutineContext
import kotlin.math.abs

/*
 * 转场里的每一页各走各的：自己的框、自己的速度、自己的进度，谁也不等谁。
 *
 * 所以「光学」还在收回时就能点开「声学」，两张卡片同时在动；展开到一半返回，那一页从现在的位置、带着现在的速度掉头，
 * 走的就是平常收回的那条曲线。这里只管状态（纯逻辑，有单元测试），画在 PageLayer.kt，页面栈在 `core/nav/PageHost.kt`。
 */

/** 一页是怎么打开的，返回时原路回去。 */
internal enum class PageMove { CARD, SLIDE }

/** 一页现在在做什么。[REST] 包括停着的、被上面的页面盖着的。 */
internal enum class PageGoal { REST, OPENING, CLOSING }

/**
 * 一段能打断的运动。中途换目标时从当前位置、带着当前速度接着走，时间也接着上一帧算，不会顿一帧。
 *
 * 有一帧画得久了，下一帧也只往前走 [MAX_STEP_NANOS]，晚多少就整段推迟多少：看着是慢了一点点，而不是停一下再跳过去一截。
 */
internal open class FrameMotion<T, V : AnimationVector>(initial: T, private val converter: TwoWayConverter<T, V>) {
    /** 现在的值。每帧变，只在绘制阶段读。 */
    var value: T by mutableStateOf(initial)
        private set

    /** 停着时为 null。 */
    private var velocity: V? = null
    private var lastFrame = Long.MIN_VALUE
    private var start = 0L
    private var run: TargetBasedAnimation<T, V>? = null

    /**
     * 第一帧画好了，还没开动。从停着开始的一段都先这样站一下：新的一页组合、排版、第一次上色都挤在这一帧，
     * 边做边走的话，头两步就是一顿一跳。等到帧又准时了再走，平时多等两帧，看不出来。
     */
    internal var waiting = false
        private set
    private var firstFrame = 0L
    private var lastGap = 0L

    /** 接着 [other] 的位置和速度走。 */
    fun takeOver(other: FrameMotion<T, V>) {
        value = Snapshot.withoutReadObservation { other.value }
        velocity = other.velocity
        lastFrame = other.lastFrame
    }

    /** 换一个目标；下一次 [step] 生效。 */
    fun redirect() {
        run = null
    }

    /**
     * 走到 [now] 这一帧，返回从起步算起过了多少纳秒；到位时返回 -1。
     * [target] 在起步那一帧才取：收回时下面那页要先排好版，卡片的位置才是准的。[scale] 是系统的动画时长倍数。
     */
    fun step(now: Long, spec: FiniteAnimationSpec<T>, scale: Float = 1f, target: () -> T): Long {
        val anim = run ?: TargetBasedAnimation(spec, converter, value, target(), velocity).also {
            run = it
            // 正在动的时候换目标：从上一帧接着算。隔了很久（前一段早停了，或者中间卡住）就从这一帧起步
            waiting = now - lastFrame !in 0..MAX_GAP_NANOS && scale > 0f
            start = if (waiting) now else lastFrame
            firstFrame = now
            lastGap = 0L
        }
        if (waiting && now > lastFrame) {
            val gap = now - lastFrame
            // 第二帧不算：第一帧的活有一部分在渲染线程上，晚不晚要再看一帧才知道
            val steady = lastGap > 0L && (gap <= ON_TIME_NANOS || abs(gap - lastGap) <= EVEN_NANOS)
            if (steady || now - firstFrame >= MAX_WAIT_NANOS) waiting = false
            start = if (waiting) now else lastFrame
            lastGap = gap
        }
        if (lastFrame != Long.MIN_VALUE && now - lastFrame > MAX_STEP_NANOS && start < now) start += now - lastFrame - MAX_STEP_NANOS
        lastFrame = now
        val played = if (scale <= 0f) Long.MAX_VALUE else ((now - start) / scale.toDouble()).toLong()
        if (anim.isFinishedFromNanos(played)) {
            value = anim.targetValue
            velocity = null
            lastFrame = Long.MIN_VALUE
            run = null
            return -1L
        }
        value = anim.getValueFromNanos(played)
        velocity = anim.getVelocityVectorFromNanos(played)
        return played
    }

    /** 一直走到 [target]。协程取消时停在当时的位置和速度上，再调一次就从那里接着走。 */
    suspend fun moveTo(target: T, spec: FiniteAnimationSpec<T>, trace: String? = null) {
        redirect()
        val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
        play(trace) { withFrameNanos { step(it, spec, scale) { target } } >= 0 }
    }

    /** 一帧帧走到 [frame] 返回 false。[trace] 是时间线上的名字，从真正开动算起。 */
    suspend fun play(trace: String?, frame: suspend () -> Boolean) {
        var going = frame()
        while (going && waiting) going = frame()
        if (trace == null) {
            while (going) going = frame()
        } else {
            traceMotion(trace) { while (going) going = frame() }
        }
    }

    private companion object {
        const val MAX_GAP_NANOS = 50_000_000L

        /** 一帧最多走多久。比 60 Hz 的一帧长一点，正常的帧都不受影响。 */
        const val MAX_STEP_NANOS = 20_000_000L

        /** 隔这么久以内算准时：90 Hz、120 Hz 都在里面。更慢的屏幕看相邻两帧隔得一不一样。 */
        const val ON_TIME_NANOS = 12_500_000L
        const val EVEN_NANOS = 2_000_000L

        /** 一直不准时也不能不走。 */
        const val MAX_WAIT_NANOS = 80_000_000L
    }
}

/** 一个框的运动。 */
internal class RectMotion(initial: Rect) : FrameMotion<Rect, AnimationVector4D>(initial, FrameVector)

/**
 * 一页退到后面多远：0 在原位，1 退到底（缩小 [PageMotion.Recede]、压暗）。有页面从它上面的卡片展开时退后，往它收回时回来。
 * 自己一根弹簧，比展开的那页慢，所以是页面先落位、它再慢慢回来。
 */
internal class PageDepth(back: Boolean = false) : FrameMotion<Float, AnimationVector1D>(if (back) 1f else 0f, Float.VectorConverter) {
    private var goal = value

    /** 不在原位，或者正要离开。停下以后为 false，不再有开销。 */
    var active: Boolean by mutableStateOf(back)
        private set
    private var still = true

    /** 走到 [now] 这一帧。一帧里走几次都一样。 */
    fun step(now: Long, back: Boolean, scale: Float) {
        val to = if (back) 1f else 0f
        if (to != goal) {
            goal = to
            still = false
            active = true
            redirect()
        }
        if (still) return
        still = step(now, PageMotion.Depth, scale) { to } < 0
        if (still) active = back
    }

    /** 画的时候缩到多大。 */
    val scale: Float get() = 1f - PageMotion.Recede * value
}

/** 一张能打开页面的卡片：在它那一页里的位置、样子，和转场里用的那张图。由 [sharedCard] 登记。 */
internal class PageCard {
    var radius = 0f
    var smoothing = 0f
    var color = Color.Transparent

    /** 露没露着。藏着的（首页没切到的页签里的）不算，页面不从它展开、也不收回到它那里。 */
    var shown: () -> Boolean = { true }

    /** 在页面里的位置（页面自己的坐标，页面在动也不变）；还没排版时为 null。 */
    var bounds: () -> Rect? = { null }

    /** 卡片画成的图，转场里跟着框缩放。第一次用到时才建。 */
    var picture: () -> GraphicsLayer? = { null }
}

/** 转场里的一页。 */
@Stable
class PageLayer internal constructor(internal val id: String, internal val key: String?, current: EnterExitState) {
    internal var move = PageMove.SLIDE

    /** 从哪一页打开的。框的坐标是那一页的坐标，画也画在那一页里面：连着退两层时，里面那页跟着外面那页一起缩。 */
    internal var parentId: String? = null

    internal var goal by mutableStateOf(PageGoal.REST)

    /** 这一页走到了哪一步，含义和 `AnimatedVisibilityScope.transition` 的一样，给 [PageStage] 用。 */
    internal var current by mutableStateOf(current)
    internal var target by mutableStateOf(EnterExitState.Visible)

    internal val frame = RectMotion(Rect.Zero)

    /** 上面有页从卡片展开时，这一页退后多远。 */
    internal var depth by mutableStateOf(PageDepth())

    /** 从哪张卡片来的：位置和样子。返回时再看一眼卡片现在在哪。 */
    internal var cardRect = Rect.Zero
    internal var cardRadius = 0f
    internal var cardSmoothing = 0f
    internal var cardColor = Color.Transparent

    /** 那张卡片被那一页的浮动栏压着，见 [PageBarFade]。 */
    internal var underBar by mutableStateOf(false)

    /** 打开了多少毫秒，决定底色退到了哪里。不是正在打开的页（返回时重建的、恢复出来的）早就露出来了。 */
    internal var openMillis by mutableFloatStateOf(PageOpening.TOTAL_MILLIS.toFloat())

    /** 动画起步时 [openMillis] 是多少；接着收到一半的那页重新展开时不是 0。 */
    internal var openedAt = 0f

    /** 已经走过一帧。打开的第一帧还要组合和排版，本来就最慢，页面留到下一帧再画（这时底色正盖着，看不见）。 */
    internal var ready by mutableStateOf(false)

    /**
     * 内容分几帧搭（见 `core/nav/StagedPage.kt`）：打开时还有别的页在动，一口气搭完会让那一页停住。
     * 底色先展开，内容在它下面搭，搭好、垫在底下画过了再露出来。
     */
    internal var staged = false

    /** 内容搭好了。 */
    internal var built by mutableStateOf(true)

    /** 被上面的页完全盖住也不拆，见 [PageLayers]。 */
    internal var keeps = false

    /** 正完全盖着：留着组合和排版，不画，读屏也读不到；生命周期由导航库停下，不收数据。 */
    internal var covered by mutableStateOf(false)

    /** 搭好以后还要在底色下面画几帧，第一次上色最费时间。 */
    private var hiddenFrames = 0
    private var lastStep = 0L

    /** 框已经展开到位，只等内容露出来。 */
    internal var landed = false

    private var hand: CloseHandOver? = null
    private var handOpacity = 1f

    internal val moving: Boolean get() = goal != PageGoal.REST

    internal fun stage() {
        staged = true
        built = false
        hiddenFrames = HIDDEN_FRAMES
    }

    /** 底色退到哪里了。[played] 是动画走了多少纳秒，-1 是走完了。返回露全了没有。 */
    internal fun reveal(now: Long, played: Long): Boolean {
        if (!staged) {
            openMillis = if (played < 0) PageOpening.TOTAL_MILLIS.toFloat() else openedAt + played / 1e6f
        } else {
            // 时间自己攒：没搭好时停在底色盖满的那一刻
            val passed = if (lastStep == 0L || played == 0L) 0f else ((now - lastStep) / 1e6f).coerceIn(0f, MAX_REVEAL_STEP_MILLIS)
            lastStep = now
            val hidden = !built || hiddenFrames > 0
            if (built && hiddenFrames > 0) hiddenFrames--
            openMillis = (openMillis + passed).coerceAtMost((if (hidden) PageOpening.FADE_IN_MILLIS else PageOpening.TOTAL_MILLIS).toFloat())
        }
        return openMillis >= PageOpening.TOTAL_MILLIS
    }

    private companion object {
        const val HIDDEN_FRAMES = 2
        const val MAX_REVEAL_STEP_MILLIS = 20f
    }

    internal fun wear(card: PageCard, rect: Rect, bar: Rect?) {
        cardRect = rect
        if (bar != null) underBar = bar.overlaps(rect)
        cardRadius = card.radius
        cardSmoothing = card.smoothing
        cardColor = card.color
    }

    /** 和 [other] 从同一个地方来：盖住时收掉、露出来时重建的页，要接着记得自己是从哪张卡片打开的。 */
    internal fun comeFrom(other: PageLayer) {
        move = other.move
        parentId = other.parentId
        cardRect = other.cardRect
        cardRadius = other.cardRadius
        cardSmoothing = other.cardSmoothing
        cardColor = other.cardColor
        underBar = other.underBar
    }

    /** 收回走了几成。 */
    internal fun done(root: Size): Float = closeDone(root.height, cardRect.height, frame.value.height)

    /** 开始收回：记下现在的样子，从这里接着走。 */
    internal fun beginClose(root: Size) {
        val cover = cover(root)
        val opacity = opacity(root)
        hand = CloseHandOver(done(root), cover)
        handOpacity = opacity
        ready = true
        goal = PageGoal.CLOSING
        target = EnterExitState.PostExit
        frame.redirect()
    }

    /** 底色盖住页面的程度：1 全盖住，0 完全露出页面。 */
    internal fun cover(root: Size): Float =
        if (goal == PageGoal.CLOSING) hand?.cover(done(root)) ?: 0f else PageOpening.cover(openMillis)

    /** 整块的不透明度：打开的头一小段淡入；收回时底色盖满以后淡出，露出卡片。 */
    internal fun opacity(root: Size): Float {
        if (goal != PageGoal.CLOSING) return PageOpening.opacity(openMillis)
        val h = hand ?: return 1f
        val done = done(root)
        return if (h.cover(done) < 1f) 1f else handOpacity * h.left(done)
    }

    /**
     * 还全盖着时，要不要先把页面垫在底下画一遍。只有打开时要：收回到末尾也是全盖着，那时页面不该再出现。
     * 上面盖不严（底色淡入到一半、又没有卡片垫着，或者卡片是半透明的）时也不画，不然会透出来。
     */
    internal fun warmsUnder(cover: Float, opacity: Float, hasCard: Boolean): Boolean =
        goal == PageGoal.OPENING && cover >= 1f && cardColor.alpha >= 1f && (opacity >= 1f || hasCard)

    /** 盖住下面那页的程度（0 到 1），下面那页按它压暗、错开。 */
    internal fun openness(root: Size): Float {
        val f = frame.value
        val share = when (move) {
            PageMove.CARD -> if (root.height > cardRect.height) (f.height - cardRect.height) / (root.height - cardRect.height) else 1f
            PageMove.SLIDE -> if (root.width > 0f) 1f - abs(f.left) / root.width else 1f
        }
        return share.coerceIn(0f, 1f)
    }

    /**
     * 贴着下面那页的程度：1 是卡片原来的样子，和那一页一起退后、一起变暗；一展开就离开它，不受影响。
     * 收回的末尾那一页还没回到原位，靠它落在那一页此刻的卡片上，不会对不齐。
     */
    internal fun resting(root: Size): Float {
        if (move != PageMove.CARD) return 0f
        val away = 1f - openness(root)
        return away * away
    }
}

/** 打开时内容怎么露出来：整块先淡入盖掉卡片上的字，然后底色退掉、露出页面。 */
internal object PageOpening {
    const val FADE_IN_MILLIS = 35
    const val COVER_OUT_MILLIS = 75
    const val TOTAL_MILLIS = FADE_IN_MILLIS + COVER_OUT_MILLIS

    fun opacity(millis: Float): Float = (millis / FADE_IN_MILLIS).coerceIn(0f, 1f)

    fun cover(millis: Float): Float = 1f - ((millis - FADE_IN_MILLIS) / COVER_OUT_MILLIS).coerceIn(0f, 1f)

    /** 反过来：现在是这个样子，相当于打开了多少毫秒。 */
    fun millisAt(cover: Float, opacity: Float): Float =
        if (cover >= 1f) opacity * FADE_IN_MILLIS else FADE_IN_MILLIS + (1f - cover) * COVER_OUT_MILLIS
}

/**
 * 一页底部的浮动栏（首页的导航栏）在转场里怎么让开。它一直在页里原样画着，动着的页从它上面盖过去；
 * 只有从被它压住的卡片打开、往那里收回的页，最后要落到它下面：这时在那页的框里再叠一份栏，打开时淡掉，收回到末尾再淡出来。
 * 栏本身不变透明，不然底下那排卡片会透上来闪一下。跟着那页打开的程度走，不另外计时，中途掉头也接得上。
 */
internal object PageBarFade {
    /** 那页打开到这个程度时，叠的那份刚好全部淡掉。 */
    const val GONE_AT = 0.35f

    /** 叠的那份的不透明度。 */
    fun alpha(openness: Float): Float = 1f - (openness / GONE_AT).coerceIn(0f, 1f)
}

/**
 * 现在在屏幕上的各页。[show] 告诉它最上面换成了哪一页，[run] 播一页的动画。
 *
 * - 打开：新的一页从卡片展开（或从右边滑入），走完以后把被它盖住的页都收掉。
 * - 返回：离开的那页收回卡片，下面那页马上就是最上面的一页，可以点。
 * - [keepsWhenCovered] 的页（首页、分类页）盖住了也留着：返回时不用重新搭，连着退几层也不卡。
 * - 离开的那页还没走完又打开别的：各走各的。又点了同一张卡片：新的一页接着离开的那页的位置和速度重新展开。
 */
@Stable
internal class PageLayers(
    /** 一页的浮动栏（连同阴影）占的地方，没有时为 null。 */
    private val findBar: (pageId: String) -> Rect? = { null },
    /** 这个键的页被盖住时留着不拆。只给下面没有相机、麦克风这类东西的页用。 */
    private val keepsWhenCovered: (key: String?) -> Boolean = { false },
    private val findCard: (pageId: String, key: String) -> PageCard?,
) {
    private val _all = mutableStateListOf<PageLayer>()
    val all: List<PageLayer> get() = _all

    /** 返回栈里每一页最近一次的样子，只为记得它从哪里来。 */
    private val origins = HashMap<String, PageLayer>()

    /** 刚点的是哪张卡片：要打开的页的键 → 那张卡片登记用的键，见 [PageTransitions.openFrom]。 */
    private var picked: Pair<String, String>? = null

    /** 最上面的一页；只有它能点。 */
    var topId: String? by mutableStateOf(null)
        private set

    /** 整屏的大小（px）。 */
    var root: Size = Size.Zero

    /** 屏幕自己的圆角（px）；直角或者不知道时为 0。 */
    var corner = 0f

    /** 从右到左的界面里横滑反过来。 */
    var mirrored = false

    private val full: Rect get() = Rect(0f, 0f, root.width, root.height)
    private val aside: Rect get() = if (mirrored) full.translate(-root.width, 0f) else full.translate(root.width, 0f)

    fun find(id: String?): PageLayer? = _all.firstOrNull { it.id == id }

    fun pick(pageKey: String, cardKey: String) {
        picked = pageKey to cardKey
    }

    /** 正从这张卡片展开、或往它收回的那一页。 */
    fun movingFrom(pageId: String, key: String): PageLayer? =
        _all.firstOrNull { it.moving && it.move == PageMove.CARD && it.parentId == pageId && it.key == key }

    /** 画在 [pageId] 这一页里面的、正在动的页。 */
    inline fun forEachMovingOn(pageId: String, action: (PageLayer) -> Unit) {
        for (i in all.indices) all[i].let { if (it.moving && it.parentId == pageId) action(it) }
    }

    /** 有没有页正从 [pageId] 这一页打开、或往它收回。 */
    fun anyMovingOn(pageId: String): Boolean {
        forEachMovingOn(pageId) { return true }
        return false
    }

    /** 有几页正从被 [pageId] 这一页的浮动栏压着的卡片展开、或往那里收回，见 [PageBarFade]。 */
    fun countUnderBar(pageId: String): Int {
        var count = 0
        forEachMovingOn(pageId) { if (it.move == PageMove.CARD && it.underBar) count++ }
        return count
    }

    /** 上面有页横滑进来或滑出去时，[pageId] 这一页跟着横着错开多少（px）。 */
    fun aside(pageId: String): Float {
        var open = 0f
        forEachMovingOn(pageId) { if (it.move == PageMove.SLIDE) open = maxOf(open, it.openness(root)) }
        val shift = open * PageMotion.Parallax * root.width
        return if (mirrored) shift else -shift
    }

    /** [pageId] 这一页退后了多远，见 [PageDepth]。 */
    fun depth(pageId: String?): PageDepth? = find(pageId)?.depth

    /** [pageId] 这一页被压暗了多少：退后多少暗多少；横滑过来的页按它盖住的程度。 */
    fun dim(pageId: String): Float {
        var dim = depth(pageId)?.value ?: 0f
        forEachMovingOn(pageId) { if (it.move == PageMove.SLIDE) dim = maxOf(dim, it.openness(root)) }
        return dim.coerceIn(0f, 1f)
    }

    /** [layer] 的框跟着下面那页一起暗多少：离开卡片以后不暗，落回卡片时和那一页一样，亮度才接得上。 */
    fun dimOn(layer: PageLayer): Float {
        var dim = (depth(layer.parentId)?.value ?: 0f) * layer.resting(root)
        // 它还在收回时，又从同一页横滑出了别的
        for (i in _all.indexOf(layer) + 1 until _all.size) {
            _all[i].let { if (it.moving && it.move == PageMove.SLIDE && it.parentId == layer.parentId) dim = maxOf(dim, it.openness(root)) }
        }
        return dim.coerceIn(0f, 1f)
    }

    /** [layer] 的框跟着下面那页一起缩多少，以那一页的正中为准。 */
    fun scaleOn(layer: PageLayer): Float = 1f - PageMotion.Recede * (depth(layer.parentId)?.value ?: 0f) * layer.resting(root)

    /** 叠在 [layer] 这一页框里的那份栏的不透明度。几页一起动时各算各的。 */
    fun barAlpha(layer: PageLayer): Float = PageBarFade.alpha(layer.openness(root))

    /** 不画在别的页里面、直接画在屏幕上的：从停着的页上打开的，或者原来那页已经不在了。 */
    fun isRoot(layer: PageLayer): Boolean = find(layer.parentId)?.moving != true

    /** 最上面换成 [id] 这一页。[inStack] 判断一页还在不在返回栈里：不在就是返回。[reduced] 时直接换，没有动画。 */
    fun show(id: String, key: String?, reduced: Boolean, inStack: (String) -> Boolean) {
        if (id == topId) return
        val from = find(topId)
        topId = id
        origins.keys.retainAll { inStack(it) }
        if (from == null || reduced || root.width <= 0f) {
            _all.clear()
            _all += restored(id, key, EnterExitState.Visible)
            return
        }
        Snapshot.withoutReadObservation {
            if (inStack(from.id)) {
                open(id, key, from)
                return
            }
            // 一帧里退了好几层：和一层一层分开退一样，还在屏幕上的各自收回自己的来处。中间那几页不收，就一直占着画面
            var leaving: PageLayer = from
            while (true) {
                val below = leaving.parentId?.takeIf { it != id && !inStack(it) }?.let(::find) ?: break
                close(leaving, below.id, below.key)
                leaving = below
            }
            close(leaving, id, key)
        }
        // 一次退了好几页，中间留着的已经不在返回栈里
        _all.removeAll { it.covered && !inStack(it.id) }
    }

    private fun restored(id: String, key: String?, current: EnterExitState): PageLayer =
        PageLayer(id, origins[id]?.key ?: key, current).also { layer ->
            layer.keeps = keepsWhenCovered(key)
            origins[id]?.let(layer::comeFrom)
        }

    private fun open(id: String, pageKey: String?, from: PageLayer) {
        val key = picked?.takeIf { it.first == pageKey && findCard(from.id, it.second) != null }?.second ?: pageKey
        picked = null
        val busy = _all.any { it.moving }
        val layer = PageLayer(id, key, EnterExitState.PreEnter)
        layer.parentId = from.id
        layer.keeps = keepsWhenCovered(pageKey)
        layer.openMillis = 0f
        val card = key?.let { findCard(from.id, it) }
        val rect = card?.bounds?.invoke()
        val twin = key?.let { movingFrom(from.id, it) }
        if (card != null && rect != null) {
            layer.move = PageMove.CARD
            layer.wear(card, rect, findBar(from.id))
        }
        if (twin != null && layer.move == PageMove.CARD) {
            layer.frame.takeOver(twin.frame)
            layer.openedAt = PageOpening.millisAt(twin.cover(root), twin.opacity(root))
            layer.openMillis = layer.openedAt
            // 底色已经退掉一部分的话，页面第一帧就要画，不然会透出下面的列表
            layer.ready = layer.cover(root) < 1f
            // 画在它里面、还没收完的页接着在新的一页里收
            _all.forEach { if (it.parentId == twin.id) it.parentId = id }
            _all -= twin
        } else {
            layer.frame.takeOver(RectMotion(if (layer.move == PageMove.CARD) layer.cardRect else aside))
        }
        // 底色盖得严才行，不然会透出还没搭好的页面
        if (busy && layer.move == PageMove.CARD && layer.cardColor.alpha >= 1f && layer.cover(root) >= 1f) layer.stage()
        origins[id] = layer
        layer.goal = PageGoal.OPENING
        from.target = EnterExitState.PostExit
        _all += layer
    }

    private fun close(from: PageLayer, id: String, key: String?) {
        val known = find(id)
        val to = known ?: restored(id, key, EnterExitState.PreEnter).also { _all.add(0, it) }
        to.target = EnterExitState.Visible
        if (!from.moving) from.frame.takeOver(RectMotion(full))
        // 不知道从哪张卡片来的（进程重建后恢复、一次退了好几页）：横滑出去
        if (from.parentId != id) {
            from.parentId = id
            from.move = PageMove.SLIDE
            from.frame.takeOver(RectMotion(full))
        }
        // 被盖住时收掉的那页重新建出来，或者留着的那页重新露出来：它还退在后面，从那里回来
        if (known == null || known.covered) to.depth = PageDepth(back = from.move == PageMove.CARD)
        to.covered = false
        from.beginClose(root)
    }

    /** 走一帧；这一页的动画走完时返回 false。 */
    fun step(layer: PageLayer, now: Long, scale: Float): Boolean {
        val opening = layer.goal == PageGoal.OPENING
        val spec = when {
            layer.move == PageMove.SLIDE -> PageMotion.SlideFrame
            opening -> PageMotion.ContainerOpen
            else -> PageMotion.ContainerClose
        }
        val played = if (opening && layer.landed) -1L else layer.frame.step(now, spec, scale) { if (opening) full else restingPlace(layer) }
        layer.landed = opening && played < 0
        val hidden = opening && !layer.reveal(now, played) && layer.staged
        layer.ready = true
        find(layer.parentId)?.let { it.depth.step(now, back = isCovered(it.id), scale) }
        return played >= 0 || hidden
    }

    /** 有页正从 [pageId] 这一页的卡片展开。 */
    private fun isCovered(pageId: String): Boolean {
        forEachMovingOn(pageId) { if (it.move == PageMove.CARD && it.goal == PageGoal.OPENING) return true }
        return false
    }

    /** 收回到哪里：卡片现在的位置；卡片不在了（滚走、被隐藏）就回打开时的位置。 */
    private fun restingPlace(layer: PageLayer): Rect {
        if (layer.move == PageMove.SLIDE) return aside
        val parent = layer.parentId ?: return layer.cardRect
        val card = layer.key?.let { findCard(parent, it) }
        val rect = card?.bounds?.invoke()
        if (card != null && rect != null) layer.wear(card, rect, findBar(parent))
        return layer.cardRect
    }

    /** 一页的动画走完了：收掉不用再画的页。 */
    fun finish(layer: PageLayer) {
        if (layer !in _all) return
        when (layer.goal) {
            PageGoal.OPENING -> {
                layer.goal = PageGoal.REST
                layer.current = layer.target.takeIf { it == EnterExitState.Visible } ?: layer.current
                // 盖住的都收掉；画在它里面的（刚从它上面返回的那页）留着
                _all.removeAll { it !== layer && !it.isInside(layer) && !(it.keeps && it.goal == PageGoal.REST) }
                _all.forEach {
                    if (it === layer || it.isInside(layer)) return@forEach
                    it.covered = true
                    it.current = EnterExitState.PostExit
                }
            }
            PageGoal.CLOSING -> {
                _all.removeAll { it === layer || it.isInside(layer) }
                val below = find(layer.parentId)
                // 没有别的页带着它走了：弹簧的最后一点（不到一个像素）不等
                if (below != null && _all.none { it.moving && it.parentId == below.id }) below.depth = PageDepth()
                if (below != null && !below.moving && below.target == EnterExitState.Visible && _all.none { it.moving && it.parentId == below.id }) {
                    below.current = EnterExitState.Visible
                }
            }
            PageGoal.REST -> Unit
        }
    }

    private fun PageLayer.isInside(outer: PageLayer): Boolean {
        var p = find(parentId)
        var hops = 0
        while (p != null && hops++ < _all.size) {
            if (p === outer) return true
            p = find(p.parentId)
        }
        return false
    }

    /** 播到 [layer] 现在的目标为止。协程取消（中途换了目标）时停在当时的位置和速度上。 */
    suspend fun run(layer: PageLayer) {
        if (!layer.moving) return
        val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
        layer.frame.play("Motion.page") { withFrameNanos { step(layer, it, scale) } }
        finish(layer)
    }
}
