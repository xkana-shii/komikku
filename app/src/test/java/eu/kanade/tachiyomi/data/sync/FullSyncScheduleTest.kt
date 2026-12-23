package eu.kanade.tachiyomi.data.sync

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

/**
 * SY-specific file
 *
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1708). The boundary cases are what these catch: a
 * net that is still daily (six days would be due), and one that fires on a full sync that is exactly
 * a week old (the comparison must be strict).
 */
class FullSyncScheduleTest {

    private val now = Instant.fromEpochMilliseconds(1_800_000_000_000)

    private fun due(
        cursor: Long = 5,
        requested: Boolean = false,
        lastFull: Instant? = now - 1.hours,
        settingsRecorded: Boolean = true,
    ) = fullSyncDue(cursor, requested, lastFull?.toEpochMilliseconds() ?: 0, settingsRecorded, now)

    @Test
    fun `a full sync exactly a week old is not yet due`() {
        assertFalse(due(lastFull = now - 7.days))
    }

    @Test
    fun `a full sync a moment over a week old is due`() {
        assertTrue(due(lastFull = now - 7.days - 1.milliseconds))
    }

    @Test
    fun `a full sync from six days ago is not due`() {
        assertFalse(due(lastFull = now - 6.days))
    }

    @Test
    fun `a full sync from eight days ago is due`() {
        assertTrue(due(lastFull = now - 8.days))
    }

    @Test
    fun `the first sync is full`() {
        assertTrue(due(cursor = 0))
    }

    @Test
    fun `a sync the server asked for is full`() {
        assertTrue(due(requested = true))
    }

    @Test
    fun `a device that never finished a full sync is due`() {
        assertTrue(due(lastFull = null))
    }

    @Test
    fun `a recent full sync with a cursor is not due`() {
        assertFalse(due())
    }

    @Test
    fun `a device that never recorded its settings is due`() {
        // a delta does not carry the server's settings, so they have to be adopted before uploading
        assertTrue(due(settingsRecorded = false))
    }

    // KUN -->
    private fun inProgress(
        lastAttempt: Instant?,
        backoff: Duration = 24.hours,
    ) = fullSyncAttemptInProgress(lastAttempt?.toEpochMilliseconds() ?: 0L, now, backoff)

    private fun suppress(
        needsFull: Boolean = true,
        forceFull: Boolean = false,
        forcePush: Boolean = false,
        lastAttempt: Instant? = now - 1.hours,
    ) = shouldSuppressFullSync(needsFull, forceFull, forcePush, lastAttempt?.toEpochMilliseconds() ?: 0L, now)

    @Test
    fun `no attempt marker means no attempt is in progress`() {
        assertFalse(inProgress(null))
    }

    @Test
    fun `an attempt marker inside the backoff window is in progress`() {
        assertTrue(inProgress(now - 1.hours))
        assertTrue(inProgress(now - 23.hours - 59.milliseconds))
    }

    @Test
    fun `an attempt marker exactly at the backoff boundary is no longer in progress`() {
        // the comparison is strict: at exactly the window the retry is allowed again
        assertFalse(inProgress(now - 24.hours))
    }

    @Test
    fun `an attempt marker past the backoff window is not in progress`() {
        assertFalse(inProgress(now - 24.hours - 1.milliseconds))
    }

    @Test
    fun `a future attempt timestamp counts as in progress`() {
        // a clock correction can make the marker look like it was written in the future; it has
        // not expired, so it stays active
        assertTrue(inProgress(now + 1.hours))
    }

    @Test
    fun `a custom backoff window is honoured`() {
        assertTrue(inProgress(now - 2.hours, backoff = 3.hours))
        assertFalse(inProgress(now - 2.hours, backoff = 1.hours))
    }

    @Test
    fun `an unfinished full sync suppresses the next one`() {
        assertTrue(suppress())
    }

    @Test
    fun `without an attempt marker a due full sync is never suppressed`() {
        assertFalse(suppress(lastAttempt = null))
    }

    @Test
    fun `an expired attempt marker never suppresses`() {
        assertFalse(suppress(lastAttempt = now - 25.hours))
    }

    @Test
    fun `an explicit force-full bypasses the suppression`() {
        assertFalse(suppress(forceFull = true))
    }

    @Test
    fun `an explicit force-push bypasses the suppression`() {
        assertFalse(suppress(forcePush = true))
    }

    @Test
    fun `a delta sync is never suppressed`() {
        assertFalse(suppress(needsFull = false))
    }
    // KUN <--
}
