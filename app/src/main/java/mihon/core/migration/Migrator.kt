package mihon.core.migration

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

object Migrator {

    private var result: Deferred<Boolean>? = null
    // KUN -->
    // SupervisorJob isolates a failed migration chain from the scope: a failure (or an unexpected
    // exception escaping a child) must not cancel the scope or every later retry. The handler logs
    // what escaped instead of crashing the process; cancellation still propagates through the
    // Deferred returned by `initialize`.
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, throwable ->
            logcat(LogPriority.ERROR, throwable) { "Startup migration scope failed" }
        },
    )
    // KUN <--

    fun initialize(
        old: Int,
        new: Int,
        migrations: List<Migration>,
        dryrun: Boolean = false,
        onMigrationComplete: () -> Unit,
        // KUN -->
        onMigrationApplied: (Int) -> Unit = {},
        // KUN <--
    ) {
        val migrationContext = MigrationContext(dryrun, old)
        // KUN -->
        val migrationJobFactory = MigrationJobFactory(migrationContext, scope, onMigrationApplied)
        // KUN <--
        val migrationStrategyFactory = MigrationStrategyFactory(migrationJobFactory, onMigrationComplete)
        val strategy = migrationStrategyFactory.create(old, new)
        result = strategy(migrations)
    }

    suspend fun await(): Boolean {
        // KUN -->
        val result = result ?: return CompletableDeferred(false).await()
        return try {
            result.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Startup migration failed" }
            false
        }
        // KUN <--
    }

    fun release() {
        result = null
    }

    val isRunning: Boolean
        get() = result?.isCompleted == false

    suspend fun awaitAndRelease(): Boolean {
        return await().also { release() }
    }
}
