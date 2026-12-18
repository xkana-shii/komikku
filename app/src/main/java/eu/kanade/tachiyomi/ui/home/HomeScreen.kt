package eu.kanade.tachiyomi.ui.home

import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.material3.adaptive.navigationsuite.rememberNavigationSuiteScaffoldState
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastFilter
import androidx.compose.ui.util.fastForEach
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.result.LocalResultEventBus
import androidx.navigation3.runtime.result.ResultEffect
import eu.kanade.core.preference.asState
import eu.kanade.presentation.more.settings.screen.SettingsMangadexScreen
import eu.kanade.presentation.more.settings.screen.openSettings
import eu.kanade.presentation.util.rememberAnimatedVectorPainter
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.browse.BrowseShowExtensionsEvent
import eu.kanade.tachiyomi.ui.browse.BrowseTab
import eu.kanade.tachiyomi.ui.browse.BrowseTabEvents
import eu.kanade.tachiyomi.ui.history.HistoryTab
import eu.kanade.tachiyomi.ui.library.LibrarySearchEvent
import eu.kanade.tachiyomi.ui.library.LibraryTab
import eu.kanade.tachiyomi.ui.more.MoreTab
import eu.kanade.tachiyomi.ui.updates.UpdatesTab
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.serialization.Serializable
import mihon.app.di.appGraph
import mihon.core.navigation.DownloadQueueRoute
import mihon.core.navigation.LibraryUpdateErrorRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute
import mihon.core.navigation.Navigator
import mihon.core.navigation.NavigatorDisplay
import mihon.core.navigation.predictiveBackPop
import mihon.core.navigation.rememberNavigator
import mihon.core.navigation.rememberPredictiveBackNavEntryDecorator
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Search
import mihon.presentation.core.util.isTabletUi
import soup.compose.material.motion.animation.materialFadeThroughIn
import soup.compose.material.motion.animation.materialFadeThroughOut
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.math.abs

@Serializable
sealed interface TopLevelRoute : NavKey {

    val reselectEventKey: String
        get() = "TabReselectEvent:$this"

    @Composable
    fun options(isSelected: Boolean): TabOptions

    @Serializable
    data object Library : TopLevelRoute {
        @Composable
        override fun options(isSelected: Boolean): TabOptions {
            val image = AnimatedImageVector.animatedVectorResource(R.drawable.animated_library)
            return TabOptions(
                title = stringResource(MR.strings.label_library),
                icon = rememberAnimatedVectorPainter(image, isSelected),
            )
        }
    }

    @Serializable
    data object Updates : TopLevelRoute {
        @Composable
        override fun options(isSelected: Boolean): TabOptions {
            val image = AnimatedImageVector.animatedVectorResource(R.drawable.animated_updates)
            return TabOptions(
                title = stringResource(MR.strings.label_recent_updates),
                icon = rememberAnimatedVectorPainter(image, isSelected),
            )
        }
    }

    @Serializable
    data object History : TopLevelRoute {
        @Composable
        override fun options(isSelected: Boolean): TabOptions {
            val image = AnimatedImageVector.animatedVectorResource(R.drawable.animated_history)
            return TabOptions(
                title = stringResource(MR.strings.label_recent_manga),
                icon = rememberAnimatedVectorPainter(image, isSelected),
            )
        }
    }

    @Serializable
    data object Browse : TopLevelRoute {
        @Composable
        override fun options(isSelected: Boolean): TabOptions {
            val enter = AnimatedImageVector.animatedVectorResource(R.drawable.animated_browse_enter)
            val exit = AnimatedImageVector.animatedVectorResource(R.drawable.animated_browse_exit)
            return TabOptions(
                title = stringResource(MR.strings.browse),
                icon = rememberAnimatedVectorPainter(enter, exit, isSelected),
            )
        }
    }

    @Serializable
    data object More : TopLevelRoute {
        @Composable
        override fun options(isSelected: Boolean): TabOptions {
            val enter = AnimatedImageVector.animatedVectorResource(R.drawable.animated_more_enter)
            val exit = AnimatedImageVector.animatedVectorResource(R.drawable.animated_more_exit)
            return TabOptions(
                title = stringResource(MR.strings.label_more),
                icon = rememberAnimatedVectorPainter(enter, exit, isSelected),
            )
        }
    }
}

@Composable
fun HomeScreen() {
    val tabNavigator = rememberNavigator(TopLevelRoute.Library)
    val navigator = LocalNavigator.current
    val resultEventBus = LocalResultEventBus.current
    val tabletUi = isTabletUi()
    val navigationSuiteType = if (tabletUi) {
        NavigationSuiteType.NavigationRail
    } else {
        NavigationSuiteType.NavigationBar
    }
    val navigationSuiteState = rememberNavigationSuiteScaffoldState()
    // KUN -->
    // The library and updates tabs request the change by posting `ShowBottomNavEvent` on the
    // Navigation 3 result bus; `feedTab` calls `showBottomNav(...)`. Both funnel into the one channel
    // collected below, so `navigationSuiteState` has a single owner and the two callers cannot
    // disagree. Without this consumer the event was sent and dropped: entering selection mode no
    // longer hid the navigation suite, so a tab could be tapped mid-selection and drop the selection.
    ResultEffect<ShowBottomNavEvent> {
        showBottomNavEvent.trySend(it.visible)
    }
    // KUN <--
    LaunchedEffect(navigationSuiteState, tabletUi) {
        if (tabletUi) navigationSuiteState.show()
        showBottomNavEvent.receiveAsFlow().collectLatest { show ->
            if (tabletUi || show) {
                navigationSuiteState.show()
            } else {
                navigationSuiteState.hide()
            }
        }
    }

    // SY -->
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val alwaysShowLabel by remember {
        context.appGraph.uiPreferences.bottomBarLabels.asState(scope)
    }
    // SY <--

    // SY -->
    val showNavUpdates by remember {
        context.appGraph.uiPreferences.showNavUpdates.asState(scope)
    }
    val showNavHistory by remember {
        context.appGraph.uiPreferences.showNavHistory.asState(scope)
    }
    // SY <--

    NavigationSuiteScaffold(
        navigationSuiteType = navigationSuiteType,
        state = navigationSuiteState,
        navigationSuiteColors = NavigationSuiteDefaults.colors(
            navigationRailContainerColor = MaterialTheme.colorScheme
                .surfaceColorAtElevation(3.dp),
        ),
        navigationItemVerticalArrangement = Arrangement.Center,
        navigationItems = {
            // KNS -->
            val enabledTabs = TABS
                // SY -->
                // Keep the updates/history tabs' own visibility preference, which used to live on
                // the tabs themselves (`Tab.isEnabled()`).
                .fastFilter { tab ->
                    when (tab) {
                        TopLevelRoute.Updates -> showNavUpdates
                        TopLevelRoute.History -> showNavHistory
                        else -> true
                    }
                }
            // SY <--
            // KNS <--
            enabledTabs
                .fastForEach {
                    NavigationItem(
                        tab = it,
                        tabNavigator = tabNavigator,
                        navigationSuiteType = navigationSuiteType,
                        // KNS -->
                        swipeTabs = enabledTabs,
                        // KNS <--
                        // SY -->
                        alwaysShowLabel = alwaysShowLabel,
                        // SY <--
                    )
                }
        },
    ) {
        val tabStateHolder = rememberSaveableStateHolder()
        NavigatorDisplay(
            navigator = tabNavigator,
            entryDecorators = listOf(
                remember(tabStateHolder) {
                    NavEntryDecorator { entry ->
                        tabStateHolder.SaveableStateProvider(entry.contentKey) { entry.Content() }
                    }
                },
                rememberPredictiveBackNavEntryDecorator(tabNavigator),
            ),
            transitionSpec = { spec },
            popTransitionSpec = { spec },
            predictivePopTransitionSpec = { predictiveBackPop() },
            entryProvider = entryProvider {
                entry<TopLevelRoute.Library> {
                    LibraryTab()
                }

                entry<TopLevelRoute.Updates> {
                    UpdatesTab()
                }

                entry<TopLevelRoute.History> {
                    HistoryTab()
                }

                entry<TopLevelRoute.Browse> {
                    BrowseTab()
                }

                entry<TopLevelRoute.More> {
                    MoreTab()
                }
            },
        )
    }

    // SY -->
    LaunchedEffect(tabNavigator.current) {
        BrowseTabEvents.onBrowseTabSelected(tabNavigator.current == TopLevelRoute.Browse)
    }
    // SY <--

    ResultEffect<TabEvent> {
        val route = when (it) {
            is TabEvent.Library -> {
                if (it.query != null) resultEventBus.sendResult(LibrarySearchEvent(it.query))
                TopLevelRoute.Library
            }
            TabEvent.Updates -> TopLevelRoute.Updates
            TabEvent.History -> TopLevelRoute.History
            is TabEvent.Browse -> {
                if (it.toExtensions) resultEventBus.sendResult(BrowseShowExtensionsEvent)
                TopLevelRoute.Browse
            }
            is TabEvent.More -> TopLevelRoute.More
        }
        tabNavigator.replaceAll(route)

        if (it is TabEvent.Library && it.mangaIdToOpen != null) {
            navigator.push(MangaRoute(it.mangaIdToOpen))
        }
        if (it is TabEvent.More) {
            if (it.toDownloads) {
                navigator.push(DownloadQueueRoute)
                // KMK -->
            } else if (it.toLibraryUpdateErrors) {
                navigator.push(LibraryUpdateErrorRoute)
            } else if (it.toMangadexSettings) {
                navigator.openSettings(SettingsMangadexScreen, tabletUi)
                // KMK <--
            }
        }
    }
}

@Composable
private fun NavigationItem(
    tab: TopLevelRoute,
    tabNavigator: Navigator,
    navigationSuiteType: NavigationSuiteType,
    // KNS -->
    swipeTabs: List<TopLevelRoute>,
    // KNS <--
    // SY -->
    alwaysShowLabel: Boolean,
    // SY <--
) {
    val resultEventBus = LocalResultEventBus.current
    val selected = tabNavigator.current == tab
    val options = tab.options(selected)

    NavigationSuiteItem(
        // KNS -->
        modifier = if (navigationSuiteType == NavigationSuiteType.NavigationBar) {
            Modifier.bottomBarSwipe(swipeTabs, tabNavigator)
        } else {
            Modifier
        },
        // KNS <--
        navigationSuiteType = navigationSuiteType,
        selected = selected,
        onClick = {
            if (!selected) {
                tabNavigator.replaceAll(tab)
            } else {
                resultEventBus.sendResult(
                    resultKey = tab.reselectEventKey,
                    result = Unit,
                )
            }
        },
        icon = {
            Icon(
                painter = options.icon,
                contentDescription = options.title,
            )
        },
        label = if (
            // SY -->
            alwaysShowLabel ||
            // SY <--
            selected
        ) {
            {
                Text(
                    text = options.title,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            null
        },
        badge = tabBadge(tab),
    )
}

// KNS -->
@Composable
private fun Modifier.bottomBarSwipe(tabs: List<TopLevelRoute>, navigator: Navigator): Modifier {
    val thresholdPx = with(LocalDensity.current) { BottomBarSwipe.THRESHOLD_DP.dp.toPx() }
    val currentTabs by rememberUpdatedState(tabs)
    val currentTab by rememberUpdatedState(navigator.current)
    return pointerInput(thresholdPx) {
        var dragX = 0f
        var dragY = 0f
        var handled = false
        fun reset() {
            dragX = 0f
            dragY = 0f
            handled = false
        }
        detectDragGestures(
            onDragStart = { reset() },
            onDragEnd = { reset() },
            onDragCancel = { reset() },
        ) { _, dragAmount ->
            if (handled) return@detectDragGestures
            dragX += dragAmount.x
            dragY += dragAmount.y
            val tabs = currentTabs
            val target = BottomBarSwipe.targetIndex(
                tabCount = tabs.size,
                currentIndex = tabs.indexOf(currentTab),
                dragX = dragX,
                dragY = dragY,
                thresholdPx = thresholdPx,
            ) ?: return@detectDragGestures
            handled = true
            navigator.replaceAll(tabs[target])
        }
    }
}

internal object BottomBarSwipe {
    const val THRESHOLD_DP = 48

    fun targetIndex(tabCount: Int, currentIndex: Int, dragX: Float, dragY: Float, thresholdPx: Float): Int? {
        if (currentIndex !in 0 until tabCount) return null
        if (abs(dragX) < thresholdPx || abs(dragX) <= abs(dragY)) return null
        val target = if (dragX < 0) currentIndex + 1 else currentIndex - 1
        return target.takeIf { it in 0 until tabCount }
    }
}
// KNS <--

@Composable
private fun tabBadge(tab: TopLevelRoute): (@Composable () -> Unit)? {
    val context = LocalContext.current
    val count by produceState(initialValue = 0, tab) {
        val graph = context.appGraph
        when (tab) {
            is TopLevelRoute.Updates -> {
                combine(
                    graph.libraryPreferences.newShowUpdatesCount.changes(),
                    graph.libraryPreferences.newUpdatesCount.changes(),
                ) { show, count ->
                    if (show) count else 0
                }
                    .collectLatest { value = it }
            }

            is TopLevelRoute.Browse -> {
                graph.sourcePreferences.extensionUpdatesCount.changes()
                    .collectLatest { value = it }
            }

            else -> value = 0
        }
    }
    if (count <= 0) return null
    return {
        Badge {
            val desc = when (tab) {
                is TopLevelRoute.Updates -> pluralStringResource(
                    MR.plurals.notification_chapters_generic,
                    count = count,
                    count,
                )

                is TopLevelRoute.Browse -> pluralStringResource(
                    MR.plurals.update_check_notification_ext_updates,
                    count = count,
                    count,
                )

                else -> null
            }
            Text(
                text = count.toString(),
                modifier = Modifier.semantics {
                    if (desc != null) contentDescription = desc
                },
            )
        }
    }
}

// KUN -->
/**
 * Requests a bottom-navigation change from outside the tab host (selection mode in the library and
 * updates tabs, which hide the bar while selecting).
 */
suspend fun showBottomNav(show: Boolean) {
    showBottomNavEvent.send(show)
}

/**
 * Conflated so a non-suspending writer — the `ResultEffect<ShowBottomNavEvent>` consumer above —
 * can always post the latest request with `trySend`: on a rendezvous channel that call only
 * succeeds while the collector is suspended in `receive`, so an event sent between two collections
 * would be dropped. Only the newest visibility matters, so nothing is lost.
 */
private val showBottomNavEvent = Channel<Boolean>(Channel.CONFLATED)
// KUN <--

sealed interface TabEvent {
    data class Library(val mangaIdToOpen: Long? = null, val query: String? = null) : TabEvent
    data object Updates : TabEvent
    data object History : TabEvent
    data class Browse(val toExtensions: Boolean = false) : TabEvent

    data class More(
        val toDownloads: Boolean,
        // KMK -->
        val toLibraryUpdateErrors: Boolean = false,
        val toMangadexSettings: Boolean = false,
        // KMK <--
    ) : TabEvent
}

@Suppress("ConstPropertyName")
private const val TabFadeDuration = 200

// KUN -->
/**
 * Posted on the result bus by the library and updates tabs: `visible = false` while their selection
 * mode is on, so the navigation suite hides. Consumed by `HomeScreen`, which forwards it to
 * `showBottomNavEvent`.
 */
data class ShowBottomNavEvent(val visible: Boolean)
// KUN <--

data class TabOptions(
    val title: String,
    val icon: Painter,
)

private val spec = materialFadeThroughIn(
    initialScale = 1f,
    durationMillis = TabFadeDuration,
) togetherWith materialFadeThroughOut(durationMillis = TabFadeDuration)

private val TABS: List<TopLevelRoute> = listOf(
    TopLevelRoute.Library,
    TopLevelRoute.Updates,
    TopLevelRoute.History,
    TopLevelRoute.Browse,
    TopLevelRoute.More,
)
