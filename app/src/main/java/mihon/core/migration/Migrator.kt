package mihon.core.migration

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job

object Migrator {

    private var result: Deferred<Boolean>? = null
    val scope = CoroutineScope(Dispatchers.IO + Job())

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
        val result = result ?: CompletableDeferred(false)
        return result.await()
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
