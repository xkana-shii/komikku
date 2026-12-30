// KUN -->
package tachiyomi.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.kotest.matchers.shouldBe
import komikun.hitomi.HitomiIdentity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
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

    @Test
    fun `flow legacy fallback prefers a favorite row over a lower id canonical nonfavorite`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                driver.insertLegacyManga(
                    id = 1,
                    sourceId = HITOMI_ID,
                    url = canonicalUrl(901),
                    favoriteAt = null,
                )
                driver.insertLegacyManga(
                    id = 2,
                    sourceId = HITOMI_ID,
                    url = "/doujinshi/legacy-slug-901.html",
                    favoriteAt = 1_000,
                )

                repository.getMangaByUrlAndSourceIdAsFlow(canonicalUrl(901), HITOMI_ID).first()?.let {
                    it.id shouldBe 2L
                    it.favorite shouldBe true
                } ?: error("legacy favorite was not returned")
                repository.getMangaByUrlAndSourceIdAsFlow("/imageset/listing-901.html", HITOMI_ID)
                    .first()?.id shouldBe 2L
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `suspend lookup also prefers a legacy favorite over an exact canonical nonfavorite`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                driver.insertLegacyManga(
                    id = 1,
                    sourceId = HITOMI_ID,
                    url = canonicalUrl(911),
                    favoriteAt = null,
                )
                driver.insertLegacyManga(
                    id = 2,
                    sourceId = HITOMI_ID,
                    url = "/doujinshi/legacy-slug-911.html",
                    favoriteAt = 1_000,
                )

                val found = repository.getMangaByUrlAndSourceId(canonicalUrl(911), HITOMI_ID)
                found?.id shouldBe 2L
                found?.favorite shouldBe true
                repository.getMangaByUrlAndSourceId("/imageset/listing-911.html", HITOMI_ID)?.id shouldBe 2L
                repository.getMangaByUrlAndSourceIdAsFlow(canonicalUrl(911), HITOMI_ID).first()?.id shouldBe 2L
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `legacy fallback prefers the canonical url row at equal favorite state`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                driver.insertLegacyManga(
                    id = 1,
                    sourceId = HITOMI_ID,
                    url = "/doujinshi/legacy-slug-902.html",
                    favoriteAt = null,
                )
                driver.insertLegacyManga(
                    id = 2,
                    sourceId = HITOMI_ID,
                    url = canonicalUrl(902),
                    favoriteAt = null,
                )
                driver.insertLegacyManga(
                    id = 3,
                    sourceId = HITOMI_ID,
                    url = "/imageset/legacy-slug-903.html",
                    favoriteAt = 1_000,
                )
                driver.insertLegacyManga(
                    id = 4,
                    sourceId = HITOMI_ID,
                    url = canonicalUrl(903),
                    favoriteAt = 1_000,
                )

                repository.getMangaByUrlAndSourceIdAsFlow(canonicalUrl(902), HITOMI_ID).first()?.id shouldBe 2L
                repository.getMangaByUrlAndSourceId(canonicalUrl(903), HITOMI_ID)?.id shouldBe 4L
                repository.getMangaByUrlAndSourceIdAsFlow(canonicalUrl(903), HITOMI_ID).first()?.id shouldBe 4L
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `inserting a network manga promotes a legacy favorite row in place`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                val legacyUrl = "/doujinshi/legacy-slug-904.html"
                driver.insertPreservedLegacyManga(
                    id = 42,
                    sourceId = HITOMI_ID,
                    url = legacyUrl,
                    favoriteAt = 1_000,
                )
                driver.insertChapterAndHistory(mangaId = 42, chapterId = 142, historyId = 242)

                val promoted = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = HITOMI_ID,
                            url = canonicalUrl(904),
                            favorite = false,
                            initialized = true,
                            ogTitle = "Fresh",
                            ogThumbnailUrl = "https://cdn/cover",
                        ),
                    ),
                    updateInfo = true,
                ).single()

                promoted.id shouldBe 42L
                promoted.source shouldBe HITOMI_ID
                promoted.url shouldBe canonicalUrl(904)
                promoted.favorite shouldBe true
                promoted.dateAdded shouldBe Instant.fromEpochMilliseconds(1_000)
                promoted.favoriteModifiedAt shouldBe 1_500L
                promoted.notes shouldBe "my notes"
                promoted.viewerFlags shouldBe 3L
                promoted.chapterFlags shouldBe 5L
                promoted.userTitle shouldBe "Edited"
                promoted.lastUpdate shouldBe Instant.fromEpochMilliseconds(111)
                promoted.nextUpdate shouldBe LocalDate.fromEpochDays(222)
                promoted.coverLastModified shouldBe Instant.fromEpochMilliseconds(333)
                promoted.fetchInterval shouldBe 9
                // Library rows keep their own remote details, as the normal insert-network path does.
                promoted.ogTitle shouldBe "Old title"
                (promoted.lastModifiedAt >= 444L) shouldBe true

                repository.getAll().size shouldBe 1
                driver.scalarLong("SELECT count(*) FROM chapter WHERE manga_id = 42") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM history WHERE manga_id = 42") shouldBe 1L
                driver.scalarLong("SELECT user_read FROM chapter WHERE id = 142") shouldBe 1L
                driver.scalarLong("SELECT user_last_page_read FROM chapter WHERE id = 142") shouldBe 5L
                driver.scalarLong("SELECT read_at FROM history WHERE id = 242") shouldBe 3_000L
                repository.getMangaByUrlAndSourceId(canonicalUrl(904), HITOMI_ID)?.id shouldBe 42L

                // A later insert from a legacy listing URL resolves the same canonical row.
                val relisted = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = HITOMI_ID,
                            url = "/imageset/listing-slug-904.html",
                            favorite = false,
                            initialized = true,
                            ogTitle = "Listing",
                        ),
                    ),
                    updateInfo = true,
                ).single()
                relisted.id shouldBe 42L
                relisted.url shouldBe canonicalUrl(904)
                relisted.favorite shouldBe true
                relisted.ogTitle shouldBe "Old title"
                repository.getAll().size shouldBe 1
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `inserting a legacy old id row resolves it in place through the first delegated source`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))
                val delegated = HitomiIdentity.SOURCE_IDS.first()

                driver.insertPreservedLegacyManga(
                    id = 51,
                    sourceId = HitomiIdentity.OLD_SOURCE_ID,
                    url = "/doujinshi/legacy-slug-905.html",
                    favoriteAt = 1_000,
                )
                driver.insertChapterAndHistory(mangaId = 51, chapterId = 151, historyId = 251)

                val promoted = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = HitomiIdentity.OLD_SOURCE_ID,
                            url = "/imageset/listing-slug-905.html",
                            favorite = false,
                            initialized = true,
                            ogTitle = "Fresh",
                        ),
                    ),
                    updateInfo = true,
                ).single()

                promoted.id shouldBe 51L
                promoted.source shouldBe delegated
                promoted.url shouldBe canonicalUrl(905)
                promoted.favorite shouldBe true
                promoted.ogTitle shouldBe "Old title"
                repository.getAll().size shouldBe 1
                repository.getMangaByUrlAndSourceId(canonicalUrl(905), delegated)?.id shouldBe 51L
                driver.scalarLong("SELECT count(*) FROM chapter WHERE manga_id = 51") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM history WHERE manga_id = 51") shouldBe 1L
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `inserting a legacy nonfavorite row applies the fresh details update`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                driver.insertPreservedLegacyManga(
                    id = 61,
                    sourceId = HITOMI_ID,
                    url = "/doujinshi/legacy-slug-906.html",
                    favoriteAt = null,
                )
                val updated = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = HITOMI_ID,
                            url = canonicalUrl(906),
                            favorite = false,
                            initialized = true,
                            ogTitle = "Fresh",
                            ogThumbnailUrl = "https://cdn/fresh",
                            ogArtist = "Artist",
                            ogAuthor = "Author",
                            ogDescription = "Description",
                        ),
                    ),
                    updateInfo = true,
                ).single()

                updated.id shouldBe 61L
                updated.source shouldBe HITOMI_ID
                updated.url shouldBe canonicalUrl(906)
                updated.ogTitle shouldBe "Fresh"
                updated.ogThumbnailUrl shouldBe "https://cdn/fresh"
                updated.ogArtist shouldBe "Artist"
                updated.ogAuthor shouldBe "Author"
                updated.ogDescription shouldBe "Description"
                repository.getAll().size shouldBe 1

                // updateInfo = false normalizes the identity but skips the fresh-details update.
                driver.insertPreservedLegacyManga(
                    id = 62,
                    sourceId = HITOMI_ID,
                    url = "/doujinshi/legacy-slug-907.html",
                    favoriteAt = null,
                )
                val kept = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = HITOMI_ID,
                            url = canonicalUrl(907),
                            favorite = false,
                            initialized = true,
                            ogTitle = "Ignored",
                        ),
                    ),
                    updateInfo = false,
                ).single()
                kept.id shouldBe 62L
                kept.url shouldBe canonicalUrl(907)
                kept.ogTitle shouldBe "Old title"
                repository.getAll().size shouldBe 2
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `non hitomi insertion keeps exact url semantics and does not promote legacy rows`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))
                val legacyUrl = "/doujinshi/other-legacy-908.html"
                driver.insertLegacyManga(id = 71, sourceId = OTHER_SOURCE_ID, url = legacyUrl)

                val inserted = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = OTHER_SOURCE_ID,
                            url = legacyUrl,
                            favorite = false,
                            initialized = true,
                            ogTitle = "Fresh",
                        ),
                    ),
                    updateInfo = true,
                ).single()

                inserted.id shouldBe 71L
                inserted.url shouldBe legacyUrl
                inserted.ogTitle shouldBe "Fresh"
                repository.getAll().size shouldBe 1

                val canonicalInput = "https://hitomi.la/galleries/908.html"
                val exactOnly = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = OTHER_SOURCE_ID,
                            url = canonicalInput,
                            favorite = false,
                            initialized = true,
                        ),
                    ),
                    updateInfo = true,
                ).single()
                (exactOnly.id != inserted.id) shouldBe true
                exactOnly.url shouldBe canonicalInput
                repository.getAll().size shouldBe 2
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `inserting another hitomi language does not promote a legacy row from a different language`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))
                val jvSource = HitomiIdentity.SOURCE_IDS[3]

                driver.insertPreservedLegacyManga(
                    id = 81,
                    sourceId = jvSource,
                    url = "/imageset/legacy-slug-908.html",
                    favoriteAt = 1_000,
                )
                driver.insertPreservedLegacyManga(
                    id = 82,
                    sourceId = jvSource,
                    url = "/imageset/legacy-slug-909.html",
                    favoriteAt = 1_000,
                )

                // The first delegated source does not own the jv legacy row: it inserts its own.
                val separate = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = HitomiIdentity.SOURCE_IDS.first(),
                            url = canonicalUrl(908),
                            favorite = false,
                            initialized = true,
                            ogTitle = "All",
                        ),
                    ),
                    updateInfo = true,
                ).single()
                (separate.id != 81L) shouldBe true
                separate.source shouldBe HitomiIdentity.SOURCE_IDS.first()
                separate.url shouldBe canonicalUrl(908)
                separate.favorite shouldBe false
                repository.getMangaById(81L).let {
                    it.source shouldBe jvSource
                    it.url shouldBe "/imageset/legacy-slug-908.html"
                    it.favorite shouldBe true
                }

                // The language source itself still resolves its own legacy row in place.
                val promoted = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = jvSource,
                            url = canonicalUrl(909),
                            favorite = false,
                            initialized = true,
                            ogTitle = "JV",
                        ),
                    ),
                    updateInfo = true,
                ).single()
                promoted.id shouldBe 82L
                promoted.source shouldBe jvSource
                promoted.url shouldBe canonicalUrl(909)
                promoted.favorite shouldBe true
                repository.getAll().size shouldBe 3
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `a canonical favorite lookup runs only the indexed exact query among many source rows`() {
        runBlocking {
            val delegate = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(delegate).await()
                repeat(200) { index ->
                    delegate.insertLegacyManga(
                        id = (index + 1).toLong(),
                        sourceId = HITOMI_ID,
                        url = "/doujinshi/slug-${1_000 + index}.html",
                    )
                }
                delegate.insertLegacyManga(
                    id = 500L,
                    sourceId = HITOMI_ID,
                    url = canonicalUrl(999),
                    favoriteAt = 1_000,
                )
                val driver = RecordingSqlDriver(delegate)
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                driver.statements.clear()
                val found = repository.getMangaByUrlAndSourceId(canonicalUrl(999), HITOMI_ID)

                found?.id shouldBe 500L
                found?.favorite shouldBe true
                // The exact unique-index lookup alone answers it: no whole-source scan is issued.
                assertEquals(1, driver.statements.size)
                assertTrue(driver.statements.single().contains("remote_url = ?"))
            } finally {
                delegate.close()
            }
        }
    }

    @Test
    fun `a legacy hitomi lookup narrows its candidates instead of scanning the source`() {
        runBlocking {
            val delegate = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(delegate).await()
                repeat(200) { index ->
                    delegate.insertLegacyManga(
                        id = (index + 1).toLong(),
                        sourceId = HITOMI_ID,
                        url = "/doujinshi/slug-${1_000 + index}.html",
                    )
                }
                delegate.insertLegacyManga(
                    id = 500L,
                    sourceId = HITOMI_ID,
                    url = "/doujinshi/legacy-slug-999.html",
                    favoriteAt = 1_000,
                )
                val driver = RecordingSqlDriver(delegate)
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                driver.statements.clear()
                val found = repository.getMangaByUrlAndSourceId(canonicalUrl(999), HITOMI_ID)

                found?.id shouldBe 500L
                found?.favorite shouldBe true
                // The exact lookup misses, then the legacy candidate query narrows by gallery id in
                // SQL over the partial index; no statement is a full-source `getBySource` scan.
                assertEquals(2, driver.statements.size)
                assertTrue(driver.statements.all { it.contains("remote_url") })
                assertTrue(
                    driver.statements.any {
                        it.contains("remote_url NOT GLOB 'https://hitomi.la/galleries/[0-9]*.html'") &&
                            it.contains("remote_url GLOB 'https://hitomi.la/galleries/*[^0-9]*.html'") &&
                            it.contains("GLOB ('*-' || ? || '.html')")
                    },
                )
            } finally {
                delegate.close()
            }
        }
    }

    @Test
    fun `legacy url forms outside the canonical glob match their gallery identity`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))

                driver.insertLegacyManga(
                    id = 601,
                    sourceId = HITOMI_ID,
                    url = "https://hitomi.la/galleries/2d-slug-1001.html",
                    favoriteAt = 1_000,
                )
                driver.insertLegacyManga(
                    id = 602,
                    sourceId = HITOMI_ID,
                    url = "/manga/slug-1002",
                    favoriteAt = 1_000,
                )
                driver.insertLegacyManga(
                    id = 603,
                    sourceId = HITOMI_ID,
                    url = "https://hitomi.la/galleries/1003abc.html",
                )

                repository.getMangaByUrlAndSourceId(canonicalUrl(1001), HITOMI_ID)?.id shouldBe 601L
                repository.getMangaByUrlAndSourceIdAsFlow(canonicalUrl(1001), HITOMI_ID).first()?.id shouldBe 601L
                repository.getMangaByUrlAndSourceId(canonicalUrl(1002), HITOMI_ID)?.id shouldBe 602L
                repository.getMangaByUrlAndSourceIdAsFlow(canonicalUrl(1002), HITOMI_ID).first()?.id shouldBe 602L
                repository.getMangaByUrlAndSourceId(canonicalUrl(1003), HITOMI_ID) shouldBe null
                repository.getMangaByUrlAndSourceId(
                    "https://hitomi.la/galleries/1003abc.html",
                    HITOMI_ID,
                )?.id shouldBe 603L
                repository.getMangaByUrlAndSourceId(canonicalUrl(1001), OTHER_SOURCE_ID) shouldBe null
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `legacy gallery id patterns cover accepted resolver url forms`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))
                val forms = listOf(
                    6_100L to ("https://hitomi.la/galleries/2d-slug-1501.HTML" to 1501L),
                    6_101L to ("/doujinshi/1502.html" to 1502L),
                    6_102L to ("/doujinshi/1503" to 1503L),
                    6_103L to ("http://www.hitomi.la/manga/1504.html?x=1#f" to 1504L),
                    6_104L to ("/imageset/slug-1505.html/" to 1505L),
                    6_105L to ("/imageset/1506?x=1" to 1506L),
                    6_106L to ("https://hitomi.la/galleries/slug-1507?x=1#f" to 1507L),
                    6_107L to ("/doujinshi/slug-1508#" to 1508L),
                    6_108L to ("/doujinshi/1509/#f" to 1509L),
                )
                forms.forEach { (rowId, pair) ->
                    driver.insertLegacyManga(
                        id = rowId,
                        sourceId = HITOMI_ID,
                        url = pair.first,
                        favoriteAt = 1_000,
                    )
                }

                forms.forEach { (rowId, pair) ->
                    val canonical = canonicalUrl(pair.second)
                    repository.getMangaByUrlAndSourceId(canonical, HITOMI_ID)?.id shouldBe rowId
                    repository.getMangaByUrlAndSourceIdAsFlow(canonical, HITOMI_ID).first()?.id shouldBe rowId
                }
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `a canonical old source id row is found by the first delegated source and promotes without a shadow`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))
                val delegated = HitomiIdentity.SOURCE_IDS.first()

                driver.insertPreservedLegacyManga(
                    id = 70,
                    sourceId = HitomiIdentity.OLD_SOURCE_ID,
                    url = canonicalUrl(1101),
                    favoriteAt = 1_000,
                )
                driver.insertChapterAndHistory(mangaId = 70, chapterId = 170, historyId = 270)
                driver.insertPreservedLegacyManga(
                    id = 71,
                    sourceId = HitomiIdentity.OLD_SOURCE_ID,
                    url = canonicalUrl(1102),
                    favoriteAt = 1_000,
                )

                repository.getMangaByUrlAndSourceId(canonicalUrl(1101), delegated)?.let {
                    it.id shouldBe 70L
                    it.favorite shouldBe true
                    it.url shouldBe canonicalUrl(1101)
                } ?: error("canonical old-id row was not found")
                repository.getMangaByUrlAndSourceIdAsFlow(canonicalUrl(1101), delegated).first()?.id shouldBe 70L
                repository.getMangaByUrlAndSourceId(canonicalUrl(1101), HitomiIdentity.SOURCE_IDS[1]) shouldBe null
                repository.getMangaByUrlAndSourceId(canonicalUrl(1101), HitomiIdentity.OLD_SOURCE_ID)?.id shouldBe 70L

                val promoted = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = delegated,
                            url = canonicalUrl(1101),
                            favorite = false,
                            initialized = true,
                            ogTitle = "Fresh",
                        ),
                    ),
                    updateInfo = true,
                ).single()
                promoted.id shouldBe 70L
                promoted.source shouldBe delegated
                promoted.url shouldBe canonicalUrl(1101)
                promoted.favorite shouldBe true
                promoted.notes shouldBe "my notes"
                driver.scalarLong("SELECT count(*) FROM chapter WHERE manga_id = 70") shouldBe 1L
                driver.scalarLong("SELECT count(*) FROM history WHERE manga_id = 70") shouldBe 1L

                val promotedFromOldId = repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = HitomiIdentity.OLD_SOURCE_ID,
                            url = canonicalUrl(1102),
                            favorite = false,
                            initialized = true,
                            ogTitle = "Fresh old",
                        ),
                    ),
                    updateInfo = true,
                ).single()
                promotedFromOldId.id shouldBe 71L
                promotedFromOldId.source shouldBe delegated
                promotedFromOldId.url shouldBe canonicalUrl(1102)
                promotedFromOldId.favorite shouldBe true
                repository.getAll().size shouldBe 2
                driver.scalarLong(
                    "SELECT count(*) FROM manga WHERE source_id = ${HitomiIdentity.OLD_SOURCE_ID}",
                ) shouldBe 0L
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `exact lookup prefers the requested source row over a coexisting old id alias`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))
                val delegated = HitomiIdentity.SOURCE_IDS.first()
                driver.insertPreservedLegacyManga(
                    id = 30,
                    sourceId = delegated,
                    url = canonicalUrl(1201),
                    favoriteAt = null,
                )
                driver.insertPreservedLegacyManga(
                    id = 29,
                    sourceId = HitomiIdentity.OLD_SOURCE_ID,
                    url = canonicalUrl(1201),
                    favoriteAt = 1_000,
                )
                driver.insertPreservedLegacyManga(
                    id = 31,
                    sourceId = HitomiIdentity.OLD_SOURCE_ID,
                    url = canonicalUrl(1202),
                    favoriteAt = 1_000,
                )

                // Both canonical rows exist: the requested source row wins over the lower-id,
                // favourite old-id alias; the alias's favorite does not outrank source preference.
                repository.getMangaByUrlAndSourceId(canonicalUrl(1201), delegated).let {
                    it?.id shouldBe 30L
                    it?.favorite shouldBe false
                }
                repository.getMangaByUrlAndSourceIdAsFlow(canonicalUrl(1201), delegated).first()?.id shouldBe 30L
                // Asking for the old id itself still resolves its own row.
                repository.getMangaByUrlAndSourceId(canonicalUrl(1201), HitomiIdentity.OLD_SOURCE_ID)?.id shouldBe 29L
                // With no requested-source row the old-id alias is still found.
                repository.getMangaByUrlAndSourceId(canonicalUrl(1202), delegated)?.let {
                    it.id shouldBe 31L
                    it.favorite shouldBe true
                }
                repository.getMangaByUrlAndSourceIdAsFlow(canonicalUrl(1202), delegated).first()?.id shouldBe 31L
            } finally {
                driver.close()
            }
        }
    }

    @Test
    fun `hitomi flows with no gallery id suppress duplicate emissions`() {
        runBlocking {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                Database.Schema.create(driver).await()
                val repository = MangaRepositoryImpl(DatabaseBindings.providesDatabase(driver))
                val delegated = HitomiIdentity.SOURCE_IDS.first()
                driver.insertLegacyManga(
                    id = 80,
                    sourceId = delegated,
                    url = "/favicon.ico",
                    favoriteAt = 1_000,
                )

                assertDistinctNoGalleryIdFlow(
                    repository = repository,
                    flow = repository.getMangaByUrlAndSourceIdAsFlow("/favicon.ico", delegated),
                    rowId = 80L,
                    updatedNotes = "exact-updated",
                )
                assertDistinctNoGalleryIdFlow(
                    repository = repository,
                    flow = repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                        "/favicon.ico",
                        HitomiIdentity.SOURCE_IDS,
                        preferredSourceId = delegated,
                    ),
                    rowId = 80L,
                    updatedNotes = "membership-updated",
                )
            } finally {
                driver.close()
            }
        }
    }

    private suspend fun assertDistinctNoGalleryIdFlow(
        repository: MangaRepositoryImpl,
        flow: Flow<Manga?>,
        rowId: Long,
        updatedNotes: String,
    ) {
        coroutineScope {
            val emissions = Channel<Manga?>(Channel.UNLIMITED)
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                flow.collect { emissions.send(it) }
            }
            try {
                withTimeout(5_000) { emissions.receive() }?.id shouldBe rowId

                repository.insertNetworkManga(
                    listOf(
                        Manga.create().copy(
                            source = OTHER_SOURCE_ID,
                            url = "/other/noise-$updatedNotes",
                            favorite = false,
                            initialized = true,
                        ),
                    ),
                    updateInfo = true,
                )
                withTimeoutOrNull(1_000) { emissions.receive() } shouldBe null

                repository.update(
                    MangaUpdate(rowId) {
                        notes = updatedNotes
                    },
                ) shouldBe true
                withTimeout(5_000) { emissions.receive() }?.notes shouldBe updatedNotes
            } finally {
                job.cancel()
            }
        }
    }

    private suspend fun SqlDriver.insertLegacyManga(
        id: Long,
        sourceId: Long,
        url: String,
        favoriteAt: Long? = null,
    ) {
        execute(
            null,
            """
            INSERT INTO manga(
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy,
                remote_memo, remote_alt_titles, remote_external_links, remote_extra_info,
                remote_trackers, remote_stats, user_favorite_at, user_notes, user_reader_flags,
                user_chapter_flags, state_chapter_fetch_interval, state_initialized
            ) VALUES (
                $id, $sourceId, '${url.replace("'", "''")}', 'Legacy', 0, 0,
                CAST('{}' AS BLOB), '[]', '[]', '[]', '{}', '{}', ${favoriteAt ?: "NULL"},
                '', 0, 0, 0, 1
            )
            """.trimIndent(),
            0,
        ).await()
    }

    private suspend fun SqlDriver.insertPreservedLegacyManga(
        id: Long,
        sourceId: Long,
        url: String,
        favoriteAt: Long?,
    ) {
        execute(
            null,
            """
            INSERT INTO manga(
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy,
                remote_memo, remote_alt_titles, remote_external_links, remote_extra_info,
                remote_trackers, remote_stats, user_favorite_at, favorite_modified_at, user_notes,
                user_reader_flags, user_chapter_flags, state_chapter_last_update,
                state_chapter_next_update, state_chapter_fetch_interval, state_cover_last_modified,
                state_initialized, last_modified_at, version, is_syncing, user_title
            ) VALUES (
                $id, $sourceId, '${url.replace("'", "''")}', 'Old title', 0, 0,
                CAST('{}' AS BLOB), '[]', '[]', '[]', '{}', '{}',
                ${favoriteAt ?: "NULL"}, 1500, 'my notes', 3, 5, 111, 222, 9, 333,
                1, 444, 7, 0, 'Edited'
            )
            """.trimIndent(),
            0,
        ).await()
    }

    private suspend fun SqlDriver.insertChapterAndHistory(mangaId: Long, chapterId: Long, historyId: Long) {
        execute(
            null,
            """
            INSERT INTO chapter(
                id, manga_id, remote_url, remote_name, remote_number, remote_order, remote_memo,
                user_read, user_bookmark, user_last_page_read, state_date_fetch,
                last_modified_at, version, is_syncing, remote_scanlators, remote_content_access,
                remote_stats, remote_has_music
            ) VALUES (
                $chapterId, $mangaId, '/chapter/$chapterId', 'Chapter', 1.0, 1, CAST('{}' AS BLOB),
                1, 1, 5, 100, 10, 1, 0, '[]', 0, '{}', 0
            )
            """.trimIndent(),
            0,
        ).await()
        execute(
            null,
            "INSERT INTO history(id, chapter_id, manga_id, read_at, read_duration) " +
                "VALUES ($historyId, $chapterId, $mangaId, 3000, 60)",
            0,
        ).await()
    }

    private fun SqlDriver.scalarLong(sql: String): Long? = executeQuery(
        null,
        sql,
        { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0) else null) },
        0,
    ).value

    private class RecordingSqlDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
        val statements = mutableListOf<String>()

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            statements += sql
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            statements += sql
            return delegate.execute(identifier, sql, parameters, binders)
        }
    }

    private fun canonicalUrl(id: Long) = "https://hitomi.la/galleries/$id.html"

    private companion object {
        const val HITOMI_ID = 690123758188633713L
        const val OTHER_SOURCE_ID = 100L
    }
}
// KUN <--
