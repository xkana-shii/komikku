package mihon.data.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.metro.AppCoroutineScope
import mihon.domain.database.repository.DatabaseRepository
import tachiyomi.core.common.util.system.logcat
import kotlin.time.TimeSource

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class DatabaseRepositoryImpl(
    // Lazy since the driver reports its migration state here
    private val driver: Lazy<SqlDriver>,
    // KUN -->
    // The open/migration lives on the app scope, not the caller's: an Activity recreation cancels
    // the await, never a half-finished schema migration.
    @AppCoroutineScope private val scope: CoroutineScope,
    // KUN <--
) : DatabaseRepository {

    override val isMigrating = MutableStateFlow(false)

    // KUN -->
    private val openLock = Any()
    private var openJob: Deferred<Unit>? = null
    private var openSucceeded = false

    /**
     * Waits for the app-scoped open/migration attempt shared by every caller.
     *
     * A failed or cancelled attempt is not retried in place: the failure is rethrown to the caller
     * that awaited it, and only a later [awaitOpen] call starts a fresh attempt. The migrating flag
     * is cleared in every outcome, including failure and cancellation of the attempt.
     */
    override suspend fun awaitOpen() {
        val job = synchronized(openLock) {
            val current = openJob
            when {
                current != null && openSucceeded -> current
                current != null && current.isActive -> current
                else -> startOpenLocked()
            }
        }
        job.await()
    }

    private fun startOpenLocked(): Deferred<Unit> =
        scope.async {
            val started = TimeSource.Monotonic.markNow()
            var succeeded = false
            try {
                withContext(Dispatchers.IO) {
                    driver.value.executeQuery(null, "SELECT 1", { QueryResult.Value(Unit) }, 0).await()
                }
                succeeded = true
                logcat { "Database opened in ${started.elapsedNow()}" }
            } catch (e: CancellationException) {
                logcat(LogPriority.WARN) { "Database open cancelled after ${started.elapsedNow()}" }
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) {
                    "Database open/migration failed after ${started.elapsedNow()}"
                }
                throw e
            } finally {
                // onConfigure may have raised the migrating flag before a failed/cancelled open
                // never reached onOpen; always clear it so the migrating screen cannot stick.
                isMigrating.value = false
                if (succeeded) {
                    synchronized(openLock) { openSucceeded = true }
                }
            }
        }.also { openJob = it }
    // KUN <--
}
