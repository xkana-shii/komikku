package komikun.hitomi

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.core.app.NotificationCompat
import app.cash.sqldelight.async.coroutines.await
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionStoreRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.FeedRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.SavedSearchRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.SourceCategoriesRestorer
import eu.kanade.tachiyomi.data.download.DownloadCache
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.data.Database
import tachiyomi.data.DatabaseBindings
import tachiyomi.data.backup.RestoreRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.domain.source.service.SourceManager
import kotlin.time.Instant

class HitomiBackupRestorerCoalescingTest {

    @Test
    fun `duplicates split across the chunk boundary are coalesced before chunking`() = runTest {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val legacy = "/doujinshi/slug-123.html"
        val nonHitomi = (0 until 99).map { index ->
            BackupManga(source = 1L, url = "/m/$index", title = "/m/$index")
        }
        val complete = BackupManga(
            source = delegated,
            url = canonical,
            title = "Live",
            favorite = true,
            version = 5,
            lastModifiedAt = 100,
            chapters = listOf(
                BackupChapter(url = "/hc1", name = "/hc1", read = true, version = 5, lastModifiedAt = 100),
            ),
            history = listOf(BackupHistory(url = "/hc1", lastRead = 1_000, readDuration = 60)),
        )
        val staleEmpty = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacy,
            title = "Stale",
            favorite = false,
            version = 2,
            lastModifiedAt = 20,
            chapters = emptyList(),
            history = emptyList(),
        )
        val entries = nonHitomi + complete + staleEmpty
        assertEquals(101, entries.size)

        val notifier = mockk<BackupNotifier>(relaxed = true)
        coEvery { notifier.showRestoreProgress(any(), any(), any(), any()) } returns
            mockk<NotificationCompat.Builder>(relaxed = true)

        val backupDecoder = mockk<BackupDecoder>()
        every { backupDecoder.decodeRestoreMetadata(any()) } returns
            BackupDecoder.Metadata(
                entryCount = entries.size,
                backup = Backup(),
                hitomiDuplicates = 1,
                hitomiDuplicateFingerprints = setOf(hitomiIdentityFingerprint(delegated, canonical)),
            )
        var decodeCalls = 0
        every { backupDecoder.decodeEntries(any(), any()) } answers {
            if (decodeCalls++ == 0) entries.asFlow() else emptyFlow()
        }

        val mangaRestorer = mockk<MangaRestorer>(relaxed = true)
        coEvery { mangaRestorer.getExistingMatcher() } returns ({ _: BackupManga -> false })
        every { mangaRestorer.isDeferred(any()) } returns false
        val restoredChunks = mutableListOf<List<BackupManga>>()
        val chunkSlot = slot<List<BackupManga>>()
        coEvery {
            mangaRestorer.restore(
                capture(chunkSlot),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } answers {
            restoredChunks += chunkSlot.captured.toList()
        }

        val restorer = BackupRestorer(
            notifier = notifier,
            isSync = true,
            removeMissingChaptersBefore = 1_000L,
            context = mockk<Context>(relaxed = true),
            downloadCache = mockk<DownloadCache>(relaxed = true),
            categoriesRestorer = mockk<CategoriesRestorer>(relaxed = true),
            preferenceRestorer = mockk<PreferenceRestorer>(relaxed = true),
            extensionStoreRestorer = mockk<ExtensionStoreRestorer>(relaxed = true),
            mangaRestorer = mangaRestorer,
            backupDecoder = backupDecoder,
            sourceManager = mockk<SourceManager>(relaxed = true),
            stubSourceRepository = mockk<StubSourceRepository>(relaxed = true),
            webhookNotifier = mockk(relaxed = true),
            savedSearchRestorer = mockk<SavedSearchRestorer>(relaxed = true),
            feedRestorer = mockk<FeedRestorer>(relaxed = true),
            sourceCategoriesRestorer = mockk<SourceCategoriesRestorer>(relaxed = true),
        )

        restorer.restore(
            uri = mockk<Uri>(),
            options = RestoreOptions(
                libraryEntries = true,
                categories = false,
                appSettings = false,
                extensionStores = false,
                sourceSettings = false,
                savedSearchesFeeds = false,
                sourceCategories = false,
                tracking = false,
                history = false,
                customInfo = false,
            ),
        )

        // 101 entries coalesce to 100: one full chunk, not a 100 + 1 split with a stale duplicate.
        assertEquals(1, restoredChunks.size)
        val chunk = restoredChunks.single()
        assertEquals(100, chunk.size)
        val restored = chunk.last()
        assertEquals(delegated, restored.source)
        assertEquals(canonical, restored.url)
        assertTrue(restored.favorite)
        assertEquals(listOf("/hc1"), restored.chapters.map { it.url })
        assertEquals(listOf("/hc1"), restored.history.map { it.url })
    }

    @Test
    fun `progress reports use the coalesced denominator before the hitomi chunk is reached`() = runTest {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val legacy = "/doujinshi/slug-123.html"
        val nonHitomi = (0 until 100).map { index ->
            BackupManga(source = 1L, url = "/m/$index", title = "/m/$index")
        }
        val complete = BackupManga(
            source = delegated,
            url = canonical,
            title = "Live",
            favorite = true,
            version = 5,
            lastModifiedAt = 100,
        )
        val stale = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacy,
            title = "Stale",
            favorite = false,
            version = 2,
            lastModifiedAt = 20,
        )
        val entries = nonHitomi + complete + stale
        assertEquals(102, entries.size)

        val reports = mutableListOf<Pair<Int, Int>>()
        val notifier = mockk<BackupNotifier>(relaxed = true)
        coEvery { notifier.showRestoreProgress(any(), any(), any(), any()) } answers {
            reports += (invocation.args[1] as Int) to (invocation.args[2] as Int)
            mockk<NotificationCompat.Builder>(relaxed = true)
        }

        val backupDecoder = mockk<BackupDecoder>()
        every { backupDecoder.decodeRestoreMetadata(any()) } returns
            BackupDecoder.Metadata(
                entryCount = entries.size,
                backup = Backup(),
                hitomiDuplicates = 1,
                hitomiDuplicateFingerprints = setOf(hitomiIdentityFingerprint(delegated, canonical)),
            )
        var decodeCalls = 0
        every { backupDecoder.decodeEntries(any(), any()) } answers {
            if (decodeCalls++ == 0) entries.asFlow() else emptyFlow()
        }

        val mangaRestorer = mockk<MangaRestorer>(relaxed = true)
        coEvery { mangaRestorer.getExistingMatcher() } returns ({ _: BackupManga -> false })
        every { mangaRestorer.isDeferred(any()) } returns false
        val restoredChunkSizes = mutableListOf<Int>()
        val chunkSlot = slot<List<BackupManga>>()
        coEvery {
            mangaRestorer.restore(
                capture(chunkSlot),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } answers {
            restoredChunkSizes += chunkSlot.captured.size
        }

        val restorer = BackupRestorer(
            notifier = notifier,
            isSync = true,
            removeMissingChaptersBefore = 1_000L,
            context = mockk<Context>(relaxed = true),
            downloadCache = mockk<DownloadCache>(relaxed = true),
            categoriesRestorer = mockk<CategoriesRestorer>(relaxed = true),
            preferenceRestorer = mockk<PreferenceRestorer>(relaxed = true),
            extensionStoreRestorer = mockk<ExtensionStoreRestorer>(relaxed = true),
            mangaRestorer = mangaRestorer,
            backupDecoder = backupDecoder,
            sourceManager = mockk<SourceManager>(relaxed = true),
            stubSourceRepository = mockk<StubSourceRepository>(relaxed = true),
            webhookNotifier = mockk(relaxed = true),
            savedSearchRestorer = mockk<SavedSearchRestorer>(relaxed = true),
            feedRestorer = mockk<FeedRestorer>(relaxed = true),
            sourceCategoriesRestorer = mockk<SourceCategoriesRestorer>(relaxed = true),
        )

        restorer.restore(
            uri = mockk<Uri>(),
            options = RestoreOptions(
                libraryEntries = true,
                categories = false,
                appSettings = false,
                extensionStores = false,
                sourceSettings = false,
                savedSearchesFeeds = false,
                sourceCategories = false,
                tracking = false,
                history = false,
                customInfo = false,
            ),
        )

        // 102 decoded entries coalesce to 101 (one Hitomi duplicate). The 100 non-Hitomi entries
        // restore as the first chunk, before Hitomi entries are emitted, so that very first report
        // must already carry the coalesced total 101 rather than 102.
        assertEquals(listOf(100, 1), restoredChunkSizes)
        assertEquals(listOf(100 to 101, 101 to 101), reports)
    }

    @Test
    fun `end-to-end restore does not resurrect a chapter tombstoned by a complete chapter list`() = runTest {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val legacy = "/doujinshi/slug-123.html"
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            Database.Schema.create(driver).await()
            val database = DatabaseBindings.providesDatabase(driver)
            val mangaRepository = MangaRepositoryImpl(database)
            val chapterRepository = ChapterRepositoryImpl(database)
            val restoreRepository = RestoreRepositoryImpl(
                database = database,
                mangaRepository = mangaRepository,
                chapterRepository = chapterRepository,
                trackRepository = TrackRepositoryImpl(database),
            )
            val inserted = mangaRepository.insertNetworkManga(
                listOf(
                    Manga.create().copy(
                        source = delegated,
                        url = canonical,
                        favorite = true,
                        dateAdded = Instant.fromEpochMilliseconds(1_000),
                        initialized = true,
                        ogTitle = "Authoritative",
                        version = 5L,
                        lastModifiedAt = 100L,
                    ),
                ),
                updateInfo = true,
            ).single()
            chapterRepository.addAll(
                listOf(
                    Chapter.create().copy(
                        mangaId = inserted.id,
                        url = "/c1",
                        name = "/c1",
                        dateFetch = Instant.fromEpochMilliseconds(1_000),
                        version = 1L,
                        lastModifiedAt = 500L,
                    ),
                    Chapter.create().copy(
                        mangaId = inserted.id,
                        url = "/c2",
                        name = "/c2",
                        dateFetch = Instant.fromEpochMilliseconds(1_000),
                        version = 1L,
                        lastModifiedAt = 500L,
                    ),
                ),
            )
            val getCategories = mockk<GetCategories>()
            coEvery { getCategories.await() } returns emptyList()
            val sourceManager = mockk<SourceManager>()
            coEvery { sourceManager.getOrStub(any()) } returns StubSource(delegated, "en", "Hitomi")
            val mangaRestorer = MangaRestorer(
                restoreRepository = restoreRepository,
                getCategories = getCategories,
                fetchInterval = FetchInterval(GetChaptersByMangaId(chapterRepository)),
                sourceManager = sourceManager,
                syncPreferences = SyncPreferences(InMemoryPreferenceStore()),
            )
            val notifier = mockk<BackupNotifier>(relaxed = true)
            coEvery { notifier.showRestoreProgress(any(), any(), any(), any()) } returns
                mockk<NotificationCompat.Builder>(relaxed = true)
            val entries = listOf(
                BackupManga(
                    source = delegated,
                    url = canonical,
                    title = "Authoritative",
                    favorite = true,
                    favoriteModifiedAt = 500L,
                    dateAdded = 1_000L,
                    version = 5,
                    lastModifiedAt = 100,
                    chapters = listOf(
                        BackupChapter(
                            url = "/c1",
                            name = "/c1",
                            read = true,
                            lastPageRead = 7,
                            version = 5,
                            lastModifiedAt = 50,
                        ),
                    ),
                ),
                BackupManga(
                    source = HitomiIdentity.OLD_SOURCE_ID,
                    url = legacy,
                    title = "Stale duplicate",
                    favorite = false,
                    version = 2,
                    lastModifiedAt = 20,
                    chapters = listOf(
                        BackupChapter(url = "/c1", name = "/c1", version = 1, lastModifiedAt = 10),
                        BackupChapter(url = "/c2", name = "/c2", version = 1, lastModifiedAt = 10),
                    ),
                ),
            )
            val backupDecoder = mockk<BackupDecoder>()
            every { backupDecoder.decodeRestoreMetadata(any()) } returns
                BackupDecoder.Metadata(
                    entryCount = entries.size,
                    backup = Backup(),
                    hitomiDuplicates = 1,
                    hitomiDuplicateFingerprints = setOf(hitomiIdentityFingerprint(delegated, canonical)),
                )
            every { backupDecoder.decodeEntries(any(), any()) } answers {
                val include = secondArg<(Int) -> Boolean>()
                flow {
                    entries.forEachIndexed { index, entry ->
                        if (include(index)) emit(entry)
                    }
                }
            }
            val restorer = BackupRestorer(
                notifier = notifier,
                isSync = true,
                removeMissingChaptersBefore = 1_000L,
                context = mockk<Context>(relaxed = true),
                downloadCache = mockk<DownloadCache>(relaxed = true),
                categoriesRestorer = mockk<CategoriesRestorer>(relaxed = true),
                preferenceRestorer = mockk<PreferenceRestorer>(relaxed = true),
                extensionStoreRestorer = mockk<ExtensionStoreRestorer>(relaxed = true),
                mangaRestorer = mangaRestorer,
                backupDecoder = backupDecoder,
                sourceManager = sourceManager,
                stubSourceRepository = mockk<StubSourceRepository>(relaxed = true),
                webhookNotifier = mockk(relaxed = true),
                savedSearchRestorer = mockk<SavedSearchRestorer>(relaxed = true),
                feedRestorer = mockk<FeedRestorer>(relaxed = true),
                sourceCategoriesRestorer = mockk<SourceCategoriesRestorer>(relaxed = true),
            )

            restorer.restore(
                uri = mockk<Uri>(),
                options = RestoreOptions(
                    libraryEntries = true,
                    categories = false,
                    appSettings = false,
                    extensionStores = false,
                    sourceSettings = false,
                    savedSearchesFeeds = false,
                    sourceCategories = false,
                    tracking = false,
                    history = false,
                    customInfo = false,
                ),
            )

            val chapters = chapterRepository.getChapterByMangaId(inserted.id)
            // /c2 was tombstoned by the complete v2 chapter list; the stale duplicate in the same
            // restore batch must not resurrect it, and the coalesced progress denominator tracks it.
            assertEquals(listOf("/c1"), chapters.map { it.url })
            assertTrue(chapters.single().read)
            assertEquals(7, chapters.single().lastPageRead)
            coVerify(exactly = 1) { notifier.showRestoreProgress(any(), 1, 1, true) }
        } finally {
            driver.close()
        }
    }

    @Test
    fun `unique hitomi entries stream in chunks before the decoder completes`() = runTest {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val entries = (0 until 150).map { index ->
            BackupManga(
                source = delegated,
                url = "https://hitomi.la/galleries/${1000 + index}.html",
                title = "Unique $index",
            )
        }
        val continueDecoding = CompletableDeferred<Unit>()
        val notifier = mockk<BackupNotifier>(relaxed = true)
        coEvery { notifier.showRestoreProgress(any(), any(), any(), any()) } returns
            mockk<NotificationCompat.Builder>(relaxed = true)

        val backupDecoder = mockk<BackupDecoder>()
        every { backupDecoder.decodeRestoreMetadata(any()) } returns
            BackupDecoder.Metadata(entryCount = entries.size, backup = Backup(), hitomiDuplicates = 0)
        var decodeCalls = 0
        every { backupDecoder.decodeEntries(any(), any()) } answers {
            if (decodeCalls++ == 0) {
                flow {
                    entries.forEachIndexed { index, entry ->
                        emit(entry)
                        if (index == 99) {
                            // The first 100-entry chunk must be restored while the decoder is still
                            // suspended here; buffering every Hitomi entry would deadlock this.
                            continueDecoding.await()
                        }
                    }
                }
            } else {
                emptyFlow()
            }
        }

        val mangaRestorer = mockk<MangaRestorer>(relaxed = true)
        coEvery { mangaRestorer.getExistingMatcher() } returns ({ _: BackupManga -> false })
        every { mangaRestorer.isDeferred(any()) } returns false
        val restoredChunkSizes = mutableListOf<Int>()
        val chunkSlot = slot<List<BackupManga>>()
        coEvery {
            mangaRestorer.restore(
                capture(chunkSlot),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } answers {
            restoredChunkSizes += chunkSlot.captured.size
            continueDecoding.complete(Unit)
        }

        val restorer = BackupRestorer(
            notifier = notifier,
            isSync = false,
            removeMissingChaptersBefore = null,
            context = mockk<Context>(relaxed = true),
            downloadCache = mockk<DownloadCache>(relaxed = true),
            categoriesRestorer = mockk<CategoriesRestorer>(relaxed = true),
            preferenceRestorer = mockk<PreferenceRestorer>(relaxed = true),
            extensionStoreRestorer = mockk<ExtensionStoreRestorer>(relaxed = true),
            mangaRestorer = mangaRestorer,
            backupDecoder = backupDecoder,
            sourceManager = mockk<SourceManager>(relaxed = true),
            stubSourceRepository = mockk<StubSourceRepository>(relaxed = true),
            webhookNotifier = mockk(relaxed = true),
            savedSearchRestorer = mockk<SavedSearchRestorer>(relaxed = true),
            feedRestorer = mockk<FeedRestorer>(relaxed = true),
            sourceCategoriesRestorer = mockk<SourceCategoriesRestorer>(relaxed = true),
        )

        withTimeout(5_000) {
            restorer.restore(
                uri = mockk<Uri>(),
                options = RestoreOptions(
                    libraryEntries = true,
                    categories = false,
                    appSettings = false,
                    extensionStores = false,
                    sourceSettings = false,
                    savedSearchesFeeds = false,
                    sourceCategories = false,
                    tracking = false,
                    history = false,
                    customInfo = false,
                ),
            )
        }

        assertEquals(listOf(100, 50), restoredChunkSizes)
    }

    @Test
    fun `restore metadata counts hitomi duplicates while decoding only entry identities`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val entries = listOf(
            BackupManga(source = delegated, url = canonical, title = "Live", version = 5, lastModifiedAt = 100),
            BackupManga(
                source = HitomiIdentity.OLD_SOURCE_ID,
                url = "/doujinshi/slug-123.html",
                title = "Stale",
                version = 2,
            ),
            BackupManga(source = 42L, url = "/other", title = "Other"),
            BackupManga(source = 42L, url = "/other", title = "Non-Hitomi duplicate"),
        )
        val bytes = ProtoBuf.encodeToByteArray(Backup.serializer(), Backup(backupManga = entries))
        val resolver = mockk<ContentResolver>()
        every { resolver.openInputStream(any()) } answers { java.io.ByteArrayInputStream(bytes) }
        val context = mockk<Context>()
        every { context.contentResolver } returns resolver
        val decoder = BackupDecoder(context, ProtoBuf)

        val metadata = decoder.decodeRestoreMetadata(mockk<Uri>())

        // Every entry is counted once; only the canonical/legacy Hitomi pair collapses, while the
        // identical non-Hitomi entries are passed through untouched by coalescing.
        assertEquals(4, metadata.entryCount)
        assertEquals(1, metadata.hitomiDuplicates)
        assertEquals(
            setOf(hitomiIdentityFingerprint(delegated, canonical)),
            metadata.hitomiDuplicateFingerprints,
        )
    }

    @Test
    fun `legacy metadata without fingerprints buffers every hitomi entry and coalesces duplicates`() = runTest {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val legacy = "/doujinshi/slug-123.html"
        val nonHitomi = BackupManga(source = 1L, url = "/m/0", title = "/m/0")
        val complete = BackupManga(
            source = delegated,
            url = canonical,
            title = "Live",
            favorite = true,
            version = 5,
            lastModifiedAt = 100,
            chapters = listOf(
                BackupChapter(url = "/hc1", name = "/hc1", read = true, version = 5, lastModifiedAt = 100),
            ),
            history = listOf(BackupHistory(url = "/hc1", lastRead = 1_000, readDuration = 60)),
        )
        val staleEmpty = BackupManga(
            source = HitomiIdentity.OLD_SOURCE_ID,
            url = legacy,
            title = "Stale",
            favorite = false,
            version = 2,
            lastModifiedAt = 20,
            chapters = emptyList(),
            history = emptyList(),
        )
        val entries = listOf(nonHitomi, complete, staleEmpty)

        val notifier = mockk<BackupNotifier>(relaxed = true)
        coEvery { notifier.showRestoreProgress(any(), any(), any(), any()) } returns
            mockk<NotificationCompat.Builder>(relaxed = true)

        val backupDecoder = mockk<BackupDecoder>()
        // A decoder/test that only reports the duplicate count forces the buffer-all fallback.
        every { backupDecoder.decodeRestoreMetadata(any()) } returns
            BackupDecoder.Metadata(
                entryCount = entries.size,
                backup = Backup(),
                hitomiDuplicates = 1,
                hitomiDuplicateFingerprints = emptySet(),
            )
        var decodeCalls = 0
        every { backupDecoder.decodeEntries(any(), any()) } answers {
            if (decodeCalls++ == 0) entries.asFlow() else emptyFlow()
        }

        val mangaRestorer = mockk<MangaRestorer>(relaxed = true)
        coEvery { mangaRestorer.getExistingMatcher() } returns ({ _: BackupManga -> false })
        every { mangaRestorer.isDeferred(any()) } returns false
        val restoredChunks = mutableListOf<List<BackupManga>>()
        val chunkSlot = slot<List<BackupManga>>()
        coEvery {
            mangaRestorer.restore(
                capture(chunkSlot),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
            )
        } answers {
            restoredChunks += chunkSlot.captured.toList()
        }

        val restorer = BackupRestorer(
            notifier = notifier,
            isSync = true,
            removeMissingChaptersBefore = 1_000L,
            context = mockk<Context>(relaxed = true),
            downloadCache = mockk<DownloadCache>(relaxed = true),
            categoriesRestorer = mockk<CategoriesRestorer>(relaxed = true),
            preferenceRestorer = mockk<PreferenceRestorer>(relaxed = true),
            extensionStoreRestorer = mockk<ExtensionStoreRestorer>(relaxed = true),
            mangaRestorer = mangaRestorer,
            backupDecoder = backupDecoder,
            sourceManager = mockk<SourceManager>(relaxed = true),
            stubSourceRepository = mockk<StubSourceRepository>(relaxed = true),
            webhookNotifier = mockk(relaxed = true),
            savedSearchRestorer = mockk<SavedSearchRestorer>(relaxed = true),
            feedRestorer = mockk<FeedRestorer>(relaxed = true),
            sourceCategoriesRestorer = mockk<SourceCategoriesRestorer>(relaxed = true),
        )

        restorer.restore(
            uri = mockk<Uri>(),
            options = RestoreOptions(
                libraryEntries = true,
                categories = false,
                appSettings = false,
                extensionStores = false,
                sourceSettings = false,
                savedSearchesFeeds = false,
                sourceCategories = false,
                tracking = false,
                history = false,
                customInfo = false,
            ),
        )

        // All Hitomi entries were buffered and the canonical/legacy pair collapsed to one entry,
        // leaving the non-Hitomi entry plus the merged canonical record (not three records).
        assertEquals(1, restoredChunks.size)
        val chunk = restoredChunks.single()
        assertEquals(2, chunk.size)
        assertEquals("/m/0", chunk[0].url)
        val merged = chunk[1]
        assertEquals(delegated, merged.source)
        assertEquals(canonical, merged.url)
        assertTrue(merged.favorite)
        assertEquals(listOf("/hc1"), merged.chapters.map { it.url })
    }
}
