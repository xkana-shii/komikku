// KUN -->
package mihon.core.migration

import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

/**
 * The migration runner must fail closed: a normal or repair failure stops downstream normal
 * migrations so they never run against a half-migrated database, and the persisted progress only
 * advances to the last successful normal migration so the failed one (and the pending ones after it)
 * are retried on the next launch. A failure return value and a thrown exception are both failures.
 * An `isAlways` migration's `false` return is the documented "disabled" answer; its thrown exception
 * fails the run, blocks completion, and prevents advancing the stored version to the target so it
 * retries next launch, while independent normal migrations still run and persist progress below the
 * target. Repair migrations explicitly opt out of the stop and still run, without turning the run
 * into a success.
 */
class MigrationFailureHandlingTest {

    private fun migration(
        version: Float,
        runsAfterFailure: Boolean = false,
        action: suspend (MigrationContext) -> Boolean,
    ) = object : Migration {
        override val version = version
        override val runsAfterFailure = runsAfterFailure
        override suspend fun invoke(migrationContext: MigrationContext) = action(migrationContext)
    }

    @Test
    fun `a migration returning false stops normal downstream migrations and keeps progress at last success`() {
        runBlocking {
            val executed = mutableListOf<Float>()
            val progress = mutableListOf<Int>()
            var stored = 85
            var completed = 0
            val migrations = listOf(
                migration(86f) {
                    executed += 86f
                    true
                },
                migration(87f) {
                    executed += 87f
                    false
                },
                migration(88f) {
                    executed += 88f
                    true
                },
                migration(89f) {
                    executed += 89f
                    true
                },
            )
            val factory = MigrationJobFactory(
                MigrationContext(dryrun = false, previousVersion = stored),
                Migrator.scope,
            ) { version ->
                progress += version
                stored = version
            }
            val strategy = MigrationStrategyFactory(factory) {
                completed++
                stored = 89
            }.create(old = stored, new = 89)

            strategy(migrations).await() shouldBe false

            executed shouldContainExactly listOf(86f, 87f)
            progress shouldContainExactly listOf(86)
            stored shouldBe 86
            completed shouldBe 0
        }
    }

    @Test
    fun `a throwing migration stops normal downstream migrations and keeps progress at last success`() {
        runBlocking {
            val executed = mutableListOf<Float>()
            val progress = mutableListOf<Int>()
            var stored = 85
            var completed = 0
            val migrations = listOf(
                migration(86f) {
                    executed += 86f
                    true
                },
                migration(87f) {
                    executed += 87f
                    error("boom")
                },
                migration(88f) {
                    executed += 88f
                    true
                },
            )
            val factory = MigrationJobFactory(
                MigrationContext(dryrun = false, previousVersion = stored),
                Migrator.scope,
            ) { version ->
                progress += version
                stored = version
            }
            val strategy = MigrationStrategyFactory(factory) {
                completed++
                stored = 88
            }.create(old = stored, new = 88)

            strategy(migrations).await() shouldBe false

            executed shouldContainExactly listOf(86f, 87f)
            progress shouldContainExactly listOf(86)
            stored shouldBe 86
            completed shouldBe 0
        }
    }

    @Test
    fun `repair migration runs after a failure and next launch retries the failed and skipped migrations`() {
        runBlocking {
            val executed = mutableListOf<String>()
            val progress = mutableListOf<Int>()
            var stored = 90
            var completed = 0
            var fail91 = true
            val migrations = listOf(
                migration(91f) {
                    executed += "91"
                    !fail91
                },
                migration(92f) {
                    executed += "92"
                    true
                },
                migration(93f, runsAfterFailure = true) {
                    executed += "93"
                    true
                },
            )
            val target = 93

            suspend fun launch(): Boolean {
                val factory = MigrationJobFactory(
                    MigrationContext(dryrun = false, previousVersion = stored),
                    Migrator.scope,
                ) { version ->
                    progress += version
                    stored = version
                }
                val strategy = MigrationStrategyFactory(factory) {
                    stored = target
                    completed++
                }.create(old = stored, new = target)
                return strategy(migrations).await()
            }

            launch() shouldBe false
            executed shouldContainExactly listOf("91", "93")
            progress shouldBe emptyList()
            stored shouldBe 90
            completed shouldBe 0

            // Next launch: the stored version stayed at 90, so 91 is selected and retried, then the
            // skipped 92 and the idempotent repair 93 run.
            executed.clear()
            fail91 = false
            launch() shouldBe true
            executed shouldContainExactly listOf("91", "92", "93")
            progress shouldContainExactly listOf(91, 92)
            eventually(2.seconds) { completed shouldBe 1 }
            stored shouldBe 93
        }
    }

    @Test
    fun `a successful upgrade persists each normal migration and completes at the target`() {
        runBlocking {
            val executed = mutableListOf<Float>()
            val progress = mutableListOf<Int>()
            var stored = 85
            var completed = 0
            val migrations = listOf(
                migration(Migration.ALWAYS) {
                    executed += Migration.ALWAYS
                    true
                },
                migration(86f) {
                    executed += 86f
                    true
                },
                migration(87f) {
                    executed += 87f
                    true
                },
            )
            val factory = MigrationJobFactory(
                MigrationContext(dryrun = false, previousVersion = stored),
                Migrator.scope,
            ) { version ->
                progress += version
                stored = version
            }
            val strategy = MigrationStrategyFactory(factory) {
                stored = 87
                completed++
            }.create(old = stored, new = 87)

            strategy(migrations).await() shouldBe true

            executed shouldContainExactly listOf(Migration.ALWAYS, 86f, 87f)
            // `isAlways` runs but never moves the stored version; normal versions advance in order.
            progress shouldContainExactly listOf(86, 87)
            eventually(2.seconds) { completed shouldBe 1 }
            stored shouldBe 87
        }
    }

    @Test
    fun `a fresh install runs isAlways migrations and stores the target without progress`() {
        runBlocking {
            val executed = mutableListOf<Float>()
            val progress = mutableListOf<Int>()
            var stored = 0
            var completed = 0
            val migrations = listOf(
                migration(Migration.ALWAYS) {
                    executed += Migration.ALWAYS
                    true
                },
                migration(86f) {
                    executed += 86f
                    true
                },
                migration(93f, runsAfterFailure = true) {
                    executed += 93f
                    true
                },
            )
            val factory = MigrationJobFactory(
                MigrationContext(dryrun = false, previousVersion = stored),
                Migrator.scope,
            ) { version ->
                progress += version
                stored = version
            }
            val strategy = MigrationStrategyFactory(factory) {
                stored = 93
                completed++
            }.create(old = 0, new = 93)

            strategy(migrations).await() shouldBe true

            executed shouldContainExactly listOf(Migration.ALWAYS)
            progress shouldBe emptyList()
            eventually(2.seconds) { completed shouldBe 1 }
            stored shouldBe 93
        }
    }

    @Test
    fun `an always-run migration returning false does not block later normal migrations`() {
        runBlocking {
            val executed = mutableListOf<String>()
            val progress = mutableListOf<Int>()
            var stored = 85
            var completed = 0
            val migrations = listOf(
                migration(Migration.ALWAYS) {
                    executed += "always"
                    false
                },
                migration(86f) {
                    executed += "86"
                    true
                },
                migration(87f) {
                    executed += "87"
                    true
                },
            )
            val factory = MigrationJobFactory(
                MigrationContext(dryrun = false, previousVersion = stored),
                Migrator.scope,
            ) { version ->
                progress += version
                stored = version
            }
            val strategy = MigrationStrategyFactory(factory) {
                stored = 87
                completed++
            }.create(old = stored, new = 87)

            strategy(migrations).await() shouldBe true

            // The always-run task is not a versioned migration: its false result must not stop the
            // normal chain or prevent the upgrade from completing.
            executed shouldContainExactly listOf("always", "86", "87")
            progress shouldContainExactly listOf(86, 87)
            stored shouldBe 87
            eventually(2.seconds) { completed shouldBe 1 }
        }
    }

    @Test
    fun `a fresh install completes when an always-run migration returns false`() {
        runBlocking {
            val executed = mutableListOf<Float>()
            var stored = 0
            var completed = 0
            val factory = MigrationJobFactory(
                MigrationContext(dryrun = false, previousVersion = 0),
                Migrator.scope,
            ) { version ->
                stored = version
            }
            val strategy = MigrationStrategyFactory(factory) {
                stored = 93
                completed++
            }.create(old = 0, new = 93)
            val migrations = listOf(
                migration(Migration.ALWAYS) {
                    executed += Migration.ALWAYS
                    false
                },
            )

            strategy(migrations).await() shouldBe true

            executed shouldContainExactly listOf(Migration.ALWAYS)
            eventually(2.seconds) { completed shouldBe 1 }
            stored shouldBe 93
        }
    }

    @Test
    fun `a throwing always-run migration does not skip normal migrations and completion waits for retry`() =
        runBlocking<Unit> {
            val executed = mutableListOf<String>()
            val progress = mutableListOf<Int>()
            var stored = 85
            var completed = 0
            var failAlways = true
            val migrations = listOf(
                migration(Migration.ALWAYS) {
                    executed += "always"
                    if (failAlways) error("setup failed") else true
                },
                migration(86f) {
                    executed += "86"
                    true
                },
                migration(87f) {
                    executed += "87"
                    true
                },
                migration(93f, runsAfterFailure = true) {
                    executed += "93"
                    true
                },
            )
            suspend fun launch(): Boolean {
                val factory = MigrationJobFactory(
                    MigrationContext(dryrun = false, previousVersion = stored),
                    Migrator.scope,
                ) { version ->
                    progress += version
                    stored = version
                }
                val strategy = MigrationStrategyFactory(factory) {
                    stored = 93
                    completed++
                }.create(old = stored, new = 93)
                return strategy(migrations).await()
            }

            // A thrown setup error is a failure, not the "feature disabled" false answer: the run
            // does not complete at the target, but the independent normal migrations still run and
            // persist their own progress instead of being permanently blocked by the setup task.
            launch() shouldBe false
            executed shouldContainExactly listOf("always", "86", "87", "93")
            progress shouldContainExactly listOf(86, 87)
            stored shouldBe 87
            completed shouldBe 0

            executed.clear()
            failAlways = false
            launch() shouldBe true
            // 86/87 were persisted last time; only the retried setup task and the repair run.
            executed shouldContainExactly listOf("always", "93")
            progress shouldContainExactly listOf(86, 87)
            eventually(2.seconds) { completed shouldBe 1 }
            stored shouldBe 93
        }

    @Test
    fun `a throwing always-run migration keeps a normal target unpersisted so the setup task retries`() =
        runBlocking<Unit> {
            val executed = mutableListOf<String>()
            val progress = mutableListOf<Int>()
            var stored = 85
            var completed = 0
            var failAlways = true
            val migrations = listOf(
                migration(Migration.ALWAYS) {
                    executed += "always"
                    if (failAlways) error("setup failed") else true
                },
                migration(86f) {
                    executed += "86"
                    true
                },
            )
            suspend fun launch(): Boolean {
                val factory = MigrationJobFactory(
                    MigrationContext(dryrun = false, previousVersion = stored),
                    Migrator.scope,
                ) { version ->
                    progress += version
                    stored = version
                }
                val strategy = MigrationStrategyFactory(factory) {
                    stored = 86
                    completed++
                }.create(old = stored, new = 86)
                return strategy(migrations).await()
            }

            // The target itself is the normal 86f migration: it still runs, but its version must not
            // be persisted while the setup task failed, or the next launch would be a noop (old >=
            // new) and never retry the setup task.
            launch() shouldBe false
            executed shouldContainExactly listOf("always", "86")
            progress shouldBe emptyList()
            stored shouldBe 85
            completed shouldBe 0

            executed.clear()
            failAlways = false
            launch() shouldBe true
            executed shouldContainExactly listOf("always", "86")
            progress shouldContainExactly listOf(86)
            eventually(2.seconds) { completed shouldBe 1 }
            stored shouldBe 86
        }

    @Test
    fun `a throwing always-run migration fails a fresh install and stores the target only on retry`() =
        runBlocking<Unit> {
            val executed = mutableListOf<String>()
            var stored = 0
            var completed = 0
            var failAlways = true
            val migrations = listOf(
                migration(Migration.ALWAYS) {
                    executed += "always"
                    if (failAlways) error("setup failed") else true
                },
                migration(86f) { true },
            )
            suspend fun launch(): Boolean {
                val factory = MigrationJobFactory(
                    MigrationContext(dryrun = false, previousVersion = stored),
                    Migrator.scope,
                ) { version ->
                    stored = version
                }
                val strategy = MigrationStrategyFactory(factory) {
                    stored = 93
                    completed++
                }.create(old = 0, new = 93)
                return strategy(migrations).await()
            }

            launch() shouldBe false
            executed shouldContainExactly listOf("always")
            stored shouldBe 0
            completed shouldBe 0

            executed.clear()
            failAlways = false
            launch() shouldBe true
            executed shouldContainExactly listOf("always")
            eventually(2.seconds) { completed shouldBe 1 }
            stored shouldBe 93
        }

    @Test
    fun `a shared version group is not persisted until its last migration succeeds`() {
        runBlocking {
            val executed = mutableListOf<String>()
            val progress = mutableListOf<Int>()
            val progressDuringFirst = mutableListOf<Int>()
            val progressDuringSecond = mutableListOf<Int>()
            var stored = 79
            var completed = 0
            val migrations = listOf(
                migration(80f) {
                    progressDuringFirst += progress
                    executed += "80a"
                    true
                },
                migration(80f) {
                    progressDuringSecond += progress
                    executed += "80b"
                    true
                },
                migration(81f) {
                    executed += "81"
                    true
                },
            )
            val factory = MigrationJobFactory(
                MigrationContext(dryrun = false, previousVersion = stored),
                Migrator.scope,
            ) { version ->
                progress += version
                stored = version
            }
            val strategy = MigrationStrategyFactory(factory) {
                stored = 81
                completed++
            }.create(old = stored, new = 81)

            strategy(migrations).await() shouldBe true

            executed shouldContainExactly listOf("80a", "80b", "81")
            // The version 80 group is persisted once, only after its final migration succeeds.
            progressDuringFirst shouldBe emptyList()
            progressDuringSecond shouldBe emptyList()
            progress shouldContainExactly listOf(80, 81)
            stored shouldBe 81
            eventually(2.seconds) { completed shouldBe 1 }
        }
    }

    @Test
    fun `a false second migration of a shared version group retries the whole group next launch`() {
        runBlocking {
            val executed = mutableListOf<String>()
            val progress = mutableListOf<Int>()
            var stored = 79
            var completed = 0
            var failSecond = true
            val migrations = listOf(
                migration(80f) {
                    executed += "80a"
                    true
                },
                migration(80f) {
                    executed += "80b"
                    !failSecond
                },
                migration(81f) {
                    executed += "81"
                    true
                },
                migration(93f, runsAfterFailure = true) {
                    executed += "93"
                    true
                },
            )
            suspend fun launch(): Boolean {
                val factory = MigrationJobFactory(
                    MigrationContext(dryrun = false, previousVersion = stored),
                    Migrator.scope,
                ) { version ->
                    progress += version
                    stored = version
                }
                val strategy = MigrationStrategyFactory(factory) {
                    stored = 93
                    completed++
                }.create(old = stored, new = 93)
                return strategy(migrations).await()
            }

            launch() shouldBe false
            executed shouldContainExactly listOf("80a", "80b", "93")
            // The first 80f migration succeeded, but the group failed so version 80 is not persisted.
            progress shouldBe emptyList()
            stored shouldBe 79
            completed shouldBe 0

            executed.clear()
            failSecond = false
            launch() shouldBe true
            executed shouldContainExactly listOf("80a", "80b", "81", "93")
            progress shouldContainExactly listOf(80, 81)
            eventually(2.seconds) { completed shouldBe 1 }
            stored shouldBe 93
        }
    }

    @Test
    fun `an exception in a shared version group stops later versions and still runs repair`() {
        runBlocking {
            val executed = mutableListOf<String>()
            val progress = mutableListOf<Int>()
            var stored = 79
            var completed = 0
            val migrations = listOf(
                migration(80f) {
                    executed += "80a"
                    true
                },
                migration(80f) {
                    executed += "80b"
                    error("boom")
                },
                migration(81f) {
                    executed += "81"
                    true
                },
                migration(93f, runsAfterFailure = true) {
                    executed += "93"
                    true
                },
            )
            val factory = MigrationJobFactory(
                MigrationContext(dryrun = false, previousVersion = stored),
                Migrator.scope,
            ) { version ->
                progress += version
                stored = version
            }
            val strategy = MigrationStrategyFactory(factory) {
                stored = 93
                completed++
            }.create(old = stored, new = 93)

            strategy(migrations).await() shouldBe false

            executed shouldContainExactly listOf("80a", "80b", "93")
            progress shouldBe emptyList()
            stored shouldBe 79
            completed shouldBe 0
        }
    }

    @Test
    fun `a failure while persisting progress is contained in the chain and keeps the migrator scope alive`() =
        runBlocking<Unit> {
            val factory = MigrationJobFactory(
                MigrationContext(dryrun = false, previousVersion = 85),
                Migrator.scope,
            ) { error("cannot persist progress") }
            val strategy = MigrationStrategyFactory(factory) {}.create(old = 85, new = 86)

            strategy(listOf(migration(86f) { true })).await() shouldBe false
            Migrator.scope.isActive shouldBe true
        }

    @Test
    fun `a failed child does not cancel the migrator scope`() = runBlocking<Unit> {
        val failed = Migrator.scope.async { error("child boom") }
        runCatching { failed.await() }

        Migrator.scope.isActive shouldBe true
    }

    @Test
    fun `cancellation in a migration propagates as cancellation instead of a failure result`() = runBlocking<Unit> {
        val factory = MigrationJobFactory(
            MigrationContext(dryrun = false, previousVersion = 85),
            Migrator.scope,
        )
        val strategy = MigrationStrategyFactory(factory) {}.create(old = 85, new = 86)
        val deferred = strategy(
            listOf(
                migration(86f) { throw CancellationException("cancelled migration") },
            ),
        )

        val failure = runCatching { deferred.await() }.exceptionOrNull()
        (failure is CancellationException) shouldBe true
    }

    @Test
    fun `a failing repair migration does not complete the run or advance the stored version`() {
        runBlocking {
            val progress = mutableListOf<Int>()
            var stored = 90
            var completed = 0
            var failRepair = true
            val migrations = listOf(
                migration(91f) { true },
                migration(93f, runsAfterFailure = true) { !failRepair },
            )
            suspend fun launch(): Boolean {
                val factory = MigrationJobFactory(
                    MigrationContext(dryrun = false, previousVersion = stored),
                    Migrator.scope,
                ) { version ->
                    progress += version
                    stored = version
                }
                val strategy = MigrationStrategyFactory(factory) {
                    stored = 93
                    completed++
                }.create(old = stored, new = 93)
                return strategy(migrations).await()
            }

            launch() shouldBe false
            progress shouldContainExactly listOf(91)
            stored shouldBe 91
            completed shouldBe 0

            // The repair is retried on the next launch (91 was already persisted and is not rerun).
            failRepair = false
            launch() shouldBe true
            progress shouldContainExactly listOf(91)
            eventually(2.seconds) { completed shouldBe 1 }
            stored shouldBe 93
        }
    }
}
// KUN <--
