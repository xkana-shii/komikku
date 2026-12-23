package komikun.migration

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import logcat.LogPriority
import mihon.core.migration.Migrator
import tachiyomi.core.common.util.system.logcat

/**
 * Activity-facing state for the startup migration wait.
 *
 * The migration itself runs on [Migrator.scope] (an app-scoped [kotlinx.coroutines.SupervisorJob]),
 * so a rotation cancels only the Activity's await, never the migration. This gate makes sure the
 * UI's migrating flag is always cleared — success, failure (logged and treated as "migration did
 * not complete") or cancellation — while a recreated Activity builds a fresh gate from
 * [Migrator.isRunning] and awaits the same in-flight result again.
 */
class AppMigrationGate(
    initialMigrating: Boolean = Migrator.isRunning,
    private val awaitMigration: suspend () -> Boolean = { Migrator.awaitAndRelease() },
) {
    private val _isMigrating = MutableStateFlow(initialMigrating)
    val isMigrating: StateFlow<Boolean> = _isMigrating

    /**
     * Whether this Activity's launch migration completed and changed something. Stays false for a
     * recreated Activity (`isLaunch` false), matching the previous Activity-scoped behavior.
     */
    var didMigration: Boolean = false
        private set

    suspend fun await(isLaunch: Boolean): Boolean {
        return try {
            val completed = awaitMigration()
            didMigration = isLaunch && completed
            completed
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Startup migration failed" }
            didMigration = false
            false
        } finally {
            _isMigrating.value = false
        }
    }
}
