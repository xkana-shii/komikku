package eu.kanade.tachiyomi.data.sync

import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * SY-specific file
 *
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1708). A full sync is a safety net against what a
 * delta cannot show — a peer's row that never came back — so it repeats weekly instead of daily:
 * a whole library in one request is large enough that doing it every day costs more than the net is
 * worth.
 */
private val FULL_SYNC_INTERVAL = 7.days

/** A device with no settings record has to adopt the server's settings before it uploads any of its own. */
internal fun fullSyncDue(
    cursor: Long,
    fullRequested: Boolean,
    lastFullSyncMillis: Long,
    settingsRecorded: Boolean,
    now: Instant,
): Boolean =
    cursor == 0L ||
        fullRequested ||
        !settingsRecorded ||
        lastFullSyncMillis == 0L ||
        now - Instant.fromEpochMilliseconds(lastFullSyncMillis) > FULL_SYNC_INTERVAL

// KUN -->
/** How long a full sync that died partway through suppresses the next automatic full sync. */
internal val FULL_SYNC_FAILURE_BACKOFF = 24.hours

/**
 * Whether a full sync attempt is still considered in progress.
 *
 * A persisted attempt marker (written before the full sync starts, cleared when it settles) is
 * proof the previous attempt never completed — most often because the process died mid-sync.
 * The marker suppresses retries only while it is younger than [backoff]; a timestamp in the
 * future (a clock correction) counts as active, and 0 (never attempted) is inactive.
 */
internal fun fullSyncAttemptInProgress(
    lastAttemptMillis: Long,
    now: Instant,
    backoff: Duration = FULL_SYNC_FAILURE_BACKOFF,
): Boolean {
    if (lastAttemptMillis <= 0L) return false
    return now - Instant.fromEpochMilliseconds(lastAttemptMillis) < backoff
}

/**
 * Whether the scheduler must skip a due full sync because a previous one died inside the backoff
 * window. An explicit force-full or force-push is the user asking for exactly this work, so it
 * bypasses the suppression; a delta ([needsFull] false) is never suppressed either.
 */
internal fun shouldSuppressFullSync(
    needsFull: Boolean,
    forceFull: Boolean,
    forcePush: Boolean,
    lastAttemptMillis: Long,
    now: Instant,
    backoff: Duration = FULL_SYNC_FAILURE_BACKOFF,
): Boolean =
    needsFull && !forceFull && !forcePush && fullSyncAttemptInProgress(lastAttemptMillis, now, backoff)
// KUN <--
