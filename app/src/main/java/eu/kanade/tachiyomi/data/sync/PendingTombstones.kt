package eu.kanade.tachiyomi.data.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.SyncServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import logcat.LogPriority
import logcat.logcat
import tachiyomi.domain.history.repository.HistoryRepository

/**
 * SY-specific file
 *
 * Owns the queued sync tombstones as a whole. Ported from TachiyomiSY (jobobby04/TachiyomiSY#1718):
 * a queue belongs to the server it was recorded for, so it is dropped when that server, or the
 * service itself, is replaced rather than delivered to whatever is configured next.
 */
@Inject
@SingleIn(AppScope::class)
class PendingTombstones(
    private val syncPreferences: SyncPreferences,
    private val historyRepository: HistoryRepository,
) {

    /** Drops every queued tombstone, of every kind, including the paged history queue. */
    suspend fun dropAll() {
        syncPreferences.forgetAllDeletions()
        // KUN -->
        // The item records describe the same server as the tombstones do, so a server change resets
        // both; keeping the records would let the new server's items look unchanged.
        syncPreferences.resetSyncedItems()
        // KUN <--
        historyRepository.clearAllPendingHistoryDeletions()
    }

    /**
     * Drops the history queue when no configured sync can deliver it. Only a verdict may drop it: a
     * host the capability probe has not answered for yet is `UNKNOWN`, and the sync run that asks
     * this probes first, so clearing on "not deliverable yet" would throw the queue away.
     */
    suspend fun dropHistoryNoServerCanReceive() {
        if (!dropsStrandedHistoryTombstones(syncPreferences.historyTombstoneDeliverability())) return
        logcat(LogPriority.DEBUG) { "Dropping history tombstones no configured sync can deliver" }
        historyRepository.clearAllPendingHistoryDeletions()
    }

    /**
     * Drops every queue whenever the configured server changes. The current server is skipped, so a
     * start-up never drops the queues the app was closed with. The drop runs after the change is
     * observed, so a sync that started first still uses the old server's records.
     */
    internal fun dropWhenServerChanges(
        scope: CoroutineScope,
        servers: Flow<SyncServer> = syncPreferences.syncServers(),
    ) {
        servers
            .drop(1)
            .onEach {
                logcat(LogPriority.DEBUG) { "Sync server changed: $it, dropping the pending tombstones" }
                dropAll()
            }
            .launchIn(scope)
    }
}
