// KUN -->
package tachiyomi.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Instant

/**
 * Browse looks a listing's URL up with `getMangaByUrlAndSourceId` and adds it with
 * `insertNetworkManga`; both key on `(source_id, remote_url)`. After canonicalisation a listing
 * URL and the stored favourite resolve to the same gallery URL, so the favourite is found and the
 * listing cannot insert a second, non-favourite row. The same URL under another source is a
 * different key and must never collide.
 */
class HitomiRepositoryUrlTest {

    @Test
    fun `a canonicalised listing URL finds the favourite row and inserting it keeps the favourite`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                val listingUrl = "/manga/some-slug-123.html"
                val canonicalUrl = "https://hitomi.la/galleries/123.html"

                val favourite = Manga.create().copy(
                    source = HITOMI_ID,
                    url = canonicalUrl,
                    favorite = true,
                    dateAdded = Instant.fromEpochMilliseconds(1_000),
                    initialized = true,
                    ogTitle = "Favourite",
                )
                val inserted = repository.insertNetworkManga(listOf(favourite), updateInfo = true).single()

                // The listing is looked up and re-added under the same canonical URL.
                repository.getMangaByUrlAndSourceId(canonicalUrl, HITOMI_ID)?.id shouldBe inserted.id
                repository.getMangaByUrlAndSourceId(canonicalUrl, HITOMI_ID)?.favorite shouldBe true
                repository.getMangaByUrlAndSourceIdAsFlow(canonicalUrl, HITOMI_ID).first()?.favorite shouldBe true
                repository.getMangaByUrlAndSourceId(listingUrl, HITOMI_ID) shouldBe null
                repository.getMangaByUrlAndSourceId(canonicalUrl, OTHER_SOURCE_ID) shouldBe null

                val fromListing = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = HITOMI_ID,
                            url = canonicalUrl,
                            favorite = false,
                            initialized = true,
                            ogTitle = "Listing",
                        ),
                    ),
                    updateInfo = true,
                ).single()

                fromListing.id shouldBe inserted.id
                fromListing.favorite shouldBe true
                fromListing.ogTitle shouldBe "Favourite"
                repository.getFavorites().map { it.id } shouldBe listOf(inserted.id)
                repository.getAll().size shouldBe 1

                // The identical URL under a different source is a separate row.
                val otherSource = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = OTHER_SOURCE_ID,
                            url = canonicalUrl,
                            favorite = false,
                            initialized = true,
                            ogTitle = "Other source",
                        ),
                    ),
                    updateInfo = true,
                ).single()

                (otherSource.id != inserted.id) shouldBe true
                repository.getMangaByUrlAndSourceId(canonicalUrl, OTHER_SOURCE_ID)?.id shouldBe otherSource.id
                repository.getMangaByUrlAndSourceId(canonicalUrl, HITOMI_ID)?.id shouldBe inserted.id
                repository.getAll().size shouldBe 2
            } finally {
                driver.close()
            }
        }
    }

    private companion object {
        const val HITOMI_ID = 690123758188633713L
        const val OTHER_SOURCE_ID = 100L
    }
}
// KUN <--
