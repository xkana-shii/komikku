package komikun.hitomi

import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import exh.metadata.metadata.HitomiSearchMetadata
import exh.metadata.metadata.base.RaisedTag
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mihon.domain.manga.model.toDomainManga
import mihon.domain.source.interactor.UpdateMangaFromRemote
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.ContentRating
import tachiyomi.domain.manga.model.ExternalLink
import tachiyomi.domain.manga.model.ExtraInfo
import tachiyomi.domain.manga.model.MangaRating
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.model.MangaStats
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.model.MangaTracker
import tachiyomi.domain.manga.model.PreferredReadingMode
import tachiyomi.domain.manga.repository.MangaRepository

/**
 * The Hitomi metadata path runs through `UpdateMangaFromRemote`, so a lossy `createMangaInfo`
 * silently wipes the stored remote metadata on the next update. The real metadata object builds the
 * source's `SManga`; the repository captures what would be persisted.
 */
class HitomiRemoteUpdatePreservationTest {

    @Test
    fun `hitomi metadata update persists every preserved smanga field`() = runBlocking<Unit> {
        val sourceMemo = buildJsonObject { put("mihon.test", "keep") }
        val incoming = SManga.create().apply {
            url = "/manga/some-title-slug-12345.html"
            title = "Incoming title"
            altTitles = listOf("Alt title")
            thumbnail_url = "https://incoming/cover.jpg"
            banner = "https://incoming/banner.jpg"
            artist = "Incoming artist"
            author = "Incoming author"
            status = SManga.ONGOING
            language = "ja"
            originalLanguage = "ja"
            contentRating = SManga.ContentRating.Mature
            rating = SManga.Rating(score = 87, votes = 42)
            description = "Incoming description"
            genres = listOf("Original genre")
            externalLinks = listOf(
                SManga.ExternalLink(label = "Official", url = "https://official.example", language = "en"),
            )
            extraInfo = listOf(SManga.ExtraInfo(label = "Pages", value = "20"))
            trackers = mapOf(SManga.Tracker.AniList to "anilist-1")
            stats = SManga.Stats(views = 100, likes = 20, followers = 5)
            readingMode = SManga.ReadingMode.LongStrip
            update_strategy = UpdateStrategy.ALWAYS_UPDATE
            initialized = true
            this.memo = sourceMemo
        }
        val localManga = incoming.toDomainManga(sourceId = 2L).copy(id = 1L)

        val metadata = HitomiSearchMetadata().apply {
            hlId = "12345"
            title = "Hitomi title"
            artists = listOf("Alice", "Bob")
            tags += RaisedTag(null, "Action", HitomiSearchMetadata.TAG_TYPE_DEFAULT)
            tags += RaisedTag(null, "Drama", HitomiSearchMetadata.TAG_TYPE_DEFAULT)
        }
        val source = mockk<Source> {
            every { language } returns "en"
            coEvery { getMangaUpdate(any(), any(), true, false) } answers {
                val manga = firstArg<SManga>()
                SMangaUpdate(metadata.createMangaInfo(manga), emptyList<SChapter>())
            }
        }

        val capturedUpdate = slot<MangaRemoteUpdate>()
        val mangaRepository = mockk<MangaRepository> {
            coEvery { updateRemote(capture(capturedUpdate)) } returns true
            coEvery { getMangaById(any()) } returns localManga
        }
        val updateMangaFromRemote = UpdateMangaFromRemote(
            sourceManager = mockk(),
            chapterRepository = mockk<ChapterRepository> {
                coEvery { getChapterByMangaId(any(), any()) } returns emptyList()
            },
            mangaRepository = mangaRepository,
            syncChaptersWithSource = mockk(relaxed = true),
            applyPriorityTrackerMetadata = mockk(relaxed = true),
            coverCache = mockk<CoverCache>(relaxed = true),
            libraryPreferences = mockk<LibraryPreferences>(relaxed = true),
            downloadManager = mockk<DownloadManager>(relaxed = true),
        )

        updateMangaFromRemote(
            source = source,
            manga = localManga,
            updateDetails = true,
            updateChapters = false,
        ).isSuccess shouldBe true

        val update = capturedUpdate.captured
        update.id shouldBe 1L
        update.title shouldBe "Hitomi title"
        update.artist shouldBe "Alice, Bob"
        update.description shouldBe ""
        update.genre shouldBe listOf("Action", "Drama")
        update.status shouldBe MangaStatus.Completed
        update.updateStrategy shouldBe UpdateStrategy.ONLY_FETCH_ONCE

        update.altTitles shouldBe listOf("Alt title")
        update.banner shouldBe "https://incoming/banner.jpg"
        update.author shouldBe "Incoming author"
        update.thumbnailUrl shouldBe "https://incoming/cover.jpg"
        update.language shouldBe "ja"
        update.originalLanguage shouldBe "ja"
        update.contentRating shouldBe ContentRating.Mature
        update.rating shouldBe MangaRating(score = 87, votes = 42)
        update.preferredReadingMode shouldBe PreferredReadingMode.LongStrip
        update.externalLinks shouldBe listOf(
            ExternalLink(label = "Official", url = "https://official.example", language = "en"),
        )
        update.extraInfo shouldBe listOf(ExtraInfo(label = "Pages", value = "20"))
        update.trackers shouldBe mapOf(MangaTracker.AniList to "anilist-1")
        update.stats shouldBe MangaStats(views = 100, likes = 20, followers = 5)
        update.memo shouldBe sourceMemo
    }
}
