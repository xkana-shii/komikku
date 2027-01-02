package komikun.hitomi

import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.backup.RestoreRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.backup.model.RestoredHistory
import tachiyomi.domain.backup.model.RestoredManga
import tachiyomi.domain.backup.model.RestoredMergeSettings
import tachiyomi.domain.backup.model.RestoredMergedEntry
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.toMangaUpdate
import tachiyomi.domain.track.model.Track
import kotlin.time.Instant

class HitomiRestoreRepositoryCoalescingTest {

    private val delegated = HitomiIdentity.SOURCE_IDS.first()
    private val canonical = "https://hitomi.la/galleries/123.html"
    private val legacy = "/doujinshi/slug-123.html"

    @Test
    fun `duplicate canonical complete then legacy empty preserves chapters and history`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            val repository = restoreRepository(database)
            val chapterRepository = ChapterRepositoryImpl(database)
            driver.insertManga(id = 1L, sourceId = delegated, url = canonical)
            chapterRepository.addAll(
                listOf(
                    chapter("/c1", lastModifiedAt = 500L),
                    chapter("/c2", lastModifiedAt = 500L),
                ),
            )
            val chapterIds = chapterRepository.getChapterByMangaId(1L).associate { it.url to it.id }
            driver.insertHistory(chapterIds.getValue("/c1"), readAt = 700L, readDuration = 30L)
            driver.insertHistory(chapterIds.getValue("/c2"), readAt = 800L, readDuration = 40L)

            repository.restoreManga(
                entries = listOf(
                    RestoredManga(
                        manga = hitomiManga(
                            source = delegated,
                            url = canonical,
                            title = "Complete",
                            version = 5L,
                            lastModifiedAt = 100L,
                        ),
                        chapters = listOf(
                            chapter("/c1", read = true, bookmark = true, lastPageRead = 10, version = 5L, lastModifiedAt = 50L),
                            chapter("/c2", read = true, lastPageRead = 20, version = 5L, lastModifiedAt = 50L),
                        ),
                        categoryIds = null,
                        history = listOf(
                            RestoredHistory("/c1", Instant.fromEpochMilliseconds(1_000), 100L),
                            RestoredHistory("/c2", Instant.fromEpochMilliseconds(1_100), 110L),
                        ),
                        tracks = emptyList(),
                        excludedScanlators = emptyList(),
                    ),
                    RestoredManga(
                        manga = hitomiManga(
                            source = HitomiIdentity.OLD_SOURCE_ID,
                            url = legacy,
                            title = "Stale empty",
                            version = 2L,
                            lastModifiedAt = 20L,
                            favorite = false,
                        ),
                        chapters = emptyList(),
                        categoryIds = null,
                        history = emptyList(),
                        tracks = emptyList(),
                        excludedScanlators = emptyList(),
                    ),
                ),
                isSync = true,
                restoreCategories = false,
                restoreTracking = false,
                restoreHistory = true,
                restoreCustomInfo = false,
                removeMissingChaptersBefore = 1_000L,
                update = { it.toMangaUpdate() },
            )

            chapterRepository.getChapterByMangaId(1L).map { it.url }.toSet() shouldBe setOf("/c1", "/c2")
            val history = driver.historyRows()
            history.getValue(chapterIds.getValue("/c1")).readAt shouldBe 1_000L
            history.getValue(chapterIds.getValue("/c2")).readAt shouldBe 1_100L
            driver.mangaRow(1L).run {
                sourceId shouldBe delegated
                url shouldBe canonical
            }
        } finally {
            driver.close()
        }
    }

    @Test
    fun `duplicate entries preserve chapter and history union without pruning`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            val repository = restoreRepository(database)
            val chapterRepository = ChapterRepositoryImpl(database)
            driver.insertManga(id = 1L, sourceId = delegated, url = canonical)
            chapterRepository.addAll(
                listOf(
                    chapter("/c1", lastModifiedAt = 500L),
                    chapter("/c2", lastModifiedAt = 500L),
                ),
            )
            val chapterIds = chapterRepository.getChapterByMangaId(1L).associate { it.url to it.id }
            driver.insertHistory(chapterIds.getValue("/c1"), readAt = 700L, readDuration = 30L)
            driver.insertHistory(chapterIds.getValue("/c2"), readAt = 800L, readDuration = 40L)

            repository.restoreManga(
                entries = listOf(
                    RestoredManga(
                        manga = hitomiManga(
                            source = delegated,
                            url = canonical,
                            title = "Part one",
                            version = 5L,
                            lastModifiedAt = 100L,
                        ),
                        chapters = listOf(chapter("/c1", read = true, version = 5L, lastModifiedAt = 50L)),
                        categoryIds = listOf(1L),
                        history = listOf(RestoredHistory("/c1", Instant.fromEpochMilliseconds(900), 90L)),
                        tracks = emptyList(),
                        excludedScanlators = listOf("a"),
                    ),
                    RestoredManga(
                        manga = hitomiManga(
                            source = HitomiIdentity.OLD_SOURCE_ID,
                            url = legacy,
                            title = "Part two",
                            version = 5L,
                            lastModifiedAt = 100L,
                        ),
                        chapters = listOf(chapter("/c2", read = true, version = 5L, lastModifiedAt = 50L)),
                        categoryIds = listOf(1L, 2L),
                        history = listOf(RestoredHistory("/c2", Instant.fromEpochMilliseconds(950), 95L)),
                        tracks = emptyList(),
                        excludedScanlators = listOf("b"),
                    ),
                ),
                isSync = true,
                restoreCategories = false,
                restoreTracking = false,
                restoreHistory = true,
                restoreCustomInfo = false,
                removeMissingChaptersBefore = 1_000L,
                update = { it.toMangaUpdate() },
            )

            chapterRepository.getChapterByMangaId(1L).map { it.url }.toSet() shouldBe setOf("/c1", "/c2")
            chapterRepository.getChapterByMangaId(1L).first { it.url == "/c1" }.read shouldBe true
            chapterRepository.getChapterByMangaId(1L).first { it.url == "/c2" }.read shouldBe true
            val history = driver.historyRows()
            history.getValue(chapterIds.getValue("/c1")).readAt shouldBe 900L
            history.getValue(chapterIds.getValue("/c2")).readAt shouldBe 950L
        } finally {
            driver.close()
        }
    }

    @Test
    fun `stale duplicate does not undo an accepted exact chapter tombstone`(): Unit = runBlocking {
        val driver = newDriver()
        try {
            val database = DatabaseBindings.providesDatabase(driver)
            val repository = restoreRepository(database)
            val chapterRepository = ChapterRepositoryImpl(database)
            driver.insertManga(id = 1L, sourceId = delegated, url = canonical)
            chapterRepository.addAll(
                listOf(
                    chapter("/c1", lastModifiedAt = 500L),
                    chapter("/c2", lastModifiedAt = 500L),
                ),
            )

            repository.restoreManga(
                entries = listOf(
                    RestoredManga(
                        manga = hitomiManga(
                            source = delegated,
                            url = canonical,
                            title = "Authoritative",
                            version = 5L,
                            lastModifiedAt = 100L,
                        ),
                        // Complete v2 list: /c2 is absent, so it is tombstoned on the server.
                        chapters = listOf(
                            chapter("/c1", read = true, lastPageRead = 7, version = 5L, lastModifiedAt = 50L),
                        ),
                        categoryIds = null,
                        history = emptyList(),
                        tracks = emptyList(),
                        excludedScanlators = emptyList(),
                    ),
                    RestoredManga(
                        manga = hitomiManga(
                            source = HitomiIdentity.OLD_SOURCE_ID,
                            url = legacy,
                            title = "Stale with old chapter",
                            version = 2L,
                            lastModifiedAt = 20L,
                        ),
                        chapters = listOf(
                            chapter("/c1", read = false, lastPageRead = 1, version = 1L, lastModifiedAt = 10L),
                            chapter("/c2", version = 1L, lastModifiedAt = 10L),
                        ),
                        categoryIds = null,
                        history = emptyList(),
                        tracks = emptyList(),
                        excludedScanlators = emptyList(),
                    ),
                ),
                isSync = true,
                restoreCategories = false,
                restoreTracking = false,
                restoreHistory = false,
                restoreCustomInfo = false,
                removeMissingChaptersBefore = 1_000L,
                update = { it.toMangaUpdate() },
            )

            val chapters = chapterRepository.getChapterByMangaId(1L)
            chapters.map { it.url } shouldBe listOf("/c1")
            chapters.single().read shouldBe true
            chapters.single().lastPageRead shouldBe 7
        } finally {
            driver.close()
        }
    }

    @Test
    fun `restored coalescer returns a canonical singleton itself and a shallow legacy copy`() {
        val chapters = listOf(chapter("/c1", read = true))
        val history = listOf(RestoredHistory("/h1", Instant.fromEpochMilliseconds(1_000), 60L))
        val canonicalEntry = RestoredManga(
            manga = hitomiManga(
                source = delegated,
                url = canonical,
                title = "Canonical",
                version = 5L,
                lastModifiedAt = 100L,
            ),
            chapters = chapters,
            categoryIds = null,
            history = history,
            tracks = emptyList(),
            excludedScanlators = emptyList(),
        )
        val legacyEntry = RestoredManga(
            manga = hitomiManga(
                source = HitomiIdentity.OLD_SOURCE_ID,
                url = legacy,
                title = "Legacy",
                version = 2L,
                lastModifiedAt = 20L,
            ),
            chapters = chapters,
            categoryIds = null,
            history = history,
            tracks = emptyList(),
            excludedScanlators = emptyList(),
        )
        val nonHitomi = RestoredManga(
            manga = Manga.create().copy(source = 42L, url = "/other", ogTitle = "Other"),
            chapters = emptyList(),
            categoryIds = null,
            history = emptyList(),
            tracks = emptyList(),
            excludedScanlators = emptyList(),
        )

        assertSame(canonicalEntry, coalesceRestoredMangas(listOf(canonicalEntry)).single())

        val normalized = coalesceRestoredMangas(listOf(legacyEntry)).single()
        assertNotSame(legacyEntry, normalized)
        normalized.manga.source shouldBe delegated
        normalized.manga.url shouldBe canonical
        normalized.manga.ogTitle shouldBe "Legacy"
        // Singleton canonicalization is shallow: chapter/history list references are shared.
        assertSame(chapters, normalized.chapters)
        assertSame(chapters.single(), normalized.chapters.single())
        assertSame(history, normalized.history)
        assertSame(history.single(), normalized.history.single())
        // The input is untouched.
        legacyEntry.manga.source shouldBe HitomiIdentity.OLD_SOURCE_ID
        legacyEntry.manga.url shouldBe legacy

        assertSame(nonHitomi, coalesceRestoredMangas(listOf(nonHitomi)).single())
    }

    @Test
    fun `restored coalescer merges duplicate legacy entries into canonical winner`() {
        val live = RestoredManga(
            manga = Manga.create().copy(
                source = delegated,
                url = canonical,
                ogTitle = "Live",
                favorite = true,
                favoriteModifiedAt = 100L,
                dateAdded = Instant.fromEpochMilliseconds(1_000),
                version = 5L,
                lastModifiedAt = 100L,
            ),
            chapters = listOf(
                Chapter.create().copy(
                    url = "/c1",
                    name = "/c1",
                    read = true,
                    bookmark = true,
                    lastPageRead = 10,
                    version = 3L,
                    lastModifiedAt = 30L,
                ),
            ),
            categoryIds = listOf(1L, 2L),
            history = listOf(RestoredHistory("/h1", Instant.fromEpochMilliseconds(1_000), 60L)),
            tracks = emptyList(),
            excludedScanlators = listOf("a"),
        )
        val stale = RestoredManga(
            manga = Manga.create().copy(
                source = HitomiIdentity.OLD_SOURCE_ID,
                url = legacy,
                ogTitle = "Stale",
                favorite = false,
                favoriteModifiedAt = 50L,
                dateAdded = Instant.fromEpochMilliseconds(0),
                version = 2L,
                lastModifiedAt = 20L,
            ),
            chapters = listOf(
                Chapter.create().copy(
                    url = "/c1",
                    name = "/c1 stale",
                    read = false,
                    bookmark = false,
                    lastPageRead = 2,
                    version = 1L,
                    lastModifiedAt = 10L,
                ),
                Chapter.create().copy(url = "/c2", name = "/c2", version = 1L, lastModifiedAt = 10L),
            ),
            categoryIds = listOf(2L, 3L),
            history = listOf(
                RestoredHistory("/h1", Instant.fromEpochMilliseconds(500), 999L),
                RestoredHistory("/h2", Instant.fromEpochMilliseconds(200), 20L),
            ),
            tracks = emptyList(),
            excludedScanlators = listOf("b"),
        )

        val merged = coalesceRestoredMangas(listOf(live, stale), completeChapterList = false).single()

        merged.manga.source shouldBe delegated
        merged.manga.url shouldBe canonical
        merged.manga.ogTitle shouldBe "Live"
        merged.manga.version shouldBe 5L
        merged.manga.lastModifiedAt shouldBe 100L
        merged.manga.favorite shouldBe true
        merged.manga.favoriteModifiedAt shouldBe 100L
        merged.manga.dateAdded shouldBe Instant.fromEpochMilliseconds(1_000)
        merged.chapters.map { it.url } shouldBe listOf("/c1", "/c2")
        merged.chapters.first().run {
            read shouldBe true
            bookmark shouldBe true
            lastPageRead shouldBe 10
            version shouldBe 3L
            lastModifiedAt shouldBe 30L
            name shouldBe "/c1"
        }
        merged.categoryIds shouldBe listOf(1L, 2L, 3L)
        merged.history.map { it.chapterUrl } shouldBe listOf("/h1", "/h2")
        merged.history.first().run {
            readAt shouldBe Instant.fromEpochMilliseconds(1_000)
            readDuration shouldBe 60L
        }
        merged.excludedScanlators shouldBe listOf("a", "b")
        // Inputs are untouched.
        stale.manga.source shouldBe HitomiIdentity.OLD_SOURCE_ID
        stale.manga.url shouldBe legacy
        live.chapters.single().read shouldBe true
        stale.chapters.first().read shouldBe false
    }

    @Test
    fun `restored coalescer keeps a winning history tombstone over a stale old read`() {
        val winner = RestoredManga(
            manga = Manga.create().copy(
                source = delegated,
                url = canonical,
                version = 5L,
                lastModifiedAt = 100L,
            ),
            chapters = emptyList(),
            categoryIds = null,
            history = listOf(RestoredHistory("/h1", null, 5L)),
            tracks = emptyList(),
            excludedScanlators = emptyList(),
        )
        val stale = RestoredManga(
            manga = Manga.create().copy(
                source = HitomiIdentity.OLD_SOURCE_ID,
                url = legacy,
                version = 2L,
                lastModifiedAt = 20L,
            ),
            chapters = emptyList(),
            categoryIds = null,
            history = listOf(
                RestoredHistory("/h1", Instant.fromEpochMilliseconds(1_000), 50L),
                RestoredHistory("/h2", Instant.fromEpochMilliseconds(500), 20L),
            ),
            tracks = emptyList(),
            excludedScanlators = emptyList(),
        )

        val merged = coalesceRestoredMangas(listOf(winner, stale), completeChapterList = false).single()

        merged.history.map { it.chapterUrl } shouldBe listOf("/h1", "/h2")
        merged.history.first().readAt shouldBe null
        merged.history.first().readDuration shouldBe 5L
        merged.history.last().readAt shouldBe Instant.fromEpochMilliseconds(500)
    }

    @Test
    fun `restored coalescer lets later unfavorite win and ignores stale alias`() {
        val favorite = RestoredManga(
            manga = Manga.create().copy(
                source = delegated,
                url = canonical,
                favorite = true,
                favoriteModifiedAt = 100L,
                dateAdded = Instant.fromEpochMilliseconds(1_000),
                version = 5L,
                lastModifiedAt = 100L,
            ),
            chapters = emptyList(),
            categoryIds = null,
            history = emptyList(),
            tracks = emptyList(),
            excludedScanlators = emptyList(),
        )
        val staleNonFavorite = RestoredManga(
            manga = Manga.create().copy(
                source = HitomiIdentity.OLD_SOURCE_ID,
                url = legacy,
                favorite = false,
                favoriteModifiedAt = 50L,
                dateAdded = null,
                version = 2L,
                lastModifiedAt = 20L,
            ),
            chapters = emptyList(),
            categoryIds = null,
            history = emptyList(),
            tracks = emptyList(),
            excludedScanlators = emptyList(),
        )
        val laterUnfavorite = RestoredManga(
            manga = Manga.create().copy(
                source = delegated,
                url = canonical,
                favorite = false,
                favoriteModifiedAt = 200L,
                dateAdded = null,
                version = 6L,
                lastModifiedAt = 200L,
            ),
            chapters = emptyList(),
            categoryIds = null,
            history = emptyList(),
            tracks = emptyList(),
            excludedScanlators = emptyList(),
        )

        val stillFavorite = coalesceRestoredMangas(listOf(favorite, staleNonFavorite)).single().manga
        stillFavorite.favorite shouldBe true
        stillFavorite.favoriteModifiedAt shouldBe 100L
        stillFavorite.dateAdded shouldBe Instant.fromEpochMilliseconds(1_000)

        val unfavorited = coalesceRestoredMangas(listOf(favorite, laterUnfavorite)).single().manga
        unfavorited.favorite shouldBe false
        unfavorited.favoriteModifiedAt shouldBe 200L
    }

    @Test
    fun `restored coalescer unions tracks and merged entries and keeps winner settings`() {
        fun track(trackerId: Long, score: Double) = Track(
            id = -1,
            mangaId = -1,
            trackerId = trackerId,
            remoteId = trackerId,
            libraryId = null,
            title = "Track $trackerId",
            lastReadVolume = 0.0,
            lastReadChapter = 1.0,
            totalVolumes = 0,
            totalChapters = 2,
            status = 1,
            score = score,
            remoteUrl = "",
            startDate = null,
            finishDate = null,
            private = false,
        )
        val winnerSettings = RestoredMergeSettings(
            chapterSortMode = 2,
            infoMangaUrl = "/info",
            infoMangaSourceId = 1L,
            copyReadState = true,
        )
        val winner = RestoredManga(
            manga = Manga.create().copy(
                source = delegated,
                url = canonical,
                version = 5L,
                lastModifiedAt = 100L,
            ),
            chapters = emptyList(),
            categoryIds = null,
            history = emptyList(),
            tracks = listOf(track(trackerId = 1, score = 8.0)),
            excludedScanlators = emptyList(),
            mergedEntries = listOf(
                RestoredMergedEntry("/x", 1L, fetchChapterUpdates = true, downloadChapters = false, chapterPriority = 1),
            ),
            mergeSettings = winnerSettings,
        )
        val stale = RestoredManga(
            manga = Manga.create().copy(
                source = HitomiIdentity.OLD_SOURCE_ID,
                url = legacy,
                version = 2L,
                lastModifiedAt = 20L,
            ),
            chapters = emptyList(),
            categoryIds = null,
            history = emptyList(),
            tracks = listOf(track(trackerId = 2, score = 5.0), track(trackerId = 1, score = 1.0)),
            excludedScanlators = emptyList(),
            mergedEntries = listOf(
                RestoredMergedEntry("/y", 1L, fetchChapterUpdates = false, downloadChapters = true, chapterPriority = 2),
                RestoredMergedEntry("/x", 1L, fetchChapterUpdates = false, downloadChapters = true, chapterPriority = 9),
            ),
            mergeSettings = RestoredMergeSettings(9, "", 0L, false),
        )

        val merged = coalesceRestoredMangas(listOf(stale, winner), completeChapterList = false).single()

        merged.tracks.map { it.trackerId }.toSet() shouldBe setOf(1L, 2L)
        merged.tracks.single { it.trackerId == 1L }.score shouldBe 8.0
        merged.tracks.single { it.trackerId == 2L }.score shouldBe 5.0
        merged.mergedEntries.map { it.mangaUrl } shouldBe listOf("/y", "/x")
        merged.mergedEntries.single { it.mangaUrl == "/x" }.chapterPriority shouldBe 1
        merged.mergedEntries.single { it.mangaUrl == "/y" }.chapterPriority shouldBe 2
        merged.mergeSettings shouldBe winnerSettings
    }

    @Test
    fun `restored coalescer falls back to another duplicate's settings when the winner has none`() {
        val staleSettings = RestoredMergeSettings(9, "/info", 1L, true)
        val winner = RestoredManga(
            manga = Manga.create().copy(
                source = delegated,
                url = canonical,
                version = 5L,
                lastModifiedAt = 100L,
            ),
            chapters = emptyList(),
            categoryIds = null,
            history = emptyList(),
            tracks = emptyList(),
            excludedScanlators = emptyList(),
            mergeSettings = null,
        )
        val stale = RestoredManga(
            manga = Manga.create().copy(
                source = HitomiIdentity.OLD_SOURCE_ID,
                url = legacy,
                version = 2L,
                lastModifiedAt = 20L,
            ),
            chapters = emptyList(),
            categoryIds = null,
            history = emptyList(),
            tracks = emptyList(),
            excludedScanlators = emptyList(),
            mergeSettings = staleSettings,
        )

        coalesceRestoredMangas(listOf(winner, stale)).single().mergeSettings shouldBe staleSettings
        coalesceRestoredMangas(listOf(winner, stale.copy(mergeSettings = null)))
            .single().mergeSettings shouldBe null
    }

    @Test
    fun `restored coalescer folds internal duplicates in a singleton into a new instance`() {
        fun track(trackerId: Long, score: Double) = Track(
            id = -1,
            mangaId = -1,
            trackerId = trackerId,
            remoteId = trackerId,
            libraryId = null,
            title = "Track $trackerId",
            lastReadVolume = 0.0,
            lastReadChapter = 1.0,
            totalVolumes = 0,
            totalChapters = 2,
            status = 1,
            score = score,
            remoteUrl = "",
            startDate = null,
            finishDate = null,
            private = false,
        )

        fun entry(source: Long, url: String) = RestoredManga(
            manga = hitomiManga(
                source = source,
                url = url,
                title = "Singleton with duplicates",
                version = 5L,
                lastModifiedAt = 100L,
            ),
            chapters = listOf(
                chapter("/c1", read = false, version = 1L, lastModifiedAt = 10L).copy(name = "stale"),
                chapter(
                    "/c1",
                    read = true,
                    bookmark = true,
                    lastPageRead = 7,
                    version = 3L,
                    lastModifiedAt = 30L,
                ).copy(name = "winner"),
            ),
            categoryIds = listOf(1L, 2L, 1L),
            history = listOf(
                RestoredHistory("/h1", Instant.fromEpochMilliseconds(10), 5L),
                RestoredHistory("/h1", Instant.fromEpochMilliseconds(20), 7L),
            ),
            tracks = listOf(track(trackerId = 1L, score = 2.0), track(trackerId = 1L, score = 5.0)),
            excludedScanlators = listOf("a", "a", "b"),
            mergedEntries = listOf(
                RestoredMergedEntry(legacy, HitomiIdentity.OLD_SOURCE_ID, false, false, 1),
                RestoredMergedEntry(canonical, delegated, true, true, 9),
            ),
            mergeSettings = RestoredMergeSettings(2, "/info", 1L, true),
            customInfoIncluded = true,
            mergedMangaReferencesIncluded = false,
        )

        val inputs = listOf(
            entry(delegated, canonical),
            entry(HitomiIdentity.OLD_SOURCE_ID, legacy),
        )
        for (input in inputs) {
            for (completeChapterList in listOf(false, true)) {
                val folded = coalesceRestoredMangas(listOf(input), completeChapterList = completeChapterList).single()

                assertNotSame(input, folded)
                assertNotSame(input.manga, folded.manga)
                folded.manga.source shouldBe delegated
                folded.manga.url shouldBe canonical
                folded.manga.ogTitle shouldBe "Singleton with duplicates"
                folded.customInfoIncluded shouldBe true
                folded.mergedMangaReferencesIncluded shouldBe false
                folded.mergeSettings shouldBe RestoredMergeSettings(2, "/info", 1L, true)

                folded.chapters.map { it.url } shouldBe listOf("/c1")
                folded.chapters.single().run {
                    read shouldBe true
                    bookmark shouldBe true
                    lastPageRead shouldBe 7
                    version shouldBe 3L
                    lastModifiedAt shouldBe 30L
                    name shouldBe "winner"
                }
                folded.history.map { it.chapterUrl } shouldBe listOf("/h1")
                folded.history.single().run {
                    readAt shouldBe Instant.fromEpochMilliseconds(20)
                    readDuration shouldBe 7L
                }
                folded.tracks.map { it.trackerId } shouldBe listOf(1L)
                folded.tracks.single().score shouldBe 2.0
                folded.mergedEntries.map { it.mangaUrl } shouldBe listOf(legacy)
                folded.mergedEntries.single().chapterPriority shouldBe 1
                folded.categoryIds shouldBe listOf(1L, 2L)
                folded.excludedScanlators shouldBe listOf("a", "b")

                // The singleton input and its child objects/lists are untouched.
                assertNotSame(input.chapters, folded.chapters)
                input.chapters.size shouldBe 2
                input.chapters.first().read shouldBe false
                input.chapters.first().name shouldBe "stale"
                input.history.size shouldBe 2
                input.categoryIds shouldBe listOf(1L, 2L, 1L)
                input.tracks.size shouldBe 2
                input.mergedEntries.size shouldBe 2
                input.excludedScanlators shouldBe listOf("a", "a", "b")
                input.manga.source shouldBe if (input.manga.url == canonical) delegated else HitomiIdentity.OLD_SOURCE_ID
                input.manga.url shouldBe if (input.manga.source == delegated) canonical else legacy
            }
        }
    }

    @Test
    fun `restored coalescer folds internal duplicates in a canonical entry beside other entries`() {
        val canonicalEntry = RestoredManga(
            manga = hitomiManga(delegated, canonical, "Canonical duplicates", version = 5L, lastModifiedAt = 100L),
            chapters = listOf(
                chapter("/c1", version = 1L, lastModifiedAt = 10L),
                chapter("/c1", read = true, version = 2L, lastModifiedAt = 20L),
            ),
            categoryIds = listOf(1L, 1L),
            history = emptyList(),
            tracks = emptyList(),
            excludedScanlators = emptyList(),
        )
        val nonHitomi = RestoredManga(
            manga = Manga.create().copy(source = 42L, url = "/other", ogTitle = "Other"),
            chapters = emptyList(),
            categoryIds = null,
            history = emptyList(),
            tracks = emptyList(),
            excludedScanlators = emptyList(),
        )

        val result = coalesceRestoredMangas(listOf(canonicalEntry, nonHitomi))

        result.size shouldBe 2
        assertSame(nonHitomi, result[1])
        val folded = result[0]
        assertNotSame(canonicalEntry, folded)
        folded.chapters.map { it.url } shouldBe listOf("/c1")
        folded.chapters.single().read shouldBe true
        folded.chapters.single().version shouldBe 2L
        folded.categoryIds shouldBe listOf(1L)
        canonicalEntry.chapters.size shouldBe 2
        canonicalEntry.categoryIds shouldBe listOf(1L, 1L)
    }

    private fun hitomiManga(
        source: Long,
        url: String,
        title: String,
        version: Long,
        lastModifiedAt: Long,
        favorite: Boolean = true,
    ) = Manga.create().copy(
        id = 1L,
        source = source,
        url = url,
        ogTitle = title,
        favorite = favorite,
        dateAdded = Instant.fromEpochMilliseconds(1_000),
        updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
        initialized = true,
        lastModifiedAt = lastModifiedAt,
        favoriteModifiedAt = if (favorite) 500L else null,
        version = version,
        notes = "",
        memo = JsonObject(emptyMap()),
    )

    private fun chapter(
        url: String,
        mangaId: Long = 1L,
        read: Boolean = false,
        bookmark: Boolean = false,
        lastPageRead: Int = 0,
        lastModifiedAt: Long = 0L,
        version: Long = 1L,
    ) = Chapter.create().copy(
        mangaId = mangaId,
        url = url,
        name = url,
        read = read,
        bookmark = bookmark,
        lastPageRead = lastPageRead,
        version = version,
        dateFetch = Instant.fromEpochMilliseconds(1_000),
        lastModifiedAt = lastModifiedAt,
    )

    private fun restoreRepository(database: Database) = RestoreRepositoryImpl(
        database = database,
        mangaRepository = MangaRepositoryImpl(database),
        chapterRepository = ChapterRepositoryImpl(database),
        trackRepository = TrackRepositoryImpl(database),
    )

    private suspend fun newDriver(): SqlDriver {
        return JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also {
            Database.Schema.create(it).await()
        }
    }

    private suspend fun SqlDriver.insertManga(
        id: Long,
        sourceId: Long,
        url: String,
    ) {
        execute(
            null,
            """
            INSERT INTO manga(
                id, source_id, remote_url, remote_title, remote_status, remote_update_strategy,
                remote_memo, user_notes, user_reader_flags, user_chapter_flags,
                state_chapter_fetch_interval, state_initialized, remote_cover,
                state_cover_last_modified, last_modified_at, version, is_syncing,
                user_favorite_at, favorite_modified_at, remote_alt_titles, remote_external_links, remote_extra_info, remote_trackers, remote_stats) VALUES (
                $id, $sourceId, '$url', 'Title', 0, 0,
                '{}', '', 0, 0,
                0, 1, NULL,
                123, 1, 1, 0,
                1000, 500, '[]', '[]', '[]', '{}', '{}')
            """.trimIndent(),
            0,
        ).await()
    }

    private suspend fun SqlDriver.insertHistory(chapterId: Long, readAt: Long?, readDuration: Long) {
        execute(
            null,
            "INSERT INTO history(manga_id, chapter_id, read_at, read_duration) VALUES (1, $chapterId, ${readAt ?: "NULL"}, $readDuration)",
            0,
        ).await()
    }

    private data class MangaRow(val sourceId: Long, val url: String)

    private fun SqlDriver.mangaRow(id: Long): MangaRow = executeQuery(
        null,
        "SELECT source_id, remote_url FROM manga WHERE id = $id",
        { cursor ->
            if (cursor.next().value) {
                QueryResult.Value(MangaRow(cursor.getLong(0)!!, cursor.getString(1)!!))
            } else {
                QueryResult.Value(MangaRow(-1L, ""))
            }
        },
        0,
    ).value

    private data class HistoryRow(val readAt: Long?, val readDuration: Long)

    private fun SqlDriver.historyRows(): Map<Long, HistoryRow> = executeQuery(
        null,
        "SELECT chapter_id, read_at, read_duration FROM history",
        { cursor ->
            val rows = mutableMapOf<Long, HistoryRow>()
            while (cursor.next().value) {
                rows[cursor.getLong(0)!!] = HistoryRow(cursor.getLong(1), cursor.getLong(2)!!)
            }
            QueryResult.Value(rows)
        },
        0,
    ).value
}
