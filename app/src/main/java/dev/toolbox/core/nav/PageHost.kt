package dev.toolbox.core.nav

import androidx.collection.mutableObjectFloatMapOf
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.updateTransition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.LocalOwnersProvider
import androidx.navigation.createGraph
import androidx.navigation.get
import androidx.navigation.compose.composable as navComposable

/** 一页的内容。 */
internal typealias PageContent = @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit

/** 导航图的声明：每个目的地用 [composable] 登记路由和内容。 */
internal class PageGraphBuilder(
    private val builder: NavGraphBuilder,
    private val pages: MutableMap<String, PageContent>,
) {
    /**
     * 声明一页。在页面外面套上转场需要的那一层（[PageContainer]），页面能从打开它的卡片展开，各页面自己不用写任何东西。
     */
    fun composable(route: String, arguments: List<NamedNavArgument> = emptyList(), content: PageContent) {
        // 导航库只拿它认路由；内容由 PageHost 自己画
        builder.navComposable(route = route, arguments = arguments) { }
        pages[route] = { entry -> PageContainer(entry) { content(entry) } }
    }
}

/**
 * 显示返回栈最上面的那一页，换页时播 [spec] 里的转场。页面栈、生命周期、状态保存都还是导航库的，
 * 这里只替掉它的 `NavHost` 播转场的那一段。
 *
 * 原因是打断：页面还没展开完就返回时，自带的 `NavHost` 把展开的动画倒着放一遍，开头慢、最后一下塌到卡片，
 * 和正常的收回完全不是一个样子。这里用普通的 [updateTransition]，换目标时从现在的位置、带着现在的速度掉头，走的还是收回的曲线。
 *
 * 系统返回由每一页自己登记（见 `rememberNavigator`），这里不处理；没有预测性返回，也不支持对话框目的地。
 */
@Composable
internal fun PageHost(
    navController: NavHostController,
    startDestination: String,
    spec: PageTransitionSpec,
    modifier: Modifier = Modifier,
    graph: PageGraphBuilder.() -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val viewModelStoreOwner = checkNotNull(LocalViewModelStoreOwner.current) { "PageHost 外面要有 ViewModelStoreOwner" }
    val pages = remember(navController) { HashMap<String, PageContent>() }
    // 必须在设导航图之前
    navController.setViewModelStore(viewModelStoreOwner.viewModelStore)
    navController.graph = remember(navController, startDestination) {
        navController.createGraph(startDestination) { PageGraphBuilder(this, pages).graph() }
    }
    val navigator = remember(navController) { navController.navigatorProvider[ComposeNavigator::class] }
    DisposableEffect(navController, lifecycleOwner) {
        navController.setLifecycleOwner(lifecycleOwner)
        onDispose { }
    }

    val saveable = rememberSaveableStateHolder()
    val backStack by navigator.backStack.collectAsState()
    val visible by navController.visibleEntries.collectAsState()
    val top by remember { derivedStateOf { visible.lastOrNull() } }
    val entry = top ?: return
    DisposableEffect(navigator) {
        onDispose { visible.forEach(navigator::onTransitionComplete) }
    }

    // 往里走的页面盖在上面，返回时下面那页垫在底下
    val zIndices = remember { mutableObjectFloatMapOf<String>() }
    val transition = updateTransition(entry, label = "page")
    transition.AnimatedContent(
        modifier = modifier,
        transitionSpec = {
            val from = zIndices.getOrPut(initialState.id) { 0f }
            // 离开的那页已经不在返回栈里，就是返回
            val pop = backStack.none { it.id == initialState.id }
            val to = if (pop) from - 1f else from + 1f
            zIndices[targetState.id] = to
            when {
                // 离开的那页已经没了（返回栈被整个换掉）：没有转场可播
                visible.none { it.id == initialState.id } ->
                    ContentTransform(EnterTransition.None, ExitTransition.None, to, sizeTransform = null)
                pop -> ContentTransform(spec.popEnter(this), spec.popExit(this), to, sizeTransform = null)
                else -> ContentTransform(spec.enter(this), spec.exit(this), to, sizeTransform = null)
            }
        },
        contentAlignment = Alignment.TopStart,
        contentKey = { it.id },
    ) { shown ->
        // 同一页换了参数时返回栈里是新的条目，id 不变
        val current = visible.lastOrNull { it.id == shown.id } ?: shown
        current.LocalOwnersProvider(saveable) {
            pages[current.destination.route]?.invoke(this@AnimatedContent, current)
        }
    }
    // 转场走完才把上面这页推到 RESUMED、把离开的那页真正收掉
    LaunchedEffect(transition.currentState, transition.targetState, entry) {
        if (transition.currentState == transition.targetState && transition.targetState == entry) {
            visible.forEach(navigator::onTransitionComplete)
            zIndices.removeIf { id, _ -> id != entry.id }
        }
    }
}
