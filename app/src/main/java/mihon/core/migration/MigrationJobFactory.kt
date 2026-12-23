package mihon.core.migration

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat

class MigrationJobFactory(
    private val migrationContext: MigrationContext,
    private val scope: CoroutineScope,
    // KUN -->
    /** Persists the integer version of a completed normal migration group, in run order. */
    private val onMigrationApplied: (Int) -> Unit = {},
    // KUN <--
) {

    // KUN -->
    fun create(migrations: List<Migration>): Deferred<Boolean> = with(scope) {
        val ordered = migrations.sortedBy { it.version }
        if (migrationContext.dryrun) {
            ordered.forEach { migration ->
                logcat {
                    "(Dry-run) Running migration: { name = ${migration::class.simpleName}, version = ${migration.version} }"
                }
            }
            return@with CompletableDeferred(true)
        }
        // Several legacy migrations share one version (for example 80f and 83f). Their version is
        // only applied once the LAST normal migration of that group succeeds, so a failure halfway
        // through the group cannot persist the version and skip the rest on the next launch.
        val lastNormalIndexByVersion = mutableMapOf<Int, Int>()
        ordered.forEachIndexed { index, migration ->
            if (!migration.isAlways && !migration.runsAfterFailure) {
                lastNormalIndexByVersion[migration.version.toInt()] = index
            }
        }
        // The highest version in this run is the target the strategy is migrating to. When an
        // `isAlways` setup task fails, a successful normal migration at the target must not persist
        // that version: leaving the stored version below the target is what makes the next launch
        // rerun the setup task (and the target migration).
        val targetVersion = ordered.maxOfOrNull { it.version.toInt() } ?: -1
        async {
            try {
                var allApplied = true
                var skipNormal = false
                var alwaysFailed = false
                ordered.forEachIndexed { index, migration ->
                    when {
                        // `isAlways` migrations are unversioned setup tasks. A false result means the
                        // feature is disabled (for example the updater in debug builds), not a failed
                        // migration: it must not stop normal migrations or move the stored version.
                        // A thrown exception is a real failure, but setup tasks are independent of the
                        // versioned data migrations: it is logged, fails the run, blocks completion,
                        // and prevents advancing the stored version to the target (see the persist
                        // guard below) so the setup task retries next launch; later normal migrations
                        // still run and persist progress below the target.
                        migration.isAlways -> {
                            logcat {
                                "Running migration: { name = ${migration::class.simpleName}, version = ${migration.version} }"
                            }
                            try {
                                migration(migrationContext)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                logcat(LogPriority.ERROR, e) {
                                    "Migration failed: { name = ${migration::class.simpleName}, version = ${migration.version} }"
                                }
                                allApplied = false
                                alwaysFailed = true
                            }
                        }
                        // Repair migrations run after a failure too, and are never counted as applied
                        // normal versions (the failed version stays pending for the next launch).
                        migration.runsAfterFailure -> {
                            logcat {
                                "Running migration: { name = ${migration::class.simpleName}, version = ${migration.version} }"
                            }
                            val applied = try {
                                migration(migrationContext)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                logcat(LogPriority.ERROR, e) {
                                    "Migration failed: { name = ${migration::class.simpleName}, version = ${migration.version} }"
                                }
                                false
                            }
                            // The repair's failure keeps the run unsuccessful so the next launch retries
                            // it; its success never turns an earlier failure into a success.
                            if (!applied) {
                                allApplied = false
                                skipNormal = true
                            }
                        }
                        skipNormal -> {
                            // A normal (or repair) migration failed; skip every later normal migration.
                        }
                        else -> {
                            logcat {
                                "Running migration: { name = ${migration::class.simpleName}, version = ${migration.version} }"
                            }
                            val applied = try {
                                migration(migrationContext)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                logcat(LogPriority.ERROR, e) {
                                    "Migration failed: { name = ${migration::class.simpleName}, version = ${migration.version} }"
                                }
                                false
                            }
                            if (applied) {
                                val version = migration.version.toInt()
                                // A failed setup task must stay retryable even when the target is a
                                // normal migration: do not persist the target itself in that case.
                                val blockedBySetupFailure = alwaysFailed && version == targetVersion
                                if (lastNormalIndexByVersion[version] == index && !blockedBySetupFailure) {
                                    onMigrationApplied(version)
                                }
                            } else {
                                allApplied = false
                                skipNormal = true
                            }
                        }
                    }
                }
                allApplied
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failure outside a single migration (for example persisting progress) must not
                // leave the Deferred dangling or throw out of the migration scope: log it and report
                // the run as unsuccessful so the next launch retries.
                logcat(LogPriority.ERROR, e) { "Migration run failed unexpectedly" }
                false
            }
        }
    }
    // KUN <--
}
