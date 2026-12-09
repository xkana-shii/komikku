package tachiyomi.data.source

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.domain.source.model.SyncedSourceCategory

/**
 * SY-specific file
 *
 * KUN -->
 * Adapted to the fork's in-memory driver helper: upstream's `InMemoryDatabase` test fixture is not
 * present here, so the schema is created directly on a `JdbcSqliteDriver`.
 * KUN <--
 */
class SourceCategorySyncTest {

    private lateinit var driver: SqlDriver
    private lateinit var repository: SourceCategoryRepositoryImpl

    @BeforeEach
    fun create() = runBlocking {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { Database.Schema.create(it).await() }
        repository = SourceCategoryRepositoryImpl(DatabaseBindings.providesDatabase(driver))
    }

    @AfterEach
    fun close() {
        driver.close()
    }

    @Test
    fun `synced categories can swap positions`() = runBlocking {
        repository.applySynced(listOf(synced("A", order = 0, uid = 1), synced("B", order = 1, uid = 2)))

        repository.applySynced(listOf(synced("B", order = 0, uid = 2), synced("A", order = 1, uid = 1)))

        positions() shouldContainExactly listOf("B" to 0L, "A" to 1L)
    }

    @Test
    fun `a new synced category can take the position of an existing one`() = runBlocking {
        repository.applySynced(listOf(synced("A", order = 0, uid = 1)))

        repository.applySynced(listOf(synced("C", order = 0, uid = 3), synced("A", order = 1, uid = 1)))

        positions() shouldContainExactly listOf("C" to 0L, "A" to 1L)
    }

    @Test
    fun `a local category the server does not know moves after the synced ones`() = runBlocking {
        repository.applySynced(listOf(synced("Local", order = 0, uid = 9)))

        repository.applySynced(listOf(synced("A", order = 0, uid = 1)))

        positions() shouldContainExactly listOf("A" to 0L, "Local" to 1L)
    }

    @Test
    fun `synced categories keep the server versions`() = runBlocking {
        repository.applySynced(listOf(synced("A", order = 0, uid = 1, version = 3), synced("B", order = 1, uid = 2, version = 5)))

        repository.applySynced(listOf(synced("B", order = 0, uid = 2, version = 6), synced("A", order = 1, uid = 1, version = 3)))
        repository.resetIsSyncing()

        categories().map { it.name to it.version } shouldContainExactly listOf("B" to 6L, "A" to 3L)
    }

    @Test
    fun `a synced category's source set is replaced`() = runBlocking {
        repository.applySynced(listOf(synced("A", order = 0, uid = 1, sourceIds = listOf(1, 2))))

        repository.applySynced(listOf(synced("A", order = 0, uid = 1, sourceIds = listOf(3))))

        val id = categories().single { it.name == "A" }.id
        repository.getAssignments() shouldBe mapOf(3L to setOf(id))
    }

    @Test
    fun `matching by name when the uid is unknown does not duplicate`() = runBlocking {
        repository.applySynced(listOf(synced("A", order = 0, uid = 1)))

        repository.applySynced(listOf(synced("A", order = 0, uid = 77)))

        categories().map { it.name } shouldContainExactly listOf("A")
    }

    @Test
    fun `categories match by name ignoring case`() = runBlocking {
        repository.applySynced(listOf(synced("A", order = 0, uid = 1)))

        repository.applySynced(listOf(synced("a", order = 0, uid = 77)))

        categories().map { it.name } shouldContainExactly listOf("a")
    }

    @Test
    fun `a rename chain applies when the first category is listed first`() = runBlocking {
        renameChain(pOrder = 0, qOrder = 1)
    }

    @Test
    fun `a rename chain applies when the second category is listed first`() = runBlocking {
        renameChain(pOrder = 1, qOrder = 0)
    }

    @Test
    fun `categories can swap names`() = runBlocking {
        repository.applySynced(listOf(synced("a", order = 0, uid = 1), synced("b", order = 1, uid = 2)))

        repository.applySynced(listOf(synced("b", order = 0, uid = 1), synced("a", order = 1, uid = 2)))

        categories().map { it.uid to it.name } shouldContainExactly listOf(1L to "b", 2L to "a")
    }

    @Test
    fun `a rename that only changes case applies`() = runBlocking {
        repository.applySynced(listOf(synced("foo", order = 0, uid = 1)))

        repository.applySynced(listOf(synced("FOO", order = 0, uid = 1)))

        categories().map { it.uid to it.name } shouldContainExactly listOf(1L to "FOO")
    }

    @Test
    fun `a renamed category and a new one with its old name stay separate`() = runBlocking {
        repository.applySynced(listOf(synced("foo", order = 0, uid = 1, sourceIds = listOf(10))))

        repository.applySynced(
            listOf(
                synced("foo", order = 0, uid = 3, sourceIds = listOf(30)),
                synced("foo2", order = 1, uid = 1, sourceIds = listOf(10, 11)),
            ),
        )

        val byUid = categories().associateBy { it.uid }
        byUid.keys shouldBe setOf(1L, 3L)
        byUid.getValue(1).name shouldBe "foo2"
        byUid.getValue(3).name shouldBe "foo"
        repository.getAssignments() shouldBe mapOf(
            10L to setOf(byUid.getValue(1).id),
            11L to setOf(byUid.getValue(1).id),
            30L to setOf(byUid.getValue(3).id),
        )
    }

    @Test
    fun `a local category holding a synced name is replaced`() = runBlocking {
        repository.applySynced(
            listOf(
                synced("foo", order = 0, uid = 1),
                synced("bar", order = 1, uid = 2, sourceIds = listOf(20)),
            ),
        )

        repository.applySynced(listOf(synced("bar", order = 0, uid = 1)))

        categories().map { it.uid to it.name } shouldContainExactly listOf(1L to "bar")
        repository.getAssignments() shouldBe emptyMap()
    }

    private suspend fun renameChain(pOrder: Long, qOrder: Long) {
        repository.applySynced(listOf(synced("bar", order = 0, uid = 2), synced("foo", order = 1, uid = 1)))

        repository.applySynced(
            listOf(
                synced("bar", order = pOrder, uid = 1, version = 7),
                synced("baz", order = qOrder, uid = 2, version = 8),
            ),
        )
        repository.resetIsSyncing()

        categories().associate { it.uid to (it.name to it.version) } shouldBe
            mapOf(1L to ("bar" to 7L), 2L to ("baz" to 8L))
    }

    private suspend fun positions() = categories().map { it.name to it.order }

    private suspend fun categories() = repository.getCategoriesAsFlow().first()

    private fun synced(
        name: String,
        order: Long,
        uid: Long,
        version: Long = 1,
        sourceIds: List<Long> = emptyList(),
    ) = SyncedSourceCategory(
        name = name,
        order = order,
        version = version,
        uid = uid,
        lastModifiedAt = 0,
        sourceIds = sourceIds,
    )
}
