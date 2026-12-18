// KUN -->
package tachiyomi.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import komikun.hitomi.HitomiIdentity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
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

                // Both the canonical and the listing URL find the canonical favourite.
                repository.getMangaByUrlAndSourceId(canonicalUrl, HITOMI_ID)?.id shouldBe inserted.id
                repository.getMangaByUrlAndSourceId(canonicalUrl, HITOMI_ID)?.favorite shouldBe true
                repository.getMangaByUrlAndSourceId(listingUrl, HITOMI_ID)?.id shouldBe inserted.id
                repository.getMangaByUrlAndSourceIdAsFlow(canonicalUrl, HITOMI_ID).first()?.favorite shouldBe true
                repository.getMangaByUrlAndSourceIdAsFlow(listingUrl, HITOMI_ID).first()?.id shouldBe inserted.id
                repository.getMangaByUrlAndSourceId(canonicalUrl, OTHER_SOURCE_ID) shouldBe null

                // Re-adding the listing stores on the canonical key, so the favourite survives and
                // no shadow row is created.
                val fromListing = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = HITOMI_ID,
                            url = listingUrl,
                            favorite = false,
                            initialized = true,
                            ogTitle = "Listing",
                        ),
                    ),
                    updateInfo = true,
                ).single()

                fromListing.id shouldBe inserted.id
                fromListing.url shouldBe canonicalUrl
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

    @Test
    fun `inserting a legacy hitomi url stores and returns the canonical url without a shadow row`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                val legacyUrls = listOf(
                    "/doujinshi/some-slug-201.html" to "https://hitomi.la/galleries/201.html",
                    "/imageset/some-slug-202.html" to "https://hitomi.la/galleries/202.html",
                    "https://www.hitomi.la/manga/203.html?x=1#frag" to "https://hitomi.la/galleries/203.html",
                )
                legacyUrls.forEach { (legacyUrl, canonicalUrl) ->
                    val manga = Manga.create().copy(
                        source = HITOMI_ID,
                        url = legacyUrl,
                        favorite = false,
                        initialized = true,
                    )
                    val inserted = repository.insertNetworkManga(listOf(manga), updateInfo = true).single()

                    inserted.url shouldBe canonicalUrl
                    repository.getMangaByUrlAndSourceId(canonicalUrl, HITOMI_ID)?.url shouldBe canonicalUrl
                    repository.getMangaByUrlAndSourceId(legacyUrl, HITOMI_ID)?.id shouldBe inserted.id
                    repository.getMangaByUrlAndSourceIdAsFlow(legacyUrl, HITOMI_ID).first()?.id shouldBe inserted.id
                }
                repository.getAll().map { it.url } shouldBe legacyUrls.map { it.second }
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `non hitomi urls are written and looked up exactly as given`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                val url = "/doujinshi/some-slug-301.html"
                val inserted = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = OTHER_SOURCE_ID,
                            url = url,
                            favorite = false,
                            initialized = true,
                        ),
                    ),
                    updateInfo = true,
                ).single()

                inserted.url shouldBe url
                repository.getMangaByUrlAndSourceId(url, OTHER_SOURCE_ID)?.id shouldBe inserted.id
                repository.getMangaByUrlAndSourceId("https://hitomi.la/galleries/301.html", OTHER_SOURCE_ID) shouldBe null
                repository.getMangaByUrlAndSourceIdAsFlow(url, OTHER_SOURCE_ID).first()?.id shouldBe inserted.id
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `exact lookup does not cross hitomi language sources`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                val enSourceId = HitomiIdentity.SOURCE_IDS[1]
                val allSourceId = HitomiIdentity.SOURCE_IDS.first()
                val canonicalUrl = "https://hitomi.la/galleries/401.html"
                val favorite = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = enSourceId,
                            url = "/manga/en-slug-401.html",
                            favorite = true,
                            dateAdded = Instant.fromEpochMilliseconds(1_000),
                            initialized = true,
                        ),
                    ),
                    updateInfo = true,
                ).single()

                favorite.url shouldBe canonicalUrl
                repository.getMangaByUrlAndSourceId(canonicalUrl, enSourceId)?.id shouldBe favorite.id
                repository.getMangaByUrlAndSourceId(canonicalUrl, allSourceId) shouldBe null
                repository.getMangaByUrlAndSourceId("/manga/all-slug-401.html", allSourceId) shouldBe null
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `legacy local hitomi rows are found by a canonical query in id order`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                driver.insertLegacyManga(
                    id = 2,
                    sourceId = HITOMI_ID,
                    url = "/imageset/second-slug-501.html",
                )
                driver.insertLegacyManga(
                    id = 1,
                    sourceId = HITOMI_ID,
                    url = "/doujinshi/first-slug-501.html",
                )
                driver.insertLegacyManga(
                    id = 3,
                    sourceId = OTHER_SOURCE_ID,
                    url = "/doujinshi/first-slug-501.html",
                )

                val canonicalUrl = "https://hitomi.la/galleries/501.html"
                val found = repository.getMangaByUrlAndSourceId(canonicalUrl, HITOMI_ID)
                found?.id shouldBe 1L
                found?.url shouldBe "/doujinshi/first-slug-501.html"
                repository.getMangaByUrlAndSourceId("/doujinshi/first-slug-501.html", HITOMI_ID)?.id shouldBe 1L
                repository.getMangaByUrlAndSourceId(canonicalUrl, OTHER_SOURCE_ID) shouldBe null
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `exact flow mirrors the legacy hitomi fallback and stays reactive`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                driver.insertLegacyManga(
                    id = 7,
                    sourceId = HITOMI_ID,
                    url = "/doujinshi/legacy-slug-701.html",
                )
                val canonicalUrl = "https://hitomi.la/galleries/701.html"
                repository.getMangaByUrlAndSourceId(canonicalUrl, HITOMI_ID)?.id shouldBe 7L
                repository.getMangaByUrlAndSourceIdAsFlow(canonicalUrl, HITOMI_ID).first()?.id shouldBe 7L
                repository.getMangaByUrlAndSourceIdAsFlow("/imageset/listing-701.html", HITOMI_ID)
                    .first()?.id shouldBe 7L

                val first = CompletableDeferred<Manga?>()
                val second = CompletableDeferred<Manga?>()
                val third = CompletableDeferred<Manga?>()
                val reactiveUrl = "https://hitomi.la/galleries/702.html"
                val job = launch(start = CoroutineStart.UNDISPATCHED) {
                    repository.getMangaByUrlAndSourceIdAsFlow(reactiveUrl, HITOMI_ID).collect { value ->
                        when {
                            !first.isCompleted -> first.complete(value)
                            !second.isCompleted -> second.complete(value)
                            !third.isCompleted -> third.complete(value)
                        }
                    }
                }
                try {
                    first.await() shouldBe null
                    val inserted = repository.insertNetworkManga(
                        listOf(
                            Manga.create().copy(
                                source = HITOMI_ID,
                                url = "/manga/reactive-slug-702.html",
                                favorite = false,
                                initialized = true,
                            ),
                        ),
                        updateInfo = true,
                    ).single()
                    withTimeout(5_000) { second.await()?.id } shouldBe inserted.id

                    repository.deleteManga(inserted.id)
                    withTimeout(5_000) { third.await() } shouldBe null
                } finally {
                    job.cancel()
                }
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `inserting the old hitomi source id stores and returns the first delegated source and canonical url`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))
                val delegated = HitomiIdentity.SOURCE_IDS.first()

                val variants = listOf(
                    "/doujinshi/some-slug-801.html" to "https://hitomi.la/galleries/801.html",
                    "https://www.hitomi.la/manga/802.html?x=1#frag" to "https://hitomi.la/galleries/802.html",
                    "https://hitomi.la/galleries/803.html" to "https://hitomi.la/galleries/803.html",
                )
                variants.forEach { (legacyUrl, canonicalUrl) ->
                    val inserted = repository.insertNetworkManga(
                        listOf(
                            Manga.create().copy(
                                source = HitomiIdentity.OLD_SOURCE_ID,
                                url = legacyUrl,
                                favorite = false,
                                initialized = true,
                            ),
                        ),
                        updateInfo = true,
                    ).single()

                    inserted.source shouldBe delegated
                    inserted.url shouldBe canonicalUrl
                    repository.getMangaByUrlAndSourceId(canonicalUrl, delegated)?.id shouldBe inserted.id
                    repository.getMangaByUrlAndSourceId(canonicalUrl, HitomiIdentity.OLD_SOURCE_ID) shouldBe null
                }
                repository.getAll().map { it.source }.distinct() shouldBe listOf(delegated)
                repository.getAll().map { it.url } shouldBe variants.map { it.second }

                // Re-inserting the same gallery through the old id conflicts with the delegated row.
                val again = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = HitomiIdentity.OLD_SOURCE_ID,
                            url = "/imageset/another-slug-801.html",
                            favorite = false,
                            initialized = true,
                        ),
                    ),
                    updateInfo = true,
                ).single()
                again.id shouldBe repository.getMangaByUrlAndSourceId(canonicalUrl(801), delegated)?.id
                repository.getAll().size shouldBe variants.size
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `partial update canonicalises hitomi urls and normalises the old source id`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                val row = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = HITOMI_ID,
                            url = canonicalUrl(801),
                            favorite = false,
                            initialized = true,
                        ),
                    ),
                    updateInfo = true,
                ).single()

                repository.update(
                    MangaUpdate(row.id) {
                        url = "/doujinshi/updated-slug-801.html"
                    },
                ) shouldBe true
                repository.getMangaById(row.id).url shouldBe canonicalUrl(801)
                repository.getMangaByUrlAndSourceId(canonicalUrl(801), HITOMI_ID)?.id shouldBe row.id

                val oldSourceRow = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = HitomiIdentity.OLD_SOURCE_ID,
                            url = canonicalUrl(802),
                            favorite = false,
                            initialized = true,
                        ),
                    ),
                    updateInfo = true,
                ).single()
                repository.update(
                    MangaUpdate(oldSourceRow.id) {
                        source = HitomiIdentity.OLD_SOURCE_ID
                    },
                ) shouldBe true
                repository.getMangaById(oldSourceRow.id).source shouldBe HitomiIdentity.delegatedSourceId(
                    HitomiIdentity.OLD_SOURCE_ID,
                )
            } finally {
                driver.close()
            }
        }
    }

    private suspend fun SqlDriver.insertLegacyManga(id: Long, sourceId: Long, url: String) {
        execute(
            null,
            """
            INSERT INTO manga(
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy,
                remote_memo, remote_alt_titles, remote_external_links, remote_extra_info,
                remote_trackers, remote_stats, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized
            ) VALUES (
                $id, $sourceId, '${url.replace("'", "''")}', 'Legacy', 0, 0,
                CAST('{}' AS BLOB), '[]', '[]', '[]', '{}', '{}', '', 0, 0, 0, 1
            )
            """.trimIndent(),
            0,
        ).await()
    }

    private fun canonicalUrl(id: Long) = "https://hitomi.la/galleries/$id.html"

    private companion object {
        const val HITOMI_ID = 690123758188633713L
        const val OTHER_SOURCE_ID = 100L
    }
}
// KUN <--
