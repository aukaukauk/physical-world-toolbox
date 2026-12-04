package dev.toolbox.core.nav

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.unveilIn
import androidx.compose.animation.veilOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable as navComposable
import androidx.activity.BackEventCompat
import dev.toolbox.ui.theme.LocalPageVisibilityScope
import dev.toolbox.ui.theme.PageMotion
import dev.toolbox.ui.theme.PageTransitions
import dev.toolbox.ui.theme.sharedPage
import kotlin.math.roundToInt

/**
 * 导航图里每个目的地都用这个 `composable` 声明（同名，替代 Navigation 自带的那个）：在页面外面套一层，
 * 提供 [LocalPageVisibilityScope] 并挂上 [sharedPage]，这样页面能从打开它的卡片展开，各页面自己不用写任何东西。
 */
internal fun NavGraphBuilder.composable(
    route: String,
    arguments: List<NamedNavArgument> = emptyList(),
    content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit,
) {
    navComposable(route = route, arguments = arguments) { entry ->
        PageContainer(entry) { content(entry) }
    }
}

@Composable
private fun AnimatedContentScope.PageContainer(
    entry: NavBackStackEntry,
    content: @Composable AnimatedContentScope.() -> Unit,
) {
    val scope = this
    val key = remember(entry) { pageKey(entry) }
    CompositionLocalProvider(LocalPageVisibilityScope provides scope) {
        Box(Modifier.fillMaxSize().sharedPage(key)) { scope.content() }
    }
}

/** 页面在转场里的键：填好参数的路由（`tool/level`、`category/LIGHT`、`source/…`），和卡片上 [Routes] 拼出来的一致。 */
internal fun pageKey(entry: NavBackStackEntry): String? {
    val pattern = entry.destination.route ?: return null
    val args = entry.arguments
    return fillRoute(pattern) { name -> args?.getString(name) }
}

/** 把路由模板里的 `{参数}` 换成参数值；缺的参数原样留着（这样的键不会和任何卡片对上）。 */
internal fun fillRoute(pattern: String, arg: (String) -> String?): String =
    ROUTE_ARG.replace(pattern) { match -> arg(match.groupValues[1]) ?: match.value }

private val ROUTE_ARG = Regex("""\{([^}]+)\}""")

/**
 * 导航图的转场：从卡片打开的页面走容器变换（由卡片和页面上的共享边界完成，这里让两页本身不动），
 * 其余整屏横向滑动；返回手势拖动时换成可拖动的线性时间轴。规则见 `ui/theme/Transitions.kt` 开头。
 */
internal class PageTransitionSpec(
    private val transitions: PageTransitions,
    private val reduced: Boolean,
) {
    /** 从卡片打开的页面（返回栈条目 id）。关闭时据此决定收回卡片；进程重建后清空，自然退回横向滑动。 */
    private val openedFromCard = LinkedHashSet<String>()

    private fun opensFromCard(target: NavBackStackEntry): Boolean {
        val key = pageKey(target) ?: return false
        if (!transitions.hasCard(key)) return false
        openedFromCard += target.id
        // 返回栈很浅；只留最近的几十个，免得一直涨
        while (openedFromCard.size > MAX_REMEMBERED) openedFromCard.remove(openedFromCard.first())
        return true
    }

    private fun closesIntoCard(closing: NavBackStackEntry): Boolean = closing.id in openedFromCard

    /** 记下本次转场：[page] 是展开或收起的那一页，为 null 表示不走容器变换（这时所有卡片都不配对）。 */
    private fun begin(page: NavBackStackEntry?, predictive: Boolean) {
        transitions.predictiveBack = predictive
        transitions.activeKey = page?.let(::pageKey)
    }

    val enter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
        val card = !reduced && opensFromCard(targetState)
        begin(targetState.takeIf { card }, predictive = false)
        when {
            reduced -> EnterTransition.None
            // 页面在共享边界里从卡片展开；万一卡片没对上，至少淡入，不会硬切
            card -> fadeIn(tween(PAGE_FALLBACK_FADE_MILLIS))
            else -> slideIntoContainer(SlideDirection.Start, PageMotion.SlideOffset)
        }
    }

    val exit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
        when {
            reduced -> ExitTransition.None
            // 下面这页原地不动，等上面展开完
            closesIntoCard(targetState) -> ExitTransition.KeepUntilTransitionsFinished
            else -> slideOutOfContainer(SlideDirection.Start, PageMotion.SlideOffset) { parallax(it) } +
                veilOut(PageMotion.slide(), PageMotion.Veil)
        }
    }

    val popEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
        val card = !reduced && closesIntoCard(initialState)
        begin(initialState.takeIf { card }, predictive = false)
        when {
            reduced -> EnterTransition.None
            card -> EnterTransition.None
            else -> slideIntoContainer(SlideDirection.End, PageMotion.SlideOffset) { parallax(it) } +
                unveilIn(PageMotion.slide(), PageMotion.Veil)
        }
    }

    val popExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
        when {
            reduced -> ExitTransition.None
            closesIntoCard(initialState) -> fadeOut(tween(PAGE_FALLBACK_FADE_MILLIS, delayMillis = PAGE_FALLBACK_FADE_DELAY))
            else -> slideOutOfContainer(SlideDirection.End, PageMotion.SlideOffset)
        }
    }

    /** 返回手势拖动：下面那页。[swipeEdge] 是 [BackEventCompat.EDGE_LEFT] / [BackEventCompat.EDGE_RIGHT]（和 NavigationEvent 的取值相同）。 */
    val predictivePopEnter: AnimatedContentTransitionScope<NavBackStackEntry>.(Int) -> EnterTransition = { swipeEdge ->
        val card = !reduced && closesIntoCard(initialState)
        begin(initialState.takeIf { card }, predictive = true)
        when {
            reduced -> EnterTransition.None
            card -> EnterTransition.None
            // 从哪边划进来，下面那页就从那边错开着露出来
            else -> slideInHorizontally(PageMotion.predictive()) { w ->
                if (swipeEdge == BackEventCompat.EDGE_RIGHT) parallax(w) else -parallax(w)
            } + unveilIn(PageMotion.predictive(), PageMotion.Veil)
        }
    }

    /** 返回手势拖动：当前页跟着手指往划的方向走（从右边缘划就往左走），松手后线性走完。 */
    val predictivePopExit: AnimatedContentTransitionScope<NavBackStackEntry>.(Int) -> ExitTransition = { swipeEdge ->
        begin(initialState.takeIf { !reduced && closesIntoCard(initialState) }, predictive = true)
        when {
            reduced -> ExitTransition.None
            closesIntoCard(initialState) ->
                fadeOut(tween(PAGE_FALLBACK_FADE_MILLIS, delayMillis = PAGE_FALLBACK_FADE_DELAY))
            else -> slideOutHorizontally(PageMotion.predictive()) { w ->
                if (swipeEdge == BackEventCompat.EDGE_RIGHT) -w else w
            }
        }
    }

    private fun parallax(width: Int): Int = (width * PageMotion.Parallax).roundToInt()

    private companion object {
        const val MAX_REMEMBERED = 32
        const val PAGE_FALLBACK_FADE_MILLIS = 150
        const val PAGE_FALLBACK_FADE_DELAY = 200
    }
}
