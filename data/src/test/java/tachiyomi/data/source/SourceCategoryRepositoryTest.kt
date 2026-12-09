package tachiyomi.data.source

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings

/**
 * SY-specific file
 *
 * KUN -->
 * Adapted to the fork's in-memory driver helper: upstream's `InMemoryDatabase` test fixture is not
 * present here, so the schema is created directly on a `JdbcSqliteDriver`.
 * KUN <--
 */
class SourceCategoryRepositoryTest {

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
    fun `inserted categories are ordered by insertion`() = runBlocking {
        repository.insert("B")
        repository.insert("A")
        repository.insert("C")

        names() shouldContainExactly listOf("B", "A", "C")
    }

    @Test
    fun `insert returns a unique id per category`() = runBlocking {
        val a = repository.insert("A")
        val b = repository.insert("B")

        (a != b) shouldBe true
    }

    @Test
    fun `rename changes the category name`() = runBlocking {
        val id = repository.insert("A")

        repository.rename(id, "B")

        names() shouldContainExactly listOf("B")
    }

    @Test
    fun `deleting a category removes its assignments`() = runBlocking {
        val id = repository.insert("A")
        repository.setAssignments(sourceId = 1, categoryIds = setOf(id))

        repository.delete(id)

        repository.getAssignments().shouldBeEmpty()
    }

    @Test
    fun `setAssignments replaces the previous set`() = runBlocking {
        val a = repository.insert("A")
        val b = repository.insert("B")
        repository.setAssignments(sourceId = 1, categoryIds = setOf(a, b))

        repository.setAssignments(sourceId = 1, categoryIds = setOf(b))

        repository.getAssignments()[1] shouldBe setOf(b)
    }

    @Test
    fun `setAssignments with an empty set clears the source`() = runBlocking {
        val a = repository.insert("A")
        repository.setAssignments(sourceId = 1, categoryIds = setOf(a))

        repository.setAssignments(sourceId = 1, categoryIds = emptySet())

        repository.getAssignments().shouldBeEmpty()
    }

    @Test
    fun `updateAllOrders reorders the categories`() = runBlocking {
        val a = repository.insert("A")
        val b = repository.insert("B")
        val c = repository.insert("C")

        repository.updateAllOrders(listOf(c, a, b))

        names() shouldContainExactly listOf("C", "A", "B")
    }

    private suspend fun names() = repository.getCategoriesAsFlow().first().map { it.name }
}
