package eu.kanade.tachiyomi.ui.selection

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The long-press range selection stores the first and last *index* of the selected rows, but the rows
 * themselves are remembered by id and stay selected across a reload, a search, a filter or a re-sort.
 * The stored indexes therefore go stale as soon as the list changes, and the range branch of
 * `toggleSelection` reads the list at them (`chapters[it]`, `items[it]`) — so a stale index past the
 * end of a shorter list crashed, and a stale index inside it selected the wrong rows.
 *
 * Komikku's `bc1aae9559` fixed that by recomputing both indexes from the current list before the range
 * branch, in history, updates, the chapter list and the library update errors. This fork keeps the rule
 * in [selectionBounds]; these tests pin its answers, and the last one pins that the three long-press
 * selections still call it instead of trusting the stored indexes.
 */
class SelectionBoundsTest {

    private data class Row(val id: Long)

    private fun rows(vararg ids: Long) = ids.map(::Row)

    @Test
    fun `bounds are the first and last selected row of the current list`() {
        val bounds = rows(1, 2, 3, 4, 5).selectionBounds({ it.id }, setOf(2L, 4L))

        assertEquals(1, bounds.first)
        assertEquals(3, bounds.last)
        assertFalse(bounds.isEmpty)
    }

    @Test
    fun `a single selected row is its own first and last`() {
        val bounds = rows(7, 8, 9).selectionBounds({ it.id }, setOf(8L))

        assertEquals(1, bounds.first)
        assertEquals(1, bounds.last)
    }

    @Test
    fun `no selection has no bounds`() {
        val bounds = rows(1, 2, 3).selectionBounds({ it.id }, emptySet())

        assertEquals(-1, bounds.first)
        assertEquals(-1, bounds.last)
        assertTrue(bounds.isEmpty)
    }

    @Test
    fun `a selection whose rows all left the list has no bounds`() {
        // The rows were at 5 and 15 of a long list and are still selected, but a filter left four other
        // rows. Trusting those indexes is what crashed: the range branch reads the list at them.
        val filtered = rows(20, 21, 22, 23)

        val bounds = filtered.selectionBounds({ it.id }, setOf(5L, 15L))

        assertEquals(-1, bounds.first)
        assertEquals(-1, bounds.last)
        assertTrue(bounds.isEmpty, "a selection with no visible row must start a new range, not extend the old one")
    }

    @Test
    fun `bounds stay inside a list that shrank around the selection`() {
        // The stored range was 5..15 in a longer list; the current list is four rows, all of them still
        // selected, so the bounds are 0..3 — inside it. The ids 14 and 20 that left the list contribute
        // nothing, which is what keeps the bounds from pointing past its end.
        val bounds = rows(10, 11, 12, 13).selectionBounds({ it.id }, setOf(10L, 11L, 12L, 13L, 14L, 20L))

        assertEquals(0, bounds.first)
        assertEquals(3, bounds.last)
        assertTrue(bounds.last < 4, "the last bound must stay inside the current list")
    }

    @Test
    fun `every long-press range selection reads its bounds from the current list`() {
        SOURCES.forEach { path ->
            val body = File(path).readText()
                .substringAfter("fun toggleSelection(")
                .substringBefore("\n    fun ")

            val boundsAt = body.indexOf("selectionBounds(")
            val rangeAt = body.indexOf("..<selectedPositions[0]")

            assertTrue(
                rangeAt >= 0,
                "$path no longer has the long-press range branch this guard is about: the scan is stale, not the code",
            )
            assertTrue(
                boundsAt >= 0,
                "$path trusts the stored selectedPositions again: it must recompute them with `selectionBounds` " +
                    "from the current list before the range branch",
            )
            assertTrue(
                boundsAt < rangeAt,
                "$path computes its selection bounds after the range branch, so the branch still reads stale indexes",
            )
        }
    }

    private companion object {
        /** The three long-press range selections in this fork, as `app`-module-relative source paths. */
        val SOURCES = listOf(
            "src/main/java/eu/kanade/tachiyomi/ui/history/HistoryViewModel.kt",
            "src/main/java/eu/kanade/tachiyomi/ui/updates/UpdatesViewModel.kt",
            "src/main/java/eu/kanade/tachiyomi/ui/manga/MangaViewModel.kt",
        )
    }
}
