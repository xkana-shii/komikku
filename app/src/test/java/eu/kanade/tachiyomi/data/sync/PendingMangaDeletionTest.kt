package eu.kanade.tachiyomi.data.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * The queued manga deletions are a preference written by every build that shipped the feature, so the
 * decoding has to survive the format change: an entry that no longer decodes is a deletion that is
 * never sent, which leaves a peer showing a manga this device removed. What these catch: a bare key
 * from an older build read as untimed garbage (or dropped), a timestamp read out of a key that never
 * had one, and a timed entry losing its key.
 */
class PendingMangaDeletionTest {

    @Test
    fun `a timed entry round-trips`() {
        val entry = PendingMangaDeletion("1|/a", 1_700_000_000).encode()

        assertEquals(PendingMangaDeletion("1|/a", 1_700_000_000), parsePendingMangaDeletion(entry))
    }

    @Test
    fun `a bare key from an older build is read as untimed`() {
        // This is exactly what every earlier build wrote, including a url that holds a separator.
        assertEquals(PendingMangaDeletion("1|/a", null), parsePendingMangaDeletion("1|/a"))
        assertEquals(PendingMangaDeletion("3|/a|b", null), parsePendingMangaDeletion("3|/a|b"))
    }

    @Test
    fun `a key without a separator is not a manga key`() {
        assertNull(parsePendingMangaDeletion("no-separator"))
        assertNull(parsePendingMangaDeletion("abc|/a"))
        assertNull(parsePendingMangaDeletion("1|"))
    }

    @Test
    fun `a timed entry whose key is not a manga key is dropped`() {
        assertNull(parsePendingMangaDeletion("@1700|no-separator"))
        assertNull(parsePendingMangaDeletion("@1"))
    }

    @Test
    fun `a deletion without a time is written back as the bare key`() {
        assertEquals("1|/a", PendingMangaDeletion("1|/a", null).encode())
        // 0 means "the row was never touched", which is no time to compare with either
        assertEquals("1|/a", PendingMangaDeletion("1|/a", 0).encode())
    }
}
