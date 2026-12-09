package eu.kanade.tachiyomi.data.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * The queued source-category deletions are a preference written by every build that shipped the
 * feature, so the decoding has to survive the format change: an entry that no longer decodes is a
 * deletion that is never sent, which leaves a peer showing a category this device removed. What
 * these catch: a bare uid from an older build read as untimed garbage (or dropped), a timestamp read
 * out of a uid that never had one, and a timed entry losing its uid.
 */
class PendingSourceCategoryDeletionTest {

    @Test
    fun `a timed entry round-trips`() {
        val deletion = PendingSourceCategoryDeletion(uid = 7, atSeconds = 1_700_000_000)

        assertEquals("7|1700000000", deletion.encode())
        assertEquals(deletion, PendingSourceCategoryDeletion.decode(deletion.encode()))
    }

    @Test
    fun `an entry stored before it had a time reads without one`() {
        assertEquals(PendingSourceCategoryDeletion(uid = 7, atSeconds = null), PendingSourceCategoryDeletion.decode("7"))
        assertEquals("7", PendingSourceCategoryDeletion(uid = 7, atSeconds = null).encode())
    }

    @Test
    fun `an entry that is not a uid does not decode`() {
        assertNull(PendingSourceCategoryDeletion.decode("x|1"))
        assertNull(PendingSourceCategoryDeletion.decode(""))
        assertNull(PendingSourceCategoryDeletion.decode("7|1|2"))
    }
}
