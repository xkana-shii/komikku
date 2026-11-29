// KUN -->
// The first and last index a long-press range selection spans, read from the list as it is *now*.
//
// The selection itself survives a reload, a search, a filter or a re-sort, but the indexes do not: the
// rows are remembered by id, while the indexes stored at the previous selection point into the list of
// that moment. When the list gets shorter, a later long press either selected the wrong rows or walked
// off the end of it (`chapters[it]`, `items[it]`) and crashed.
//
// Komikku's `bc1aae9559` fixed this at each call site by recomputing the two indexes from the current
// list before the range branch; the fork keeps the same rule in one place here so all three long-press
// selections (history, updates, a manga's chapter list) share it and it can be unit-tested.
// KUN <--
package eu.kanade.tachiyomi.ui.selection

/**
 * The first and last index of a selected row in a list, as stored by long-press range selection.
 *
 * Both are `-1` when no selected row is left in the list.
 */
data class SelectionBounds(val first: Int, val last: Int) {
    /** No selected row is left in the list, so the next selection starts a new one instead of extending this. */
    val isEmpty: Boolean get() = first < 0
}

/**
 * The bounds of [selected] in this list, addressed by [id].
 *
 * A selected id that the list no longer holds contributes nothing, so a selection whose rows were all
 * filtered out resolves to `-1, -1` rather than to the indexes it had before.
 */
fun <T> List<T>.selectionBounds(id: (T) -> Long, selected: Collection<Long>): SelectionBounds =
    SelectionBounds(
        first = indexOfFirst { id(it) in selected },
        last = indexOfLast { id(it) in selected },
    )
