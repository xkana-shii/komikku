// KUN -->
package mihon.data.database

import app.cash.sqldelight.Query
import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicReference

class DatabaseRepositoryImplTest {

    private class ControlledDriver(
        private val onQuery: suspend () -> Unit,
    ) : SqlDriver {
        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            @Suppress("UNCHECKED_CAST")
            return QueryResult.AsyncValue {
                onQuery()
                Unit as R
            }
        }

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> = QueryResult.Value(0L)

        override fun newTransaction(): QueryResult<Transacter.Transaction> =
            error("not used")

        override fun currentTransaction(): Transacter.Transaction? = null

        override fun addListener(vararg queryKeys: String, listener: Query.Listener) = Unit

        override fun removeListener(vararg queryKeys: String, listener: Query.Listener) = Unit

        override fun notifyListeners(vararg queryKeys: String) = Unit

        override fun close() = Unit
    }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Test
    fun `a successful open is shared by later awaits and leaves the migrating flag clear`() = runBlocking<Unit> {
        var calls = 0
        val ref = AtomicReference<DatabaseRepositoryImpl>()
        val driver = ControlledDriver {
            calls++
            // Simulate onConfigure raising the migrating flag while the schema upgrades.
            ref.get()?.isMigrating?.value = true
        }
        val repository = DatabaseRepositoryImpl(lazyOf(driver), scope())
        ref.set(repository)
        repository.awaitOpen()
        repository.awaitOpen()

        calls shouldBe 1
        repository.isMigrating.value shouldBe false
    }

    @Test
    fun `a failed open clears the migrating flag and a later awaitOpen starts a new attempt`() = runBlocking<Unit> {
        var calls = 0
        var fail = true
        val ref = AtomicReference<DatabaseRepositoryImpl>()
        val driver = ControlledDriver {
            calls++
            ref.get()?.isMigrating?.value = true
            if (fail) error("migration failed")
        }
        val repository = DatabaseRepositoryImpl(lazyOf(driver), scope())
        ref.set(repository)
        val first = runCatching { repository.awaitOpen() }.exceptionOrNull()
        (first is IllegalStateException) shouldBe true
        calls shouldBe 1
        repository.isMigrating.value shouldBe false
        // There is no automatic retry loop: only a later caller starts the next attempt.
        kotlinx.coroutines.yield()
        calls shouldBe 1

        fail = false
        repository.awaitOpen()
        calls shouldBe 2
        repository.isMigrating.value shouldBe false
    }

    @Test
    fun `cancelling the awaiting activity does not cancel the app-scoped open and it can be awaited again`() =
        runBlocking<Unit> {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var calls = 0
            val ref = AtomicReference<DatabaseRepositoryImpl>()
            val driver = ControlledDriver {
                calls++
                ref.get()?.isMigrating?.value = true
                started.complete(Unit)
                release.await()
            }
            val repository = DatabaseRepositoryImpl(lazyOf(driver), scope())
            ref.set(repository)
            val awaiting = launch { repository.awaitOpen() }
            withTimeout(5_000) { started.await() }
            repository.isMigrating.value shouldBe true

            awaiting.cancelAndJoin()

            release.complete(Unit)
            withTimeout(5_000) {
                while (calls != 1 || repository.isMigrating.value) {
                    kotlinx.coroutines.yield()
                }
            }
            repository.awaitOpen()
            calls shouldBe 1
            repository.isMigrating.value shouldBe false
        }

    @Test
    fun `cancelling the app-scoped open clears the migrating flag`() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val ref = AtomicReference<DatabaseRepositoryImpl>()
        val driver = ControlledDriver {
            ref.get()?.isMigrating?.value = true
            started.complete(Unit)
            never.await()
        }
        val openScope = scope()
        val repository = DatabaseRepositoryImpl(lazyOf(driver), openScope)
        ref.set(repository)

        val awaiting = async { runCatching { repository.awaitOpen() } }
        withTimeout(5_000) { started.await() }
        repository.isMigrating.value shouldBe true

        openScope.cancel()
        val failure = withTimeout(5_000) { awaiting.await() }.exceptionOrNull()
        (failure is CancellationException) shouldBe true
        repository.isMigrating.value shouldBe false
    }

    @Test
    fun `a caller waiting on the same in-flight open shares one driver open`() = runBlocking<Unit> {
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val driver = ControlledDriver {
            calls++
            release.await()
        }
        val repository = DatabaseRepositoryImpl(lazyOf(driver), scope())
        val first = async { repository.awaitOpen() }
        val second = async { repository.awaitOpen() }
        kotlinx.coroutines.yield()
        release.complete(Unit)
        withTimeout(5_000) {
            first.await()
            second.await()
        }
        calls shouldBe 1
        repository.isMigrating.value shouldBe false
    }
}
// KUN <--
