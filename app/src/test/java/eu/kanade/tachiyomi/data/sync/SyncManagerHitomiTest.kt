package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import komikun.hitomi.HitomiIdentity
import komikun.hitomi.coalesceHitomiBackupMangas
import komikun.sync.LiveChapterTombstoneRow
import komikun.sync.LiveMangaTombstoneRow
import komikun.sync.TombstoneIdentity
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import logcat.InternalLogcatApi
import logcat.LogPriority
import logcat.LogcatLogger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.sync.repository.SyncRepository
import kotlin.time.Instant

/**
 * Hitomi URL normalization used by the sync favorite/non-favorite lookup: a legacy remote URL or
 * the old in-app source id must match the canonical local row, while two Hitomi language sources
 * and every non-Hitomi source stay distinct.
 */
class SyncManagerHitomiTest {

    private fun local(source: Long, url: String) = Manga.create().copy(source = source, url = url)

    private fun remote(source: Long, url: String) = BackupManga(source = source, url = url, title = "M")

    @Test
    fun `a canonical local favorite matches a legacy remote url and the remote converges`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val index = localMangaIndexByNormalizedKey(listOf(local(delegated, canonical)))
        val remote = remote(delegated, "/doujinshi/slug-123.html")

        val key = normalizedRemoteMangaKey(remote)

        assertEquals(local(delegated, canonical), index[key])
        assertEquals(delegated, remote.source)
        assertEquals(canonical, remote.url)
    }

    @Test
    fun `a legacy local row matches a canonical remote url`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val index = localMangaIndexByNormalizedKey(
            listOf(local(delegated, "/manga/legacy-slug-123.html")),
        )
        val remote = remote(delegated, canonical)

        val key = normalizedRemoteMangaKey(remote)

        assertNotNull(index[key])
        assertEquals("/manga/legacy-slug-123.html", index.getValue(key).url)
        assertEquals(canonical, remote.url)
    }

    @Test
    fun `nonfavorite lookup uses the same normalized identity and converges`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val index = localMangaIndexByNormalizedKey(
            listOf(local(delegated, "/imageset/legacy-slug-123.html")),
        )
        val remote = remote(delegated, canonical)

        val key = normalizedRemoteMangaKey(remote)

        assertNotNull(index[key])
        assertEquals(canonical, remote.url)
    }

    @Test
    fun `the old hitomi source id maps to the first delegated source when matching`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val index = localMangaIndexByNormalizedKey(listOf(local(delegated, canonical)))
        val remote = remote(HitomiIdentity.OLD_SOURCE_ID, "/doujinshi/slug-123.html")

        val key = normalizedRemoteMangaKey(remote)

        assertNotNull(index[key])
        assertEquals(delegated, remote.source)
        assertEquals(canonical, remote.url)
    }

    @Test
    fun `two hitomi language sources never match each other`() {
        val all = HitomiIdentity.SOURCE_IDS.first()
        val english = HitomiIdentity.SOURCE_IDS[1]
        val canonical = "https://hitomi.la/galleries/123.html"
        val index = localMangaIndexByNormalizedKey(listOf(local(all, canonical)))
        val remote = remote(english, "/doujinshi/slug-123.html")

        val key = normalizedRemoteMangaKey(remote)

        assertNull(index[key])
        // The remote still converges its own URL while keeping its language source.
        assertEquals(english, remote.source)
        assertEquals(canonical, remote.url)
    }

    @Test
    fun `non-hitomi identities stay exact`() {
        val index = localMangaIndexByNormalizedKey(listOf(local(42L, "/doujinshi/slug-123.html")))
        val remote = remote(42L, "/doujinshi/slug-123.html")

        val key = normalizedRemoteMangaKey(remote)

        assertNotNull(index[key])
        assertEquals(42L, remote.source)
        assertEquals("/doujinshi/slug-123.html", remote.url)

        val canonicalLooking = remote(42L, "https://hitomi.la/galleries/123.html")
        val canonicalKey = normalizedRemoteMangaKey(canonicalLooking)
        assertNull(index[canonicalKey])
        assertEquals("https://hitomi.la/galleries/123.html", canonicalLooking.url)
    }

    // KUN -->
    @Test
    fun `coalescing duplicate hitomi favorites yields a single canonical favorite`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val legacyFavorite = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = "/doujinshi/slug-123.html",
            title = "Manga",
            favorite = true,
            favoriteModifiedAt = 100L,
            version = 2,
            lastModifiedAt = 20,
        )
        val canonicalFavorite = BackupManga(
            source = delegated,
            url = canonical,
            title = "Manga",
            favorite = true,
            favoriteModifiedAt = 200L,
            version = 5,
            lastModifiedAt = 100,
        )

        val coalesced = coalesceHitomiBackupMangas(listOf(legacyFavorite, canonicalFavorite))

        assertEquals(1, coalesced.size)
        val merged = coalesced.single()
        assertTrue(merged.favorite)
        assertEquals(delegated, merged.source)
        assertEquals(canonical, merged.url)
        assertEquals(5L, merged.version)
        assertEquals(200L, merged.favoriteModifiedAt)
    }

    @Test
    fun `a legacy hitomi alias nonfavorite cannot unfavorite a canonical local favorite`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"

        assertFalse(
            nonFavoriteUnfavoriteAllowed(
                remoteSource = HitomiIdentity.OLD_SOURCE_ID,
                remoteUrl = "/doujinshi/slug-123.html",
                localSource = delegated,
                localUrl = canonical,
                localFavorite = true,
            ),
        )
        assertFalse(
            nonFavoriteUnfavoriteAllowed(
                remoteSource = delegated,
                remoteUrl = "/manga/legacy-slug-123.html",
                localSource = delegated,
                localUrl = canonical,
                localFavorite = true,
            ),
        )
    }

    @Test
    fun `a canonical hitomi nonfavorite may unfavorite a canonical local favorite`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"

        assertTrue(
            nonFavoriteUnfavoriteAllowed(
                remoteSource = delegated,
                remoteUrl = canonical,
                localSource = delegated,
                localUrl = canonical,
                localFavorite = true,
            ),
        )
        // A legacy local row is not a live canonical favorite, so its exact alias may unfavorite it.
        assertTrue(
            nonFavoriteUnfavoriteAllowed(
                remoteSource = HitomiIdentity.OLD_SOURCE_ID,
                remoteUrl = "/doujinshi/slug-123.html",
                localSource = HitomiIdentity.OLD_SOURCE_ID,
                localUrl = "/doujinshi/slug-123.html",
                localFavorite = true,
            ),
        )
    }

    @Test
    fun `non-hitomi unfavorite keeps its exact behavior`() {
        assertTrue(
            nonFavoriteUnfavoriteAllowed(
                remoteSource = 42L,
                remoteUrl = "/manga/1",
                localSource = 42L,
                localUrl = "/manga/1",
                localFavorite = true,
            ),
        )
        // A non-Hitomi source name that looks like a Hitomi URL is still not Hitomi.
        assertTrue(
            nonFavoriteUnfavoriteAllowed(
                remoteSource = 42L,
                remoteUrl = "/doujinshi/slug-123.html",
                localSource = 42L,
                localUrl = "/doujinshi/slug-123.html",
                localFavorite = true,
            ),
        )
    }

    // KUN <--
    @Test
    fun `updateNonFavorites does not unfavorite a canonical local favorite from a legacy alias`() = runBlocking {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val localFavorite = Manga.create().copy(
            id = 1L,
            source = delegated,
            url = canonical,
            favorite = true,
            dateAdded = Instant.fromEpochMilliseconds(1_000),
            favoriteModifiedAt = 100L,
            version = 2L,
        )
        val syncRepository = mockk<SyncRepository>()
        coEvery { syncRepository.getAllManga() } returns listOf(localFavorite)
        val mangaRestorer = mockk<MangaRestorer>(relaxed = true)
        val manager = syncManager(syncRepository, mangaRestorer)

        // The raw remote entry still carries the legacy alias, so its non-favorite cannot clear the
        // live canonical favorite even though the coalesced entry is canonical.
        val rawLegacy = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = "/doujinshi/slug-123.html",
            favorite = false,
            favoriteModifiedAt = 999L,
            version = 10L,
            lastModifiedAt = 200L,
        )
        val coalesced = BackupManga(
            source = delegated,
            url = canonical,
            favorite = false,
            favoriteModifiedAt = 999L,
            version = 10L,
            lastModifiedAt = 200L,
        )
        manager.updateNonFavorites(listOf(coalesced), listOf(rawLegacy))

        coVerify(exactly = 0) { mangaRestorer.updateManga(any()) }

        // A canonical raw entry is authoritative and does unfavorite a canonical favorite.
        val rawCanonical = BackupManga(
            source = delegated,
            url = canonical,
            favorite = false,
            favoriteModifiedAt = 999L,
            version = 10L,
            lastModifiedAt = 200L,
        )
        val coalescedCanonical = BackupManga(
            source = delegated,
            url = canonical,
            favorite = false,
            favoriteModifiedAt = 999L,
            version = 10L,
            lastModifiedAt = 200L,
        )
        manager.updateNonFavorites(listOf(coalescedCanonical), listOf(rawCanonical))

        coVerify(exactly = 1) {
            mangaRestorer.updateManga(match { it.id == 1L && !it.favorite })
        }
    }

    @Test
    fun `syncData cancels stale live tombstones before the sync and keeps fresh deletion tombstones`() =
        runBlocking {
            val delegated = HitomiIdentity.SOURCE_IDS.first()
            val canonical = "https://hitomi.la/galleries/123.html"
            val zeroCanonical = "https://hitomi.la/galleries/999.html"
            val staleChapterKey = chapterTombstoneKey(delegated, canonical, "/stale")
            val freshChapterKey = chapterTombstoneKey(delegated, canonical, "/fresh")
            val untimedChapterKey = chapterTombstoneKey(delegated, zeroCanonical, "/zero")
            val untimedMangaKey = mangaTombstoneKey(delegated, zeroCanonical)
            val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
                pendingDeletedMangaKeys.set(
                    setOf(
                        // Live row is at 800: 700 is stale and cancelled, 800 is a deletion queued
                        // after a pre-deletion snapshot and must survive. The untimed tombstone only
                        // sees a live row at time 0, which can never prove it newer.
                        "@700|$delegated|$canonical",
                        "@800|$delegated|$canonical",
                        untimedMangaKey,
                        "garbage",
                    ),
                )
                pendingDeletedChapterKeys.set(
                    setOf(
                        "@500|$staleChapterKey",
                        "@800|$freshChapterKey",
                        untimedChapterKey,
                        "future-format-entry",
                    ),
                )
            }
            val syncRepository = mockk<SyncRepository>(relaxed = true)
            coEvery { syncRepository.getMangaTombstoneCandidates(any()) } returns listOf(
                LiveMangaTombstoneRow(
                    id = 1L,
                    sourceId = delegated,
                    url = canonical,
                    lastModifiedAt = 800L,
                ),
                LiveMangaTombstoneRow(
                    id = 2L,
                    sourceId = delegated,
                    url = zeroCanonical,
                    lastModifiedAt = 0L,
                ),
            )
            coEvery { syncRepository.getMangasToSync(any()) } returns emptyList()
            val chapterRepository = mockk<ChapterRepository>(relaxed = true)
            coEvery { chapterRepository.getChapterTombstoneCandidates(any(), any()) } returns listOf(
                LiveChapterTombstoneRow(mangaId = 1L, url = "/stale", lastModifiedAt = 800L),
                LiveChapterTombstoneRow(mangaId = 1L, url = "/fresh", lastModifiedAt = 800L),
                LiveChapterTombstoneRow(mangaId = 2L, url = "/zero", lastModifiedAt = 0L),
            )
            val backupCreator = mockk<BackupCreator>(relaxed = true)
            every { backupCreator.backupMangas(any(), any()) } returns emptyFlow()
            coEvery { backupCreator.backupCategories(any()) } returns emptyList()
            coEvery { backupCreator.backupFeeds(any()) } returns emptyList()
            coEvery { backupCreator.backupSourceCategories(any()) } returns emptyList()
            val factory = mockk<BackupCreator.Factory>()
            every { factory.create(any()) } returns backupCreator
            val getCategories = mockk<GetCategories>()
            coEvery { getCategories.await() } returns emptyList()
            val manager = SyncManager(
                context = mockk(relaxed = true),
                syncRepository = syncRepository,
                chapterRepository = chapterRepository,
                historyRepository = mockk(relaxed = true),
                categoryRepository = mockk(relaxed = true),
                mangaRepository = mockk(relaxed = true),
                syncPreferences = prefs,
                getCategories = getCategories,
                pruneCategoryReferences = mockk(relaxed = true),
                downloadManager = mockk(relaxed = true),
                sourceManager = mockk(relaxed = true),
                savedSearchRepository = mockk(relaxed = true),
                sourceCategoryRepository = mockk(relaxed = true),
                backupCreatorFactory = factory,
                notifier = mockk(relaxed = true),
                restorer = mockk<MangaRestorer>(relaxed = true),
                pendingTombstones = mockk(relaxed = true),
                chapterActions = mockk(relaxed = true),
            )

            // No sync service is configured, so the run returns failed right after the sweep: the
            // tombstone queues are the only observable effect, and deleting the sweep calls leaves
            // them untouched.
            manager.syncData()

            assertEquals(
                setOf("@800|$delegated|$canonical", untimedMangaKey, "garbage"),
                prefs.pendingDeletedMangaKeys.get(),
            )
            assertEquals(
                setOf("@800|$freshChapterKey", untimedChapterKey, "future-format-entry"),
                prefs.pendingDeletedChapterKeys.get(),
            )
            // Only the pending-driven candidate lookup ran; the full library scans never did.
            coVerify(exactly = 0) { syncRepository.getAllManga() }
            coVerify(exactly = 0) { chapterRepository.getChaptersByMangaIds(any()) }
        }

    @Test
    fun `syncData skips every live tombstone query when pending queues are empty`() = runBlocking {
        val syncRepository = mockk<SyncRepository>(relaxed = true)
        coEvery { syncRepository.getMangasToSync(any()) } returns emptyList()
        val chapterRepository = mockk<ChapterRepository>(relaxed = true)
        val backupCreator = mockk<BackupCreator>(relaxed = true)
        every { backupCreator.backupMangas(any(), any()) } returns emptyFlow()
        coEvery { backupCreator.backupCategories(any()) } returns emptyList()
        coEvery { backupCreator.backupFeeds(any()) } returns emptyList()
        coEvery { backupCreator.backupSourceCategories(any()) } returns emptyList()
        val factory = mockk<BackupCreator.Factory>()
        every { factory.create(any()) } returns backupCreator
        val getCategories = mockk<GetCategories>()
        coEvery { getCategories.await() } returns emptyList()
        val prefs = SyncPreferences(InMemoryPreferenceStore())
        val manager = SyncManager(
            context = mockk(relaxed = true),
            syncRepository = syncRepository,
            chapterRepository = chapterRepository,
            historyRepository = mockk(relaxed = true),
            categoryRepository = mockk(relaxed = true),
            mangaRepository = mockk(relaxed = true),
            syncPreferences = prefs,
            getCategories = getCategories,
            pruneCategoryReferences = mockk(relaxed = true),
            downloadManager = mockk(relaxed = true),
            sourceManager = mockk(relaxed = true),
            savedSearchRepository = mockk(relaxed = true),
            sourceCategoryRepository = mockk(relaxed = true),
            backupCreatorFactory = factory,
            notifier = mockk(relaxed = true),
            restorer = mockk<MangaRestorer>(relaxed = true),
            pendingTombstones = mockk(relaxed = true),
            chapterActions = mockk(relaxed = true),
        )

        manager.syncData()

        coVerify(exactly = 0) { syncRepository.getAllManga() }
        coVerify(exactly = 0) { syncRepository.getMangaTombstoneCandidates(any()) }
        coVerify(exactly = 0) { chapterRepository.getChaptersByMangaIds(any()) }
        coVerify(exactly = 0) { chapterRepository.getChapterTombstoneCandidates(any(), any()) }
    }

    @Test
    fun `the tombstone sweep queries only identities derived from the pending keys`() = runBlocking {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val other = "https://hitomi.la/galleries/999.html"
        val pendingManga = "@500|${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html"
        val pendingChapter = "@500|${HitomiIdentity.OLD_SOURCE_ID}|/doujinshi/slug-123.html\u001f/ch1"
        val unrelatedManga = "@500|1|/other"
        val unrelatedChapter = "@500|1|/other\u001f/ch9"
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            pendingDeletedMangaKeys.set(setOf(pendingManga, unrelatedManga))
            pendingDeletedChapterKeys.set(setOf(pendingChapter, unrelatedChapter))
        }
        val syncRepository = mockk<SyncRepository>(relaxed = true)
        coEvery { syncRepository.getMangasToSync(any()) } returns emptyList()
        val observedMangaLookups = mutableListOf<Collection<TombstoneIdentity>>()
        coEvery { syncRepository.getMangaTombstoneCandidates(any()) } answers {
            val requested = firstArg<Collection<TombstoneIdentity>>()
            observedMangaLookups += requested
            // Return a matching row plus an unrelated row the sweep must ignore.
            requested.flatMap { identity ->
                val normalized = HitomiIdentity.normalizeIdentity(identity.sourceId, identity.url)
                if (normalized == (delegated to canonical)) {
                    listOf(
                        LiveMangaTombstoneRow(1L, delegated, canonical, 800L),
                        LiveMangaTombstoneRow(2L, delegated, other, 800L),
                    )
                } else {
                    emptyList()
                }
            }.distinctBy { it.id }
        }
        val chapterRepository = mockk<ChapterRepository>(relaxed = true)
        coEvery { chapterRepository.getChapterTombstoneCandidates(any(), any()) } answers {
            val urls = secondArg<Collection<String>>()
            if ("/ch1" in urls) {
                listOf(
                    LiveChapterTombstoneRow(1L, "/ch1", 800L),
                    LiveChapterTombstoneRow(2L, "/ch1", 800L),
                )
            } else {
                emptyList()
            }
        }
        val backupCreator = mockk<BackupCreator>(relaxed = true)
        every { backupCreator.backupMangas(any(), any()) } returns emptyFlow()
        coEvery { backupCreator.backupCategories(any()) } returns emptyList()
        coEvery { backupCreator.backupFeeds(any()) } returns emptyList()
        coEvery { backupCreator.backupSourceCategories(any()) } returns emptyList()
        val factory = mockk<BackupCreator.Factory>()
        every { factory.create(any()) } returns backupCreator
        val getCategories = mockk<GetCategories>()
        coEvery { getCategories.await() } returns emptyList()
        val manager = SyncManager(
            context = mockk(relaxed = true),
            syncRepository = syncRepository,
            chapterRepository = chapterRepository,
            historyRepository = mockk(relaxed = true),
            categoryRepository = mockk(relaxed = true),
            mangaRepository = mockk(relaxed = true),
            syncPreferences = prefs,
            getCategories = getCategories,
            pruneCategoryReferences = mockk(relaxed = true),
            downloadManager = mockk(relaxed = true),
            sourceManager = mockk(relaxed = true),
            savedSearchRepository = mockk(relaxed = true),
            sourceCategoryRepository = mockk(relaxed = true),
            backupCreatorFactory = factory,
            notifier = mockk(relaxed = true),
            restorer = mockk<MangaRestorer>(relaxed = true),
            pendingTombstones = mockk(relaxed = true),
            chapterActions = mockk(relaxed = true),
        )

        manager.syncData()

        // One combined manga lookup serves both queues and only asks for identities derived from
        // the pending keys; the chapter sweep resolved the manga identity from its pending key too.
        assertEquals(1, observedMangaLookups.size)
        val allowedIdentities = setOf(delegated to canonical, 1L to "/other")
        assertTrue(
            observedMangaLookups.all { requested ->
                requested.isNotEmpty() && requested.all { identity ->
                    HitomiIdentity.normalizeIdentity(identity.sourceId, identity.url) in allowedIdentities
                }
            },
        )
        coVerify {
            chapterRepository.getChapterTombstoneCandidates(
                match { ids -> ids.toSet() == setOf(1L) },
                match { urls -> urls.toSet() == setOf("/ch1", "/ch9") },
            )
        }
        coVerify(exactly = 0) { syncRepository.getAllManga() }
        coVerify(exactly = 0) { chapterRepository.getChaptersByMangaIds(any()) }
        // The unrelated live manga/chapter supplied by the mocks never matched the pending
        // normalized identity, so the matching queued tombstones were cancelled while the
        // unrelated queued entries stay untouched.
        assertEquals(setOf(unrelatedManga), prefs.pendingDeletedMangaKeys.get())
        assertEquals(setOf(unrelatedChapter), prefs.pendingDeletedChapterKeys.get())
    }

    @Test
    fun `syncData runs the live sweep after the upload snapshot and forget processing`() = runBlocking {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val legacy = "/doujinshi/slug-123.html"
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            pendingDeletedMangaKeys.set(
                setOf("@500|${HitomiIdentity.OLD_SOURCE_ID}|$legacy"),
            )
        }
        val events = mutableListOf<String>()
        val syncRepository = mockk<SyncRepository>(relaxed = true)
        coEvery { syncRepository.getMangasToSync(any()) } returns emptyList()
        coEvery {
            syncRepository.getMangaTombstoneCandidates(any())
        } answers {
            events += "sweep"
            listOf(LiveMangaTombstoneRow(1L, delegated, canonical, 800L))
        }
        val chapterRepository = mockk<ChapterRepository>(relaxed = true)
        val backupCreator = mockk<BackupCreator>(relaxed = true)
        every { backupCreator.backupMangas(any(), any()) } returns flow { events += "backupMangas" }
        coEvery { backupCreator.backupCategories(any()) } answers {
            events += "backupCategories"
            emptyList()
        }
        coEvery { backupCreator.backupFeeds(any()) } answers {
            events += "backupFeeds"
            emptyList()
        }
        coEvery { backupCreator.backupSourceCategories(any()) } answers {
            events += "backupSourceCategories"
            emptyList()
        }
        val factory = mockk<BackupCreator.Factory>()
        every { factory.create(any()) } returns backupCreator
        val getCategories = mockk<GetCategories>()
        coEvery { getCategories.await() } answers {
            events += "getCategories"
            emptyList()
        }
        val manager = SyncManager(
            context = mockk(relaxed = true),
            syncRepository = syncRepository,
            chapterRepository = chapterRepository,
            historyRepository = mockk(relaxed = true),
            categoryRepository = mockk(relaxed = true),
            mangaRepository = mockk(relaxed = true),
            syncPreferences = prefs,
            getCategories = getCategories,
            pruneCategoryReferences = mockk(relaxed = true),
            downloadManager = mockk(relaxed = true),
            sourceManager = mockk(relaxed = true),
            savedSearchRepository = mockk(relaxed = true),
            sourceCategoryRepository = mockk(relaxed = true),
            backupCreatorFactory = factory,
            notifier = mockk(relaxed = true),
            restorer = mockk<MangaRestorer>(relaxed = true),
            pendingTombstones = mockk(relaxed = true),
            chapterActions = mockk(relaxed = true),
        )

        manager.syncData()

        // The sweep runs at the old pre-send point: after the upload snapshot pieces were built
        // and after live category forget-processing, before the service send.
        val sweepIndex = events.indexOf("sweep")
        assertTrue(sweepIndex > 0)
        listOf("backupMangas", "backupCategories", "backupFeeds", "backupSourceCategories", "getCategories")
            .forEach { event ->
                assertTrue(events.indexOf(event) in 0 until sweepIndex, "$event should precede the sweep")
            }
        // A stale tombstone for the live row was cancelled before sending.
        assertTrue(prefs.pendingDeletedMangaKeys.get().isEmpty())
        coVerify(exactly = 0) { syncRepository.getAllManga() }
    }

    @Test
    fun `live tombstone sweep retries when a tombstone is queued during the lookup`() = runBlocking {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val otherCanonical = "https://hitomi.la/galleries/999.html"
        val keyA = "@500|$delegated|$canonical"
        val keyB = "@500|$delegated|$otherCanonical"
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            pendingDeletedMangaKeys.set(setOf(keyA))
        }
        val rowA = LiveMangaTombstoneRow(1L, delegated, canonical, 800L)
        val rowB = LiveMangaTombstoneRow(2L, delegated, otherCanonical, 800L)
        var lookups = 0
        val syncRepository = mockk<SyncRepository>(relaxed = true)
        coEvery { syncRepository.getMangasToSync(any()) } returns emptyList()
        coEvery { syncRepository.getMangaTombstoneCandidates(any()) } answers {
            lookups++
            if (lookups == 1) {
                // A concurrent deletion queues another stale tombstone after the sweep snapshot.
                prefs.pendingDeletedMangaKeys.set(setOf(keyA, keyB))
            }
            val requested = firstArg<Collection<TombstoneIdentity>>()
                .mapTo(HashSet()) { HitomiIdentity.normalizeIdentity(it.sourceId, it.url) }
            listOf(rowA, rowB).filter {
                HitomiIdentity.normalizeIdentity(it.sourceId, it.url) in requested
            }
        }
        val manager = sweepManager(prefs, syncRepository, mockk(relaxed = true))

        manager.syncData()

        // The first apply was rejected because the queue changed; the retry saw both identities
        // and cancelled both stale tombstones.
        assertEquals(2, lookups)
        assertTrue(prefs.pendingDeletedMangaKeys.get().isEmpty())
    }

    @Test
    fun `live tombstone sweep keeps a deletion queued concurrently at the live row time`() = runBlocking {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val otherCanonical = "https://hitomi.la/galleries/999.html"
        val staleKey = "@500|$delegated|$canonical"
        val freshDeleteKey = "@500|$delegated|$otherCanonical"
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            pendingDeletedMangaKeys.set(setOf(staleKey))
        }
        val rowA = LiveMangaTombstoneRow(1L, delegated, canonical, 800L)
        // The other row was snapshotted at the same time the fresh deletion records, so the
        // fresh tombstone must stay queued.
        val rowB = LiveMangaTombstoneRow(2L, delegated, otherCanonical, 500L)
        var lookups = 0
        val syncRepository = mockk<SyncRepository>(relaxed = true)
        coEvery { syncRepository.getMangasToSync(any()) } returns emptyList()
        coEvery { syncRepository.getMangaTombstoneCandidates(any()) } answers {
            lookups++
            if (lookups == 1) prefs.pendingDeletedMangaKeys.set(setOf(staleKey, freshDeleteKey))
            val requested = firstArg<Collection<TombstoneIdentity>>()
                .mapTo(HashSet()) { HitomiIdentity.normalizeIdentity(it.sourceId, it.url) }
            listOf(rowA, rowB).filter {
                HitomiIdentity.normalizeIdentity(it.sourceId, it.url) in requested
            }
        }
        val manager = sweepManager(prefs, syncRepository, mockk(relaxed = true))

        manager.syncData()

        assertEquals(2, lookups)
        assertEquals(setOf(freshDeleteKey), prefs.pendingDeletedMangaKeys.get())
    }

    @Test
    @OptIn(InternalLogcatApi::class)
    fun `exhausted live tombstone sweep logs a warning and still cancels stale tombstones`() = runBlocking {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val otherCanonical = "https://hitomi.la/galleries/999.html"
        val staleManga = "@500|$delegated|$canonical"
        val freshManga = "@800|$delegated|$otherCanonical"
        val staleChapter = "@500|$delegated|$canonical\u001f/ch-stale"
        val freshChapter = "@800|$delegated|$canonical\u001f/ch-fresh"
        val unreadable = "future-format-entry"
        val prefs = SyncPreferences(InMemoryPreferenceStore()).apply {
            pendingDeletedMangaKeys.set(setOf(staleManga, freshManga))
            pendingDeletedChapterKeys.set(setOf(staleChapter, freshChapter, unreadable))
        }
        val liveManga = listOf(
            LiveMangaTombstoneRow(1L, delegated, canonical, 800L),
            LiveMangaTombstoneRow(2L, delegated, otherCanonical, 800L),
        )
        val liveChapters = listOf(
            LiveChapterTombstoneRow(1L, "/ch-stale", 800L),
            LiveChapterTombstoneRow(1L, "/ch-fresh", 800L),
        )
        var lookups = 0
        val syncRepository = mockk<SyncRepository>(relaxed = true)
        coEvery { syncRepository.getMangasToSync(any()) } returns emptyList()
        coEvery { syncRepository.getMangaTombstoneCandidates(any()) } answers {
            lookups++
            // A concurrent tombstone is queued on every attempt, so no snapshot ever matches and
            // the bounded retry is exhausted.
            prefs.pendingDeletedMangaKeys.set(
                prefs.pendingDeletedMangaKeys.get() + "@500|1|/noise-$lookups",
            )
            prefs.pendingDeletedChapterKeys.set(
                prefs.pendingDeletedChapterKeys.get() + "@500|1|/noise\u001f/ch-$lookups",
            )
            val requested = firstArg<Collection<TombstoneIdentity>>()
                .mapTo(HashSet()) { HitomiIdentity.normalizeIdentity(it.sourceId, it.url) }
            liveManga.filter { HitomiIdentity.normalizeIdentity(it.sourceId, it.url) in requested }
        }
        val chapterRepository = mockk<ChapterRepository>(relaxed = true)
        coEvery { chapterRepository.getChapterTombstoneCandidates(any(), any()) } returns liveChapters
        val manager = sweepManager(prefs, syncRepository, chapterRepository)
        val logger = RecordingLogcatLogger()
        val alreadyInstalled = LogcatLogger.isInstalled
        if (!alreadyInstalled) LogcatLogger.install()
        LogcatLogger.loggers += logger
        try {
            manager.syncData()
        } finally {
            LogcatLogger.loggers.remove(logger)
            if (!alreadyInstalled) LogcatLogger.uninstall()
        }

        // The bounded retry stops after its attempts instead of looping forever.
        assertEquals(3, lookups)
        assertEquals(
            setOf(freshManga, "@500|1|/noise-1", "@500|1|/noise-2", "@500|1|/noise-3"),
            prefs.pendingDeletedMangaKeys.get(),
        )
        assertEquals(
            setOf(
                freshChapter,
                unreadable,
                "@500|1|/noise\u001f/ch-1",
                "@500|1|/noise\u001f/ch-2",
                "@500|1|/noise\u001f/ch-3",
            ),
            prefs.pendingDeletedChapterKeys.get(),
        )
        assertTrue(
            logger.entries.any {
                it.priority == LogPriority.WARN && it.message.contains("Tombstone sweep exhausted")
            },
        )
    }

    @Suppress("OVERRIDE_DEPRECATION")
    private class RecordingLogcatLogger : LogcatLogger {
        data class Entry(val priority: LogPriority, val tag: String, val message: String)

        val entries = mutableListOf<Entry>()

        override fun isLoggable(priority: LogPriority): Boolean = true

        override fun isLoggable(priority: LogPriority, tag: String): Boolean = true

        override fun log(priority: LogPriority, tag: String, message: String) {
            entries += Entry(priority, tag, message)
        }
    }

    private fun sweepManager(
        prefs: SyncPreferences,
        syncRepository: SyncRepository,
        chapterRepository: ChapterRepository,
    ): SyncManager {
        val backupCreator = mockk<BackupCreator>(relaxed = true)
        every { backupCreator.backupMangas(any(), any()) } returns emptyFlow()
        coEvery { backupCreator.backupCategories(any()) } returns emptyList()
        coEvery { backupCreator.backupFeeds(any()) } returns emptyList()
        coEvery { backupCreator.backupSourceCategories(any()) } returns emptyList()
        val factory = mockk<BackupCreator.Factory>()
        every { factory.create(any()) } returns backupCreator
        val getCategories = mockk<GetCategories>()
        coEvery { getCategories.await() } returns emptyList()
        coEvery { syncRepository.getMangasToSync(any()) } returns emptyList()
        return SyncManager(
            context = mockk(relaxed = true),
            syncRepository = syncRepository,
            chapterRepository = chapterRepository,
            historyRepository = mockk(relaxed = true),
            categoryRepository = mockk(relaxed = true),
            mangaRepository = mockk(relaxed = true),
            syncPreferences = prefs,
            getCategories = getCategories,
            pruneCategoryReferences = mockk(relaxed = true),
            downloadManager = mockk(relaxed = true),
            sourceManager = mockk(relaxed = true),
            savedSearchRepository = mockk(relaxed = true),
            sourceCategoryRepository = mockk(relaxed = true),
            backupCreatorFactory = factory,
            notifier = mockk(relaxed = true),
            restorer = mockk<MangaRestorer>(relaxed = true),
            pendingTombstones = mockk(relaxed = true),
            chapterActions = mockk(relaxed = true),
        )
    }

    private fun syncManager(
        syncRepository: SyncRepository,
        mangaRestorer: MangaRestorer,
    ): SyncManager {
        val factory = mockk<BackupCreator.Factory>()
        every { factory.create(any()) } returns mockk(relaxed = true)
        return SyncManager(
            context = mockk(relaxed = true),
            syncRepository = syncRepository,
            chapterRepository = mockk(relaxed = true),
            historyRepository = mockk(relaxed = true),
            categoryRepository = mockk(relaxed = true),
            mangaRepository = mockk(relaxed = true),
            syncPreferences = SyncPreferences(InMemoryPreferenceStore()),
            getCategories = mockk(relaxed = true),
            pruneCategoryReferences = mockk(relaxed = true),
            downloadManager = mockk(relaxed = true),
            sourceManager = mockk(relaxed = true),
            savedSearchRepository = mockk(relaxed = true),
            sourceCategoryRepository = mockk(relaxed = true),
            backupCreatorFactory = factory,
            notifier = mockk(relaxed = true),
            restorer = mangaRestorer,
            pendingTombstones = mockk(relaxed = true),
            chapterActions = mockk(relaxed = true),
        )
    }
}
