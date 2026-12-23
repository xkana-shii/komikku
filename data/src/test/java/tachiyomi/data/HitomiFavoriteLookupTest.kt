// KUN -->
package tachiyomi.data

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import io.kotest.matchers.shouldBe
import komikun.hitomi.HitomiIdentity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import org.junit.jupiter.api.Test
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaStats
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.model.MangaUpdate
import kotlin.time.Instant

/**
 * The delegated Hitomi family shares gallery ids across language sources, so browse/search/feed
 * membership lookups resolve the user's favourite across the whole family, preferring the source
 * that rendered the listing, then falling back to that exact source's row (even a non-favourite)
 * so removing the last favourite still emits an updated row instead of retaining a stale one.
 * Foreign non-favourites and non-Hitomi sources keep their exact semantics.
 */
class HitomiFavoriteLookupTest {

    private val allSource = HitomiIdentity.SOURCE_IDS.first()
    private val enSource = HitomiIdentity.SOURCE_IDS[1]
    private val idSource = HitomiIdentity.SOURCE_IDS[2]
    private val jvSource = HitomiIdentity.SOURCE_IDS[3]

    @Test
    fun `preferred favorite wins and another language favorite is found`() {
        runBlocking {
            withRepository { repository ->
                val canonicalUrl = "https://hitomi.la/galleries/601.html"
                val en = insertFavorite(repository, enSource, "/doujinshi/en-slug-601.html", title = "EN")
                val jv = insertFavorite(repository, jvSource, "/imageset/jv-slug-601.html", title = "JV")

                en.url shouldBe canonicalUrl
                jv.url shouldBe canonicalUrl
                repository.getMembershipMangaByUrlAndSourceIds(
                    "/manga/listing-slug-601.html",
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = jvSource,
                )?.id shouldBe jv.id
                repository.getMembershipMangaByUrlAndSourceIds(
                    canonicalUrl,
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = enSource,
                )?.id shouldBe en.id
                // A preferred source without a row falls back to the lowest id favourite.
                repository.getMembershipMangaByUrlAndSourceIds(
                    canonicalUrl,
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = idSource,
                )?.id shouldBe en.id
            }
        }
    }

    @Test
    fun `a nonfavorite exact shadow does not hide a foreign hitomi favorite`() {
        runBlocking {
            withRepository { repository ->
                val canonicalUrl = "https://hitomi.la/galleries/602.html"
                val shadow = insertManga(repository, enSource, canonicalUrl, favorite = false, title = "Shadow")
                val favorite = insertFavorite(repository, idSource, "/manga/id-slug-602.html", title = "Favorite")

                (shadow.id != favorite.id) shouldBe true
                repository.getMembershipMangaByUrlAndSourceIds(
                    canonicalUrl,
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = enSource,
                )?.let {
                    it.id shouldBe favorite.id
                    it.source shouldBe idSource
                    it.favorite shouldBe true
                    it.url shouldBe canonicalUrl
                }
            }
        }
    }

    @Test
    fun `with no favorite the exact source row is returned and foreign nonfavorites are excluded`() {
        runBlocking {
            withRepository { repository ->
                val canonicalUrl = "https://hitomi.la/galleries/603.html"
                val shadow = insertManga(repository, enSource, canonicalUrl, favorite = false, title = "Shadow")
                insertManga(repository, idSource, canonicalUrl, favorite = false, title = "Foreign shadow")

                // The exact browsed source row comes back even though it is not a favorite.
                repository.getMembershipMangaByUrlAndSourceIds(
                    canonicalUrl,
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = enSource,
                )?.let {
                    it.id shouldBe shadow.id
                    it.source shouldBe enSource
                    it.favorite shouldBe false
                    it.url shouldBe canonicalUrl
                }
                repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                    canonicalUrl,
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = enSource,
                ).first()?.id shouldBe shadow.id

                // With neither a favorite nor an exact source row, foreign nonfavorites still yield null.
                val noExactUrl = "https://hitomi.la/galleries/613.html"
                insertManga(repository, idSource, noExactUrl, favorite = false, title = "Foreign only")
                repository.getMembershipMangaByUrlAndSourceIds(
                    noExactUrl,
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = enSource,
                ) shouldBe null
                repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                    noExactUrl,
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = enSource,
                ).first() shouldBe null
            }
        }
    }

    @Test
    fun `multiple favorites order by preferred exact source then lowest id`() {
        runBlocking {
            withRepository { repository ->
                val canonicalUrl = "https://hitomi.la/galleries/604.html"
                val en = insertFavorite(repository, enSource, canonicalUrl, title = "EN")
                val id = insertFavorite(repository, idSource, canonicalUrl, title = "ID")
                val jv = insertFavorite(repository, jvSource, canonicalUrl, title = "JV")

                (en.id < id.id && id.id < jv.id) shouldBe true
                // Preferred exact source wins even when it has the highest id.
                repository.getMembershipMangaByUrlAndSourceIds(
                    "/doujinshi/listing-604.html",
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = jvSource,
                )?.id shouldBe jv.id
                // With several favorites and no preferred row, the lowest id wins.
                repository.getMembershipMangaByUrlAndSourceIds(
                    canonicalUrl,
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = allSource,
                )?.id shouldBe en.id
            }
        }
    }

    @Test
    fun `empty source ids guard returns null`() {
        runBlocking {
            withRepository { repository ->
                repository.getMembershipMangaByUrlAndSourceIds(
                    "https://hitomi.la/galleries/605.html",
                    emptyList(),
                    preferredSourceId = enSource,
                ) shouldBe null
                repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                    "https://hitomi.la/galleries/605.html",
                    emptyList(),
                    preferredSourceId = enSource,
                ).first() shouldBe null
            }
        }
    }

    @Test
    fun `non hitomi sources keep exact url semantics`() {
        runBlocking {
            withRepository { repository ->
                val storedUrl = "/doujinshi/slug-606.html"
                val favorite = insertFavorite(repository, OTHER_SOURCE, storedUrl, title = "Other")

                favorite.url shouldBe storedUrl
                repository.getMembershipMangaByUrlAndSourceIds(
                    storedUrl,
                    listOf(OTHER_SOURCE),
                    preferredSourceId = OTHER_SOURCE,
                )?.id shouldBe favorite.id
                repository.getMembershipMangaByUrlAndSourceIds(
                    "https://hitomi.la/galleries/606.html",
                    listOf(OTHER_SOURCE),
                    preferredSourceId = OTHER_SOURCE,
                ) shouldBe null

                // Non-Hitomi membership is the exact (url, source) row, favorite or not.
                val nonFavorite = insertManga(repository, OTHER_SOURCE, "/exact/non-favorite", favorite = false, title = "Exact")
                repository.getMembershipMangaByUrlAndSourceIds(
                    "/exact/non-favorite",
                    listOf(OTHER_SOURCE),
                    preferredSourceId = OTHER_SOURCE,
                )?.id shouldBe nonFavorite.id
            }
        }
    }

    @Test
    fun `reactive family lookup emits when a favorite is added`() {
        runBlocking {
            withRepository { repository ->
                val listingUrl = "/manga/listing-slug-607.html"
                val canonicalUrl = "https://hitomi.la/galleries/607.html"
                val first = CompletableDeferred<Manga?>()
                val second = CompletableDeferred<Manga?>()
                val job = launch(start = CoroutineStart.UNDISPATCHED) {
                    repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                        listingUrl,
                        HitomiIdentity.SOURCE_IDS,
                        preferredSourceId = enSource,
                    ).collect { value ->
                        if (!first.isCompleted) {
                            first.complete(value)
                        } else if (!second.isCompleted) {
                            second.complete(value)
                        }
                    }
                }
                try {
                    first.await() shouldBe null

                    val inserted = insertFavorite(repository, jvSource, canonicalUrl, title = "JV")
                    val emitted = withTimeout(5_000) { second.await() }
                    emitted?.id shouldBe inserted.id
                } finally {
                    job.cancel()
                }
            }
        }
    }

    @Test
    fun `reactive family lookup emits the exact nonfavorite row after the last favorite is removed`() {
        runBlocking {
            withRepository { repository ->
                val canonicalUrl = "https://hitomi.la/galleries/608.html"
                val shadow = insertManga(repository, enSource, canonicalUrl, favorite = false, title = "Shadow")
                val favorite = insertFavorite(repository, jvSource, canonicalUrl, title = "Favorite")
                val first = CompletableDeferred<Manga?>()
                val second = CompletableDeferred<Manga?>()
                val job = launch(start = CoroutineStart.UNDISPATCHED) {
                    repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                        canonicalUrl,
                        HitomiIdentity.SOURCE_IDS,
                        preferredSourceId = enSource,
                    ).collect { value ->
                        if (!first.isCompleted) {
                            first.complete(value)
                        } else if (!second.isCompleted) {
                            second.complete(value)
                        }
                    }
                }
                try {
                    first.await()?.id shouldBe favorite.id
                    first.await()?.favorite shouldBe true

                    repository.update(
                        MangaUpdate(favorite.id) {
                            this.favorite = false
                            dateAdded = null
                        },
                    ) shouldBe true

                    val emitted = withTimeout(5_000) { second.await() }
                    emitted?.id shouldBe shadow.id
                    emitted?.source shouldBe enSource
                    emitted?.favorite shouldBe false
                } finally {
                    job.cancel()
                }
            }
        }
    }

    @Test
    fun `reactive family lookup emits null after the last favorite is removed without an exact row`() {
        runBlocking {
            withRepository { repository ->
                val canonicalUrl = "https://hitomi.la/galleries/609.html"
                val favorite = insertFavorite(repository, jvSource, canonicalUrl, title = "Favorite")
                val first = CompletableDeferred<Manga?>()
                val second = CompletableDeferred<Manga?>()
                val job = launch(start = CoroutineStart.UNDISPATCHED) {
                    repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                        canonicalUrl,
                        HitomiIdentity.SOURCE_IDS,
                        preferredSourceId = enSource,
                    ).collect { value ->
                        if (!first.isCompleted) {
                            first.complete(value)
                        } else if (!second.isCompleted) {
                            second.complete(value)
                        }
                    }
                }
                try {
                    first.await()?.id shouldBe favorite.id

                    repository.update(
                        MangaUpdate(favorite.id) {
                            this.favorite = false
                            dateAdded = null
                        },
                    ) shouldBe true

                    withTimeout(5_000) { second.await() } shouldBe null
                } finally {
                    job.cancel()
                }
            }
        }
    }

    @Test
    fun `legacy hitomi favorite is found by canonical and listing lookups`() {
        runBlocking {
            withDatabase { repository, database ->
                val legacyUrl = "/imageset/legacy-slug-610.html"
                val legacy = database.insertLegacyManga(
                    sourceId = jvSource,
                    url = legacyUrl,
                    favorite = true,
                    title = "Legacy favorite",
                )

                listOf("https://hitomi.la/galleries/610.html", "/manga/listing-slug-610.html").forEach { lookupUrl ->
                    val found = repository.getMembershipMangaByUrlAndSourceIds(
                        lookupUrl,
                        HitomiIdentity.SOURCE_IDS,
                        preferredSourceId = enSource,
                    )
                    found?.id shouldBe legacy
                    found?.source shouldBe jvSource
                    found?.favorite shouldBe true
                    found?.url shouldBe legacyUrl
                    repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                        lookupUrl,
                        HitomiIdentity.SOURCE_IDS,
                        preferredSourceId = enSource,
                    ).first()?.id shouldBe legacy
                }
            }
        }
    }

    @Test
    fun `legacy hitomi favorite beats an exact canonical nonfavorite`() {
        runBlocking {
            withDatabase { repository, database ->
                val canonicalUrl = "https://hitomi.la/galleries/611.html"
                val shadow = insertManga(repository, enSource, canonicalUrl, favorite = false, title = "Shadow")
                val legacyFavorite = database.insertLegacyManga(
                    sourceId = jvSource,
                    url = "/imageset/legacy-slug-611.html",
                    favorite = true,
                    title = "Legacy favorite",
                )
                (shadow.id != legacyFavorite) shouldBe true

                repository.getMembershipMangaByUrlAndSourceIds(
                    canonicalUrl,
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = enSource,
                )?.let {
                    it.id shouldBe legacyFavorite
                    it.source shouldBe jvSource
                    it.favorite shouldBe true
                } ?: error("legacy favorite was not found")
                repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                    canonicalUrl,
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = enSource,
                ).first()?.id shouldBe legacyFavorite
            }
        }
    }

    @Test
    fun `legacy nonfavorite is the preferred source fallback and foreign legacy nonfavorites are excluded`() {
        runBlocking {
            withDatabase { repository, database ->
                val preferredLegacyUrl = "/doujinshi/legacy-slug-612.html"
                val preferred = database.insertLegacyManga(
                    sourceId = enSource,
                    url = preferredLegacyUrl,
                    favorite = false,
                    title = "Legacy preferred",
                )
                val foreign = database.insertLegacyManga(
                    sourceId = jvSource,
                    url = "/imageset/legacy-slug-613.html",
                    favorite = false,
                    title = "Legacy foreign",
                )
                (preferred != foreign) shouldBe true

                repository.getMembershipMangaByUrlAndSourceIds(
                    "https://hitomi.la/galleries/612.html",
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = enSource,
                )?.let {
                    it.id shouldBe preferred
                    it.source shouldBe enSource
                    it.favorite shouldBe false
                    it.url shouldBe preferredLegacyUrl
                } ?: error("preferred legacy nonfavorite was not found")
                repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                    "https://hitomi.la/galleries/612.html",
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = enSource,
                ).first()?.id shouldBe preferred

                repository.getMembershipMangaByUrlAndSourceIds(
                    "https://hitomi.la/galleries/613.html",
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = enSource,
                ) shouldBe null
                repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                    "https://hitomi.la/galleries/613.html",
                    HitomiIdentity.SOURCE_IDS,
                    preferredSourceId = enSource,
                ).first() shouldBe null
            }
        }
    }

    @Test
    fun `legacy hitomi membership lookup does not cross source ids`() {
        runBlocking {
            withDatabase { repository, database ->
                val legacyJv = database.insertLegacyManga(
                    sourceId = jvSource,
                    url = "/imageset/legacy-slug-615.html",
                    favorite = true,
                    title = "Legacy JV",
                )
                val canonicalUrl = "https://hitomi.la/galleries/615.html"

                repository.getMembershipMangaByUrlAndSourceIds(
                    canonicalUrl,
                    listOf(enSource),
                    preferredSourceId = enSource,
                ) shouldBe null
                repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                    canonicalUrl,
                    listOf(enSource),
                    preferredSourceId = enSource,
                ).first() shouldBe null
                repository.getMembershipMangaByUrlAndSourceIds(
                    canonicalUrl,
                    listOf(jvSource),
                    preferredSourceId = enSource,
                )?.id shouldBe legacyJv
                repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                    canonicalUrl,
                    listOf(jvSource),
                    preferredSourceId = enSource,
                ).first()?.id shouldBe legacyJv
            }
        }
    }

    @Test
    fun `legacy hitomi membership flow reacts to insert favorite update and delete`() {
        runBlocking {
            withDatabase { repository, database ->
                val lookupUrl = "https://hitomi.la/galleries/614.html"
                val emissions = Channel<Manga?>(Channel.UNLIMITED)
                val job = launch(start = CoroutineStart.UNDISPATCHED) {
                    repository.getMembershipMangaByUrlAndSourceIdsAsFlow(
                        lookupUrl,
                        HitomiIdentity.SOURCE_IDS,
                        preferredSourceId = enSource,
                    ).collect { emissions.send(it) }
                }
                try {
                    withTimeout(5_000) { emissions.receive() } shouldBe null

                    val added = database.insertLegacyManga(
                        sourceId = jvSource,
                        url = "/imageset/legacy-slug-614.html",
                        favorite = true,
                        title = "Legacy favorite",
                    )
                    withTimeout(5_000) { emissions.receive()?.id } shouldBe added

                    repository.update(
                        MangaUpdate(added) {
                            favorite = false
                            dateAdded = null
                        },
                    ) shouldBe true
                    withTimeout(5_000) { emissions.receive() } shouldBe null

                    repository.update(
                        MangaUpdate(added) {
                            favorite = true
                            dateAdded = Instant.fromEpochMilliseconds(2_000)
                        },
                    ) shouldBe true
                    withTimeout(5_000) { emissions.receive()?.id } shouldBe added

                    repository.deleteManga(added)
                    withTimeout(5_000) { emissions.receive() } shouldBe null
                } finally {
                    job.cancel()
                }
            }
        }
    }

    private suspend fun withRepository(block: suspend (MangaRepositoryImpl) -> Unit) {
        withDatabase { repository, _ -> block(repository) }
    }

    private suspend fun withDatabase(block: suspend (MangaRepositoryImpl, Database) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver).await()
            val database = DatabaseBindings.providesDatabase(driver)
            block(MangaRepositoryImpl(database), database)
        } finally {
            driver.close()
        }
    }

    private suspend fun Database.insertLegacyManga(
        sourceId: Long,
        url: String,
        favorite: Boolean,
        title: String,
    ): Long = mangaQueries.insert(
        sourceId = sourceId,
        remoteUrl = url,
        remoteTitle = title,
        remoteAuthor = null,
        remoteArtist = null,
        remoteDescription = null,
        remoteGenre = null,
        remoteStatus = MangaStatus.Unknown,
        remoteCover = null,
        remoteUpdateStrategy = UpdateStrategy.ALWAYS_UPDATE,
        remoteMemo = buildJsonObject {},
        remoteAltTitles = emptyList(),
        remoteBanner = null,
        remoteLanguage = null,
        remoteOriginalLanguage = null,
        remoteContentRating = null,
        remoteRating = null,
        remoteReadingMode = null,
        remoteExternalLinks = emptyList(),
        remoteExtraInfo = emptyList(),
        remoteTrackers = emptyMap(),
        remoteStats = MangaStats(),
        userFavoriteAt = if (favorite) Instant.fromEpochMilliseconds(1_000) else null,
        userNotes = "",
        userReaderFlags = 0,
        userChapterFlags = 0,
        stateChapterLastUpdate = null,
        stateChapterNextUpdate = null,
        stateChapterFetchInterval = 0,
        stateCoverLastModified = null,
        stateInitialized = true,
        lastModifiedAt = 0,
        version = 0,
        isSyncing = 0,
        favoriteModifiedAt = null,
        // KNS -->
        userBlacklistedChapters = emptyList(),
        userScanlatorPriority = emptyList(),
        userScanlatorRangeRules = emptyList(),
        userSmartMergeOverride = null,
        // KNS <--
    ).awaitAsOne()

    private suspend fun insertManga(
        repository: MangaRepositoryImpl,
        sourceId: Long,
        url: String,
        favorite: Boolean,
        title: String,
    ): Manga {
        val manga = Manga.create().copy(
            source = sourceId,
            url = url,
            favorite = favorite,
            dateAdded = if (favorite) Instant.fromEpochMilliseconds(1_000) else null,
            initialized = true,
            ogTitle = title,
        )
        return repository.insertNetworkManga(listOf(manga), updateInfo = true).single()
    }

    private suspend fun insertFavorite(
        repository: MangaRepositoryImpl,
        sourceId: Long,
        url: String,
        title: String,
    ): Manga = insertManga(repository, sourceId, url, favorite = true, title = title)

    private companion object {
        const val OTHER_SOURCE = 100L
    }
}
// KUN <--
