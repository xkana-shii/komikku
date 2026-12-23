package komikun.sync

import android.content.Context
import android.net.Uri
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.clearDisabledSectionsForRestoreEntry
import eu.kanade.tachiyomi.data.sync.favoriteRestoreWanted
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import komikun.hitomi.HitomiIdentity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.sync.repository.SyncRepository
import java.io.File
import kotlin.time.Instant

/**
 * Runtime coverage of the streaming reconciliation paths that replaced SyncManager's
 * whole-library lists: the staged non-favorite pass decides exactly like the list version
 * (including the legacy Hitomi alias guard), the per-entry favorite-restore gate, the per-entry
 * force-push section clear, and the raw-bytes cache copy of the staged restore payload.
 */
class SyncManagerStreamingReconciliationTest {

    // --- fixtures ----------------------------------------------------------

    private val delegated = HitomiIdentity.SOURCE_IDS.first()
    private val canonicalUrl = "https://hitomi.la/galleries/123.html"

    private fun canonicalLocalFavorite() = Manga.create().copy(
        id = 1L,
        source = delegated,
        url = canonicalUrl,
        favorite = true,
        dateAdded = Instant.fromEpochMilliseconds(1_000),
        favoriteModifiedAt = 100L,
        version = 2L,
    )

    private fun rawLegacyAlias() = BackupManga(
        source = HitomiIdentity.OLD_SOURCE_ID,
        url = "/doujinshi/slug-123.html",
        favorite = false,
        favoriteModifiedAt = 999L,
        version = 10L,
        lastModifiedAt = 200L,
    )

    private fun canonicalCoalescedNonFavorite() = BackupManga(
        source = delegated,
        url = canonicalUrl,
        favorite = false,
        favoriteModifiedAt = 999L,
        version = 10L,
        lastModifiedAt = 200L,
    )

    private fun canonicalRawNonFavorite() = BackupManga(
        source = delegated,
        url = canonicalUrl,
        favorite = false,
        favoriteModifiedAt = 999L,
        version = 10L,
        lastModifiedAt = 200L,
    )

    private fun staged(entries: List<BackupManga>): StagedBackup =
        StagedBackup.stageBackup(
            Backup(backupManga = entries),
            File.createTempFile("staged-reconciliation", ".proto"),
            ProtoBuf,
        )

    private fun manager(localManga: List<Manga>, restorer: MangaRestorer): SyncManager {
        val syncRepository = mockk<SyncRepository>(relaxed = true)
        coEvery { syncRepository.getAllManga() } returns localManga
        val factory = mockk<BackupCreator.Factory>()
        every { factory.create(any()) } returns mockk<BackupCreator>(relaxed = true)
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
            restorer = restorer,
            pendingTombstones = mockk(relaxed = true),
            chapterActions = mockk(relaxed = true),
        )
    }

    // --- updateNonFavoritesStreaming: parity with the list version ----------

    @Test
    fun `a legacy hitomi alias nonfavorite streamed from staging cannot unfavorite a canonical local favorite`() =
        runBlocking {
            val restorer = mockk<MangaRestorer>(relaxed = true)
            val manager = manager(listOf(canonicalLocalFavorite()), restorer)
            val raw = staged(listOf(rawLegacyAlias()))
            val coalesced = staged(listOf(canonicalCoalescedNonFavorite()))
            try {
                manager.updateNonFavoritesStreaming(coalesced, raw)
            } finally {
                raw.close()
                coalesced.close()
            }
            // The raw entry still carries the legacy alias, so the non-favorite is not
            // authoritative over the live canonical favorite even though the coalesced entry is.
            coVerify(exactly = 0) { restorer.updateManga(any()) }
        }

    @Test
    fun `a canonical hitomi nonfavorite streamed from staging unfavorites the local favorite`() = runBlocking {
        val restorer = mockk<MangaRestorer>(relaxed = true)
        val manager = manager(listOf(canonicalLocalFavorite()), restorer)
        val raw = staged(listOf(canonicalRawNonFavorite()))
        val coalesced = staged(listOf(canonicalCoalescedNonFavorite()))
        try {
            manager.updateNonFavoritesStreaming(coalesced, raw)
        } finally {
            raw.close()
            coalesced.close()
        }
        val updated = mutableListOf<Manga>()
        coVerify(exactly = 1) { restorer.updateManga(capture(updated)) }
        val manga = updated.single()
        assertEquals(1L, manga.id)
        assertFalse(manga.favorite)
        // The remote favorite time and the raised version travel into the local row.
        assertEquals(999L, manga.favoriteModifiedAt)
        assertEquals(10L, manga.version)
    }

    @Test
    fun `streaming nonfavorites skip a row whose favorite state already matches`() = runBlocking {
        val local = Manga.create().copy(
            id = 1L,
            source = 500L,
            url = "https://example.org/m",
            favorite = false,
            version = 3L,
        )
        val restorer = mockk<MangaRestorer>(relaxed = true)
        val manager = manager(listOf(local), restorer)
        val entry = BackupManga(source = 500L, url = "https://example.org/m", favorite = false, version = 9L)
        val raw = staged(listOf(entry))
        val coalesced = staged(listOf(entry))
        try {
            manager.updateNonFavoritesStreaming(coalesced, raw)
        } finally {
            raw.close()
            coalesced.close()
        }
        // favorite == favorite: the row keeps its flag no matter how new the entry is.
        coVerify(exactly = 0) { restorer.updateManga(any()) }
    }

    @Test
    fun `streaming nonfavorites apply the favoriteModifiedAt and version decision`() = runBlocking {
        val localRows = listOf(
            // A newer remote favorite time outranks the local one.
            Manga.create().copy(
                id = 1L,
                source = 500L,
                url = "https://example.org/newer",
                favorite = true,
                favoriteModifiedAt = 100L,
                version = 3L,
            ),
            // An older remote favorite time cannot unfavorite.
            Manga.create().copy(
                id = 2L,
                source = 500L,
                url = "https://example.org/older",
                favorite = true,
                favoriteModifiedAt = 300L,
                version = 3L,
            ),
            // No favorite times on either side: the version decides.
            Manga.create().copy(
                id = 3L,
                source = 500L,
                url = "https://example.org/version",
                favorite = true,
                favoriteModifiedAt = null,
                version = 3L,
            ),
            // No local favorite time: the remote time is compared against dateAdded.
            Manga.create().copy(
                id = 4L,
                source = 500L,
                url = "https://example.org/date-added",
                favorite = true,
                favoriteModifiedAt = null,
                version = 1L,
                dateAdded = Instant.fromEpochMilliseconds(1_000),
            ),
        )
        val restorer = mockk<MangaRestorer>(relaxed = true)
        val manager = manager(localRows, restorer)
        val entries = listOf(
            BackupManga(source = 500L, url = "https://example.org/newer", favorite = false, favoriteModifiedAt = 200L, version = 5L),
            BackupManga(source = 500L, url = "https://example.org/older", favorite = false, favoriteModifiedAt = 200L, version = 5L),
            BackupManga(source = 500L, url = "https://example.org/version", favorite = false, favoriteModifiedAt = null, version = 5L),
            BackupManga(source = 500L, url = "https://example.org/date-added", favorite = false, favoriteModifiedAt = 999L, version = 1L),
        )
        val raw = staged(entries)
        val coalesced = staged(entries)
        try {
            manager.updateNonFavoritesStreaming(coalesced, raw)
        } finally {
            raw.close()
            coalesced.close()
        }
        // 200 > 100: unfavorite at the remote time and the raised version.
        coVerify(exactly = 1) {
            restorer.updateManga(match { it.id == 1L && !it.favorite && it.favoriteModifiedAt == 200L && it.version == 5L })
        }
        // 200 < 300: the local favorite stays.
        coVerify(exactly = 0) { restorer.updateManga(match { it.id == 2L }) }
        // No favorite times: 5 >= 3 unfavorites at the max version.
        coVerify(exactly = 1) {
            restorer.updateManga(match { it.id == 3L && !it.favorite && it.favoriteModifiedAt == null && it.version == 5L })
        }
        // 999 > dateAdded (1 s): unfavorite at the remote time.
        coVerify(exactly = 1) {
            restorer.updateManga(match { it.id == 4L && !it.favorite && it.favoriteModifiedAt == 999L })
        }
        coVerify(exactly = 3) { restorer.updateManga(any()) }
    }

    @Test
    fun `the streaming path decides exactly like the list version on the same fixture`() = runBlocking {
        val listCaptured = mutableListOf<Manga>()
        val listRestorer = mockk<MangaRestorer>(relaxed = true)
        coEvery { listRestorer.updateManga(capture(listCaptured)) } returns Unit
        val listManager = manager(listOf(canonicalLocalFavorite()), listRestorer)
        // Legacy alias: no unfavorite. Canonical raw: unfavorite.
        listManager.updateNonFavorites(listOf(canonicalCoalescedNonFavorite()), listOf(rawLegacyAlias()))
        listManager.updateNonFavorites(listOf(canonicalCoalescedNonFavorite()), listOf(canonicalRawNonFavorite()))

        val streamCaptured = mutableListOf<Manga>()
        val streamRestorer = mockk<MangaRestorer>(relaxed = true)
        coEvery { streamRestorer.updateManga(capture(streamCaptured)) } returns Unit
        val streamManager = manager(listOf(canonicalLocalFavorite()), streamRestorer)
        val rawLegacy = staged(listOf(rawLegacyAlias()))
        val rawCanonical = staged(listOf(canonicalRawNonFavorite()))
        val coalesced = staged(listOf(canonicalCoalescedNonFavorite()))
        try {
            streamManager.updateNonFavoritesStreaming(coalesced, rawLegacy)
            streamManager.updateNonFavoritesStreaming(coalesced, rawCanonical)
        } finally {
            rawLegacy.close()
            rawCanonical.close()
            coalesced.close()
        }

        // Both paths apply the identical per-entry decision to the identical local row.
        assertEquals(1, streamCaptured.size)
        assertEquals(listCaptured, streamCaptured)
    }

    // --- favoriteRestoreWanted: the per-entry restore gate ------------------

    @Test
    fun `favoriteRestoreWanted skips a row the user unfavorited more recently`() = runBlocking {
        val local = Manga.create().copy(favorite = false, favoriteModifiedAt = 500L)
        var differsCalls = 0
        val differs: suspend (Manga) -> Boolean = {
            differsCalls++
            true
        }

        // The remote favorite is older than the local unfavorite: the local state wins.
        assertFalse(favoriteRestoreWanted(local, 300L, differs))
        // A remote entry with no favorite timestamp loses to any local unfavorite time.
        assertFalse(favoriteRestoreWanted(local, null, differs))
        // Equal timestamps are not "more recent": the comparison decides instead.
        assertTrue(favoriteRestoreWanted(local, 500L, differs))
        // A skipped row costs no database reads; only the consulted one called differs.
        assertEquals(1, differsCalls)
    }

    @Test
    fun `favoriteRestoreWanted restores absent rows and differing rows, skips identical ones`() = runBlocking {
        var differsCalls = 0
        val differs: suspend (Manga) -> Boolean = {
            differsCalls++
            true
        }

        // An absent local row is restored without any comparison.
        assertTrue(favoriteRestoreWanted(null, null) { error("must not be consulted for an absent row") })
        assertEquals(0, differsCalls)

        val local = Manga.create().copy(favorite = true, favoriteModifiedAt = 100L)
        // A live local favorite is not "unfavorited more recently": the comparison decides.
        assertTrue(favoriteRestoreWanted(local, 50L, differs))
        assertEquals(1, differsCalls)
        assertFalse(
            favoriteRestoreWanted(local, 50L) {
                differsCalls++
                false
            },
        )
        assertEquals(2, differsCalls)

        // A local unfavorite with no timestamp does not skip: the comparison decides.
        assertTrue(
            favoriteRestoreWanted(Manga.create().copy(favorite = false, favoriteModifiedAt = null), 50L) { true },
        )
    }

    // --- clearDisabledSectionsForRestoreEntry: the per-entry force-push clear

    private fun sectionedBackupManga() = BackupManga(
        source = 1L,
        url = "https://example.org/1",
        title = "A",
        history = listOf(BackupHistory(url = "/c1", lastRead = 200L)),
        tracking = listOf(BackupTracking(syncId = 1)),
        categories = listOf(7L),
        customTitle = "T",
        customArtist = "AR",
        customAuthor = "AU",
        customThumbnailUrl = "https://example.org/t.jpg",
        customDescription = "D",
        customGenre = listOf("genre"),
        customStatus = 7,
        customInfoIncluded = true,
    )

    @Test
    fun `the per-entry clear removes the disabled sections and leaves categories alone`() {
        val cleared = clearDisabledSectionsForRestoreEntry(
            sectionedBackupManga(),
            SyncSettings(history = false, tracking = false, customInfo = false),
        )
        assertEquals(emptyList<BackupHistory>(), cleared.history)
        assertEquals(emptyList<BackupTracking>(), cleared.tracking)
        // Categories are gated by RestoreOptions.categories upstream, never cleared here.
        assertEquals(listOf(7L), cleared.categories)
        assertNull(cleared.customTitle)
        assertNull(cleared.customArtist)
        assertNull(cleared.customAuthor)
        assertNull(cleared.customThumbnailUrl)
        assertNull(cleared.customDescription)
        assertNull(cleared.customGenre)
        assertEquals(0, cleared.customStatus)
        // A cleared section must not look like an explicit "the user removed every override".
        assertEquals(false, cleared.customInfoIncluded)
    }

    @Test
    fun `the per-entry clear keeps every section while all flags are on`() {
        val cleared = clearDisabledSectionsForRestoreEntry(sectionedBackupManga(), SyncSettings())
        assertEquals(listOf(BackupHistory(url = "/c1", lastRead = 200L)), cleared.history)
        assertEquals(listOf(BackupTracking(syncId = 1)), cleared.tracking)
        assertEquals(listOf(7L), cleared.categories)
        assertEquals("T", cleared.customTitle)
        assertEquals("AR", cleared.customArtist)
        assertEquals("AU", cleared.customAuthor)
        assertEquals("https://example.org/t.jpg", cleared.customThumbnailUrl)
        assertEquals("D", cleared.customDescription)
        assertEquals(listOf("genre"), cleared.customGenre)
        assertEquals(7, cleared.customStatus)
        assertEquals(true, cleared.customInfoIncluded)
    }

    // --- writeSyncDataToCache: the raw-bytes cache copy ----------------------

    @Test
    fun `the cache copy is the staged file's raw bytes`() {
        val cacheDir = File.createTempFile("sync-cache", ".dir").apply {
            delete()
            check(mkdirs())
        }
        val context = mockk<Context>()
        every { context.cacheDir } returns cacheDir
        mockkStatic(Uri::class)
        every { Uri.fromFile(any()) } returns mockk(relaxed = true)
        val staged = StagedBackup.stageBackup(
            Backup(
                backupManga = listOf(
                    BackupManga(source = 1L, url = "https://example.org/1", title = "A"),
                    BackupManga(source = 2L, url = "https://example.org/2", title = "B"),
                ),
            ),
            File.createTempFile("cache-source", ".proto"),
            ProtoBuf,
        )
        try {
            val uri = manager(emptyList(), mockk(relaxed = true)).writeSyncDataToCacheForTest(context, staged)
            assertNotNull(uri)
            val cacheFile = File(cacheDir, "tachiyomi_sync_data.proto.gz")
            assertTrue(cacheFile.exists())
            // The cache copy is the staged wire payload byte for byte: a raw file copy, never a
            // whole-Backup re-encode (the shape the structural guard pins, proven here at runtime).
            assertArrayEquals(staged.file.readBytes(), cacheFile.readBytes())
            assertTrue(cacheFile.length() > 0)
        } finally {
            staged.close()
            unmockkStatic(Uri::class)
        }
    }
}
