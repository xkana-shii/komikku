package eu.kanade.presentation.util

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import android.content.res.Configuration
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.ScreenKey
import cafe.adriel.voyager.core.screen.uniqueScreenKey
import cafe.adriel.voyager.core.stack.StackEvent
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.transitions.ScreenTransitionContent
import soup.compose.material.motion.animation.materialSharedAxisX
import soup.compose.material.motion.animation.rememberSlideDistance

// KNS --> Compatibility helpers for fork screens pending direct Navigation 3 conversion.
@Composable
fun isTabletUi(): Boolean = mihon.presentation.core.util.isTabletUi()

fun Configuration.isTabletUi(): Boolean = smallestScreenWidthDp >= 720
// KNS <--

/**
 * For invoking back press to the parent activity
 */
val LocalBackPress: ProvidableCompositionLocal<(() -> Unit)?> = staticCompositionLocalOf { null }

interface Tab : cafe.adriel.voyager.navigator.tab.Tab {
    suspend fun onReselect(navigator: Navigator) {}

    // SY -->
    @Composable
    fun isEnabled(): Boolean = true
    // SY <--
}

abstract class Screen : Screen {

    override val key: ScreenKey = uniqueScreenKey
}

interface AssistContentScreen {
    fun onProvideAssistUrl(): String?
}

@Composable
fun DefaultNavigatorScreenTransition(
    navigator: Navigator,
    modifier: Modifier = Modifier,
) {
    val slideDistance = rememberSlideDistance()
    ScreenTransition(
        navigator = navigator,
        transition = {
            materialSharedAxisX(
                forward = navigator.lastEvent != StackEvent.Pop,
                slideDistance = slideDistance,
            )
        },
        modifier = modifier,
    )
}

@Composable
fun ScreenTransition(
    navigator: Navigator,
    transition: AnimatedContentTransitionScope<Screen>.() -> ContentTransform,
    modifier: Modifier = Modifier,
    content: ScreenTransitionContent = { it.Content() },
) {
    // KMK -->
    // Registered before the content so back handlers inside screens (and nested navigators) keep priority even
    // when everything is composed at once, e.g. after the activity is recreated.
    BackHandler(enabled = navigator.canPop, onBack = navigator::pop)
    // KMK <--

    AnimatedContent(
        targetState = navigator.lastItem,
        transitionSpec = transition,
        modifier = modifier,
        label = "transition",
        // KMK -->
        // Key children by the same key saveableState uses, like Voyager's ScreenTransition. Keying by equality
        // lets two screens sharing a key be composed at once (e.g. a restored copy of an object screen and the
        // object itself), crashing with "Key <screen.key>:transition was used multiple times".
        contentKey = { it.key },
        // KMK <--
    ) { screen ->
        navigator.saveableState("transition", screen) {
            content(screen)
        }
    }
    // KMK: BackHandler moved above AnimatedContent
}
