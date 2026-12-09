package eu.kanade.tachiyomi.data.sync

import kotlin.time.Duration.Companion.days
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
