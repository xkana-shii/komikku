package tachiyomi.presentation.core.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

// KNS -->
/**
 * Saves which items are on screen, not only the row number Compose saves, so a list comes back to the same content
 * after the app was closed in the background even if items were added, removed or moved above it meanwhile.
 *
 * [keys] identify the last items of the list, in order; the items before them (headers, search bars) aren't counted.
 * A null key is never used as an anchor, which sticky headers need. A list left at its very top stays at the top.
 */
@Composable
fun KeepScrollPlace(state: LazyListState, keys: List<String?>) {
    KeepScrollPlace(
        keys = keys,
        isAtTop = { state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0 },
        itemCount = { state.layoutInfo.totalItemsCount },
        visibleItems = { state.layoutInfo.visibleItemsInfo.map { it.index to it.offset } },
        isScrolling = { state.isScrollInProgress },
        scrollTo = state::requestScrollToItem,
    )
}

@Composable
fun KeepScrollPlace(state: LazyGridState, keys: List<String?>) {
    KeepScrollPlace(
        keys = keys,
        isAtTop = { state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0 },
        itemCount = { state.layoutInfo.totalItemsCount },
        visibleItems = { state.layoutInfo.visibleItemsInfo.map { it.index to it.offset.y } },
        isScrolling = { state.isScrollInProgress },
        scrollTo = state::requestScrollToItem,
    )
}

@Composable
private fun KeepScrollPlace(
    keys: List<String?>,
    isAtTop: () -> Boolean,
    itemCount: () -> Int,
    visibleItems: () -> List<Pair<Int, Int>>,
    isScrolling: () -> Boolean,
    scrollTo: (index: Int, scrollOffset: Int) -> Unit,
) {
    val place = rememberSaveable(saver = ScrollPlace.Saver) { ScrollPlace(pending = null) }
    val currentKeys by rememberUpdatedState(keys)
    SideEffect {
        place.capture = {
            if (isAtTop()) emptyList() else captureAnchors(visibleItems(), itemCount(), currentKeys)
        }
    }
    LaunchedEffect(place) {
        val anchors = place.pending ?: return@LaunchedEffect
        // The content usually loads after the screen shows
        val content = snapshotFlow {
            when {
                isScrolling() -> null
                currentKeys.isEmpty() || itemCount() < currentKeys.size -> LoadingContent
                else -> itemCount() to currentKeys
            }
        }
            .takeWhile { it != null }
            .filterNot { it == LoadingContent }
            .filterNotNull()
        val scrollToAnchors: (Pair<Int, List<String?>>) -> Unit = { (total, keys) ->
            resolveAnchors(anchors, keys)?.let { (index, offset) -> scrollTo(total - keys.size + index, -offset) }
        }
        content.firstOrNull()?.let(scrollToAnchors)
        place.pending = null
        // Rows above the content can still come and go while the screen settles. A touch ends it.
        withTimeoutOrNull(SETTLE_TIME) { content.collect(scrollToAnchors) }
    }
}

private val LoadingContent = 0 to emptyList<String?>()
private val SETTLE_TIME = 2.seconds

private class ScrollPlace(var pending: List<ScrollAnchor>?) {
    var capture: () -> List<ScrollAnchor> = { emptyList() }

    companion object {
        val Saver = Saver<ScrollPlace, ArrayList<String>>(
            save = { place ->
                (place.pending ?: place.capture())
                    .takeIf { it.isNotEmpty() }
                    ?.mapTo(ArrayList()) { "${it.index}|${it.offset}|${it.key}" }
            },
            restore = { saved ->
                ScrollPlace(
                    pending = saved.mapNotNull {
                        val (index, offset, key) = it.split("|", limit = 3).takeIf { parts -> parts.size == 3 }
                            ?: return@mapNotNull null
                        ScrollAnchor(key, index.toInt(), offset.toInt())
                    },
                )
            },
        )
    }
}

/** An item that was on screen: its position among the keys, and its distance in pixels from the top of the list. */
internal data class ScrollAnchor(val key: String, val index: Int, val offset: Int)

internal fun captureAnchors(
    visibleItems: List<Pair<Int, Int>>,
    itemCount: Int,
    keys: List<String?>,
): List<ScrollAnchor> {
    val leading = itemCount - keys.size
    if (leading < 0) return emptyList()
    return visibleItems.mapNotNull { (index, offset) ->
        keys.getOrNull(index - leading)?.let { ScrollAnchor(it, index - leading, offset) }
    }
}

/**
 * Finds where the content of [anchors] is now: the index in [keys] to scroll to and its distance from the top.
 *
 * The items on screen can have moved differently, e.g. one of them got a new chapter and went to the top. So the
 * position follows how far most of them moved, instead of one item that may be the one that went away.
 */
internal fun resolveAnchors(anchors: List<ScrollAnchor>, keys: List<String?>): Pair<Int, Int>? {
    val indexes = HashMap<String, Int>(keys.size)
    keys.forEachIndexed { index, key -> if (key != null) indexes.putIfAbsent(key, index) }
    val found = anchors.mapNotNull { anchor -> indexes[anchor.key]?.let { anchor to it } }
    if (found.isEmpty()) return null
    val shifts = found.map { (anchor, index) -> index - anchor.index }.sorted()
    val shift = shifts[shifts.size / 2]
    val (anchor, index) = found.first { (anchor, index) -> index - anchor.index == shift }
    return index to anchor.offset
}
// KNS <--
