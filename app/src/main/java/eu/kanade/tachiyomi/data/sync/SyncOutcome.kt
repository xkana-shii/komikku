package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.sync.service.isTransientNetworkFailure

/**
 * SY-specific file
 *
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1713). Tells a sync that can be repeated from one
 * that cannot: a connectivity failure may succeed on the next run, while a rejection by the server
 * or a failure to write the restore payload says nothing about the connection.
 */
internal const val AUTOMATIC_SYNC_RETRIES = 3

enum class SyncOutcome {
    COMPLETED,
    RETRYABLE,
    FAILED,
}

internal fun outcomeOf(failure: Throwable): SyncOutcome =
    if (failure.isTransientNetworkFailure()) SyncOutcome.RETRYABLE else SyncOutcome.FAILED

/** A failed sync that recorded no cause is final: nothing says a retry would behave differently. */
internal fun outcomeOfFailedSync(failure: Throwable?): SyncOutcome = failure?.let(::outcomeOf) ?: SyncOutcome.FAILED

/**
 * Whether the worker should ask WorkManager for another attempt. Only an automatic run retries (a
 * manual one is the user waiting for an answer), and only a bounded number of times.
 */
internal fun shouldRetrySync(outcome: SyncOutcome, automatic: Boolean, runAttemptCount: Int): Boolean =
    outcome == SyncOutcome.RETRYABLE && automatic && runAttemptCount < AUTOMATIC_SYNC_RETRIES
