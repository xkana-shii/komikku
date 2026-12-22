package komikun.hitomi

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.sync.PendingChapterDeletion
import eu.kanade.tachiyomi.data.sync.PendingMangaDeletion
import eu.kanade.tachiyomi.data.sync.chapterTombstoneKey
import eu.kanade.tachiyomi.data.sync.mangaTombstoneKey
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.backup.model.RestoredManga
import tachiyomi.domain.backup.repository.RestoreRepository
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager

class HitomiMangaRestorerCoalescingTest {

    @Test
    fun `manga restorer coalesces duplicate hitomi entries before forwarding`() = runTest {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val legacy = "/doujinshi/slug-123.html"
        val restoreRepository = mockk<RestoreRepository>(relaxed = true)
        val getCategories = mockk<GetCategories>()
        coEvery { getCategories.await() } returns emptyList()
        val fetchInterval = mockk<FetchInterval>(relaxed = true)
        val sourceManager = mockk<SourceManager>()
        coEvery { sourceManager.getOrStub(any()) } returns StubSource(1L, "en", "Source")
        val restorer = MangaRestorer(
            restoreRepository = restoreRepository,
            getCategories = getCategories,
            fetchInterval = fetchInterval,
            sourceManager = sourceManager,
            syncPreferences = SyncPreferences(InMemoryPreferenceStore()),
        )
        restorer.isSync = true

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        val complete = BackupManga(
            source = delegated,
            url = canonical,
            title = "Complete",
            favorite = true,
            favoriteModifiedAt = 200,
            dateAdded = 500,
            version = 5,
            lastModifiedAt = 100,
            chapters = listOf(
                BackupChapter(
                    url = "/c1",
                    name = "/c1",
                    read = true,
                    bookmark = true,
                    lastPageRead = 10,
                    version = 3,
                    lastModifiedAt = 30,
                ),
            ),
            history = listOf(BackupHistory(url = "/c1", lastRead = 1_000, readDuration = 60)),
        )
        val staleEmpty = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacy,
            title = "Stale",
            favorite = false,
            favoriteModifiedAt = 50,
            dateAdded = 0,
            version = 2,
            lastModifiedAt = 20,
            chapters = emptyList(),
            history = emptyList(),
        )

        restorer.restore(
            backupMangas = listOf(complete, staleEmpty),
            backupCategories = emptyList(),
        )

        val restored = entriesSlot.captured
        assertEquals(1, restored.size)
        val entry = restored.single()
        assertEquals(delegated, entry.manga.source)
        assertEquals(canonical, entry.manga.url)
        assertTrue(entry.manga.favorite)
        assertEquals(listOf("/c1"), entry.chapters.map { it.url })
        assertTrue(entry.chapters.single().read)
        assertTrue(entry.chapters.single().bookmark)
        assertEquals(10, entry.chapters.single().lastPageRead)
        assertEquals(1_000L, entry.history.single().readAt?.toEpochMilliseconds())
        assertEquals(60L, entry.history.single().readDuration)
    }

    @Test
    fun `manga restorer preserves a winning history tombstone over a stale duplicate live read`() = runTest {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val legacy = "/doujinshi/slug-123.html"
        val restoreRepository = mockk<RestoreRepository>(relaxed = true)
        val getCategories = mockk<GetCategories>()
        coEvery { getCategories.await() } returns emptyList()
        val fetchInterval = mockk<FetchInterval>(relaxed = true)
        val sourceManager = mockk<SourceManager>()
        coEvery { sourceManager.getOrStub(any()) } returns StubSource(1L, "en", "Source")
        val restorer = MangaRestorer(
            restoreRepository = restoreRepository,
            getCategories = getCategories,
            fetchInterval = fetchInterval,
            sourceManager = sourceManager,
            syncPreferences = SyncPreferences(InMemoryPreferenceStore()),
        )
        restorer.isSync = true

        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        val winner = BackupManga(
            source = delegated,
            url = canonical,
            title = "Winner tombstone",
            favorite = true,
            version = 5,
            lastModifiedAt = 100,
            history = listOf(BackupHistory(url = "/h1", lastRead = 0, readDuration = 5)),
        )
        val stale = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacy,
            title = "Stale live",
            favorite = false,
            version = 2,
            lastModifiedAt = 20,
            history = listOf(BackupHistory(url = "/h1", lastRead = 1_000, readDuration = 60)),
        )

        restorer.restore(
            backupMangas = listOf(stale, winner),
            backupCategories = emptyList(),
        )

        val restored = entriesSlot.captured.single()
        assertEquals(delegated, restored.manga.source)
        assertEquals(canonical, restored.manga.url)
        val history = restored.history.single()
        assertEquals("/h1", history.chapterUrl)
        // The winning entry removed this history entry; the stale live read must not resurrect it.
        assertNull(history.readAt)
        assertEquals(5L, history.readDuration)
    }

    @Test
    fun `restore cancels queued raw and canonical Hitomi chapter tombstones for restored chapters`() = runTest {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val legacy = "/doujinshi/slug-123.html"
        val legacyChapter = "${HitomiIdentity.OLD_SOURCE_ID}|$legacy\u001f/ch1"
        val canonicalChapter = "$delegated|$canonical\u001f/ch1"
        val unrelated = "1|/other\u001f/ch1"
        val legacyManga = "${HitomiIdentity.OLD_SOURCE_ID}|$legacy"
        val canonicalManga = "$delegated|$canonical"
        val unrelatedManga = "1|/other"
        val prefs = SyncPreferences(InMemoryPreferenceStore())
        // The tombstone is newer than the restored row (which carries no time): an explicit restore
        // must still cancel it, unlike the live-row sweep which only cancels older tombstones.
        prefs.pendingDeletedChapterKeys.set(
            setOf("@500|$legacyChapter", "@500|$canonicalChapter", "@500|$unrelated"),
        )
        prefs.pendingDeletedMangaKeys.set(
            setOf("@500|$legacyManga", "@500|$canonicalManga", "@500|$unrelatedManga"),
        )
        val restoreRepository = mockk<RestoreRepository>(relaxed = true)
        val getCategories = mockk<GetCategories>()
        coEvery { getCategories.await() } returns emptyList()
        val fetchInterval = mockk<FetchInterval>(relaxed = true)
        val sourceManager = mockk<SourceManager>()
        coEvery { sourceManager.getOrStub(any()) } returns StubSource(1L, "en", "Source")
        val restorer = MangaRestorer(
            restoreRepository = restoreRepository,
            getCategories = getCategories,
            fetchInterval = fetchInterval,
            sourceManager = sourceManager,
            syncPreferences = prefs,
        )
        restorer.isSync = true
        coEvery {
            restoreRepository.restoreManga(
                any(),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(
                BackupManga(
                    source = delegated,
                    url = canonical,
                    title = "Restored",
                    chapters = listOf(BackupChapter(url = "/ch1", name = "/ch1")),
                ),
            ),
            backupCategories = emptyList(),
        )

        // Both aliases of the restored chapter's and manga's queued tombstone are gone; unrelated
        // entries stay queued.
        assertEquals(setOf("@500|$unrelated"), prefs.pendingDeletedChapterKeys.get())
        assertEquals(setOf("@500|$unrelatedManga"), prefs.pendingDeletedMangaKeys.get())
    }

    @Test
    fun `restore asks SyncPreferences to decide pending cancellation under its lock`() = runTest {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val prefs = mockk<SyncPreferences>(relaxed = true)
        val restoreRepository = mockk<RestoreRepository>(relaxed = true)
        val getCategories = mockk<GetCategories>()
        coEvery { getCategories.await() } returns emptyList()
        val fetchInterval = mockk<FetchInterval>(relaxed = true)
        val sourceManager = mockk<SourceManager>()
        coEvery { sourceManager.getOrStub(any()) } returns StubSource(1L, "en", "Source")
        val restorer = MangaRestorer(
            restoreRepository = restoreRepository,
            getCategories = getCategories,
            fetchInterval = fetchInterval,
            sourceManager = sourceManager,
            syncPreferences = prefs,
        )
        restorer.isSync = true
        coEvery {
            restoreRepository.restoreManga(
                any(),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(
                BackupManga(
                    source = delegated,
                    url = canonical,
                    title = "Restored",
                    chapters = listOf(BackupChapter(url = "/ch1", name = "/ch1")),
                ),
            ),
            backupCategories = emptyList(),
        )

        // The queue read and emptiness check happen inside the new atomic SyncPreferences APIs;
        // the restorer never pre-reads the pending queues outside the tombstone lock.
        verify(exactly = 1) { prefs.cancelRestoredMangaTombstones(any()) }
        verify(exactly = 1) { prefs.cancelRestoredChapterTombstones(any()) }
        verify(exactly = 0) { prefs.pendingMangaDeletions() }
        verify(exactly = 0) { prefs.pendingChapterDeletions() }
        verify(exactly = 0) { prefs.cancelDeletedManga(any()) }
        verify(exactly = 0) { prefs.cancelDeletedChapters(any()) }
    }

    @Test
    fun `restore only builds cancellation keys matching pending identities`() = runTest {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val legacy = "/doujinshi/slug-123.html"
        val matchingManga = PendingMangaDeletion(mangaTombstoneKey(HitomiIdentity.OLD_SOURCE_ID, legacy), 500)
        val unrelatedManga = PendingMangaDeletion("1|/other", 500)
        val matchingChapter = PendingChapterDeletion(
            chapterTombstoneKey(HitomiIdentity.OLD_SOURCE_ID, legacy, "/ch1"),
            500,
        )
        val unrelatedChapter = PendingChapterDeletion("1|/other\u001f/ch1", 500)
        val prefs = mockk<SyncPreferences>(relaxed = true)
        val mangaKeysFor = slot<(List<PendingMangaDeletion>) -> Collection<String>>()
        var builtMangaKeys: Collection<String> = emptyList()
        every { prefs.cancelRestoredMangaTombstones(capture(mangaKeysFor)) } answers {
            builtMangaKeys = mangaKeysFor.captured(listOf(matchingManga, unrelatedManga))
        }
        val chapterKeysFor = slot<(List<PendingChapterDeletion>) -> Collection<String>>()
        var builtChapterKeys: Collection<String> = emptyList()
        every { prefs.cancelRestoredChapterTombstones(capture(chapterKeysFor)) } answers {
            builtChapterKeys = chapterKeysFor.captured(listOf(matchingChapter, unrelatedChapter))
        }
        val restoreRepository = mockk<RestoreRepository>(relaxed = true)
        val getCategories = mockk<GetCategories>()
        coEvery { getCategories.await() } returns emptyList()
        val fetchInterval = mockk<FetchInterval>(relaxed = true)
        val sourceManager = mockk<SourceManager>()
        coEvery { sourceManager.getOrStub(any()) } returns StubSource(1L, "en", "Source")
        val restorer = MangaRestorer(
            restoreRepository = restoreRepository,
            getCategories = getCategories,
            fetchInterval = fetchInterval,
            sourceManager = sourceManager,
            syncPreferences = prefs,
        )
        restorer.isSync = true
        coEvery {
            restoreRepository.restoreManga(
                any(),
                isSync = true,
                restoreCategories = true,
                update = any(),
            )
        } returns Unit

        restorer.restore(
            backupMangas = listOf(
                BackupManga(
                    source = delegated,
                    url = canonical,
                    title = "Restored",
                    chapters = listOf(
                        BackupChapter(url = "/ch1", name = "/ch1"),
                        BackupChapter(url = "/ch2", name = "/ch2"),
                    ),
                ),
            ),
            backupCategories = emptyList(),
        )

        assertEquals(setOf(mangaTombstoneKey(delegated, canonical)), builtMangaKeys.toSet())
        assertEquals(
            setOf(chapterTombstoneKey(delegated, canonical, "/ch1")),
            builtChapterKeys.toSet(),
        )
    }

    @Test
    fun `manga restorer keeps complete chapter list coalescing only when the pruning snapshot is set`() = runTest {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val legacy = "/doujinshi/slug-123.html"
        val restoreRepository = mockk<RestoreRepository>(relaxed = true)
        val getCategories = mockk<GetCategories>()
        coEvery { getCategories.await() } returns emptyList()
        val fetchInterval = mockk<FetchInterval>(relaxed = true)
        val sourceManager = mockk<SourceManager>()
        coEvery { sourceManager.getOrStub(any()) } returns StubSource(1L, "en", "Source")
        val restorer = MangaRestorer(
            restoreRepository = restoreRepository,
            getCategories = getCategories,
            fetchInterval = fetchInterval,
            sourceManager = sourceManager,
            syncPreferences = SyncPreferences(InMemoryPreferenceStore()),
        )
        restorer.isSync = true
        val entriesSlot = slot<List<RestoredManga>>()
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                removeMissingChaptersBefore = 1_000L,
                update = any(),
            )
        } returns Unit
        coEvery {
            restoreRepository.restoreManga(
                capture(entriesSlot),
                isSync = true,
                restoreCategories = true,
                removeMissingChaptersBefore = null,
                update = any(),
            )
        } returns Unit
        val complete = BackupManga(
            source = delegated,
            url = canonical,
            title = "Live",
            favorite = true,
            version = 5,
            lastModifiedAt = 100,
            chapters = listOf(BackupChapter(url = "/c1", name = "/c1", version = 5, lastModifiedAt = 50)),
        )
        val stale = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacy,
            title = "Stale",
            favorite = false,
            version = 2,
            lastModifiedAt = 20,
            chapters = listOf(
                BackupChapter(url = "/c1", name = "/c1", version = 1, lastModifiedAt = 10),
                BackupChapter(url = "/c2", name = "/c2", version = 1, lastModifiedAt = 10),
            ),
        )

        // With a complete sync chapter list, the stale duplicate's /c2 is tombstoned and dropped.
        restorer.removeMissingChaptersBefore = 1_000L
        restorer.restore(backupMangas = listOf(complete, stale), backupCategories = emptyList())
        assertEquals(listOf("/c1"), entriesSlot.captured.single().chapters.map { it.url })

        // Without it (a manual backup) both entries' disjoint chapters are kept.
        restorer.removeMissingChaptersBefore = null
        restorer.restore(backupMangas = listOf(complete, stale), backupCategories = emptyList())
        assertEquals(listOf("/c1", "/c2"), entriesSlot.captured.single().chapters.map { it.url })
    }
}
