package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import komikun.hitomi.HitomiIdentity
import komikun.sync.StagedBackup
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.history.repository.HistoryChapterEntry
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.sync.repository.SyncRepository
import java.io.File
import kotlin.time.Instant

/**
 * Unified manga tombstones are observed only as absence from a full v2 snapshot. These tests pin
 * the two guards that make that safe: a delta or a v1 response must never delete, and a row the
 * server still returns as a non-favourite must never delete.
 */
class SyncMangaDeletionsTest {

    private fun localManga(id: Long, source: Long, url: String, favorite: Boolean) = Manga.create().copy(
        id = id,
        source = source,
        url = url,
        favorite = favorite,
    )

    private fun remoteManga(source: Long, url: String, favorite: Boolean) = BackupManga(
        source = source,
        url = url,
        favorite = favorite,
    )

    @Test
    fun `a full v2 library snapshot may delete`() {
        assertTrue(canApplySnapshotDeletions(full = true, protocolV2 = true, libraryEntries = true))
    }

    @Test
    fun `a delta never deletes`() {
        assertFalse(canApplySnapshotDeletions(full = false, protocolV2 = true, libraryEntries = true))
    }

    @Test
    fun `a v1 response never deletes`() {
        assertFalse(canApplySnapshotDeletions(full = true, protocolV2 = false, libraryEntries = true))
    }

    @Test
    fun `library sync disabled never deletes`() {
        assertFalse(canApplySnapshotDeletions(full = true, protocolV2 = true, libraryEntries = false))
    }

    @Test
    fun `a local favourite absent from the snapshot is returned`() {
        val local = listOf(
            localManga(id = 7L, source = 1L, url = "gone", favorite = true),
            localManga(id = 8L, source = 1L, url = "kept", favorite = true),
        )
        val uploaded = listOf(
            remoteManga(source = 1L, url = "gone", favorite = true),
            remoteManga(source = 1L, url = "kept", favorite = true),
        )
        val remote = listOf(remoteManga(source = 1L, url = "kept", favorite = true))

        assertEquals(
            listOf(7L),
            mangaIdsMissingFromFullSnapshot(local, remote, uploaded, fullSnapshot = true),
        )
    }

    @Test
    fun `a local favourite still present as a remote non-favourite is not returned`() {
        val local = listOf(localManga(id = 7L, source = 1L, url = "unfavorited", favorite = true))
        val uploaded = listOf(remoteManga(source = 1L, url = "unfavorited", favorite = true))
        val remote = listOf(remoteManga(source = 1L, url = "unfavorited", favorite = false))

        assertEquals(
            emptyList<Long>(),
            mangaIdsMissingFromFullSnapshot(local, remote, uploaded, fullSnapshot = true),
        )
    }

    @Test
    fun `a local non-favourite absent from the snapshot is not returned`() {
        val local = listOf(localManga(id = 7L, source = 1L, url = "not-in-library", favorite = false))
        val uploaded = listOf(
            remoteManga(source = 1L, url = "not-in-library", favorite = true),
            remoteManga(source = 1L, url = "something-else", favorite = true),
        )
        val remote = listOf(remoteManga(source = 1L, url = "something-else", favorite = true))

        assertEquals(
            emptyList<Long>(),
            mangaIdsMissingFromFullSnapshot(local, remote, uploaded, fullSnapshot = true),
        )
    }

    @Test
    fun `an empty snapshot deletes nothing`() {
        val local = listOf(
            localManga(id = 7L, source = 1L, url = "a", favorite = true),
            localManga(id = 8L, source = 2L, url = "b", favorite = true),
        )
        val uploaded = listOf(
            remoteManga(source = 1L, url = "a", favorite = true),
            remoteManga(source = 2L, url = "b", favorite = true),
        )

        assertEquals(
            emptyList<Long>(),
            mangaIdsMissingFromFullSnapshot(local, emptyList(), uploaded, fullSnapshot = true),
        )
    }

    @Test
    fun `a snapshot containing every local favourite returns nothing`() {
        val local = listOf(localManga(id = 7L, source = 1L, url = "kept", favorite = true))
        val uploaded = listOf(remoteManga(source = 1L, url = "kept", favorite = true))
        val remote = listOf(remoteManga(source = 1L, url = "kept", favorite = true))

        assertEquals(
            emptyList<Long>(),
            mangaIdsMissingFromFullSnapshot(local, remote, uploaded, fullSnapshot = true),
        )
    }

    @Test
    fun `a non-snapshot response returns nothing even when the local library is absent from it`() {
        val local = listOf(localManga(id = 7L, source = 1L, url = "a", favorite = true))
        val uploaded = listOf(
            remoteManga(source = 1L, url = "a", favorite = true),
            remoteManga(source = 1L, url = "other", favorite = true),
        )
        val remote = listOf(remoteManga(source = 1L, url = "other", favorite = true))

        assertEquals(
            emptyList<Long>(),
            mangaIdsMissingFromFullSnapshot(local, remote, uploaded, fullSnapshot = false),
        )
    }

    @Test
    fun `a favourite never uploaded is not deleted`() {
        // Added to the library after the upload was built: the server cannot have tombstoned it.
        val local = listOf(localManga(id = 7L, source = 1L, url = "added-mid-sync", favorite = true))
        val uploaded = listOf(remoteManga(source = 1L, url = "other", favorite = true))
        val remote = listOf(remoteManga(source = 1L, url = "other", favorite = true))

        assertEquals(
            emptyList<Long>(),
            mangaIdsMissingFromFullSnapshot(local, remote, uploaded, fullSnapshot = true),
        )
    }

    @Test
    fun `a favourite absent from the snapshot but present in the upload is returned`() {
        // The upload carried it and the server's full snapshot omits it: a real server tombstone.
        val local = listOf(localManga(id = 7L, source = 1L, url = "gone", favorite = true))
        val uploaded = listOf(
            remoteManga(source = 1L, url = "gone", favorite = true),
            remoteManga(source = 1L, url = "other", favorite = true),
        )
        val remote = listOf(remoteManga(source = 1L, url = "other", favorite = true))

        assertEquals(
            listOf(7L),
            mangaIdsMissingFromFullSnapshot(local, remote, uploaded, fullSnapshot = true),
        )
    }

    @Test
    fun `a canonical local favourite matches legacy remote and uploaded hitomi urls`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val local = listOf(localManga(id = 7L, source = delegated, url = canonical, favorite = true))
        val uploaded = listOf(remoteManga(source = delegated, url = "/doujinshi/slug-123.html", favorite = true))
        val remote = listOf(remoteManga(source = delegated, url = "/manga/legacy-slug-123.html", favorite = true))

        assertEquals(
            emptyList<Long>(),
            mangaIdsMissingFromFullSnapshot(local, remote, uploaded, fullSnapshot = true),
        )
    }

    @Test
    fun `a legacy local hitomi row matches canonical remote and uploaded urls`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val local = listOf(localManga(id = 7L, source = delegated, url = "/imageset/slug-123.html", favorite = true))
        val uploaded = listOf(remoteManga(source = delegated, url = canonical, favorite = true))
        val remote = listOf(remoteManga(source = delegated, url = canonical, favorite = true))

        assertEquals(
            emptyList<Long>(),
            mangaIdsMissingFromFullSnapshot(local, remote, uploaded, fullSnapshot = true),
        )
    }

    @Test
    fun `a legacy old hitomi id matches the first delegated source`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val local = listOf(localManga(id = 7L, source = delegated, url = canonical, favorite = true))
        val uploaded = listOf(
            remoteManga(source = HitomiIdentity.OLD_SOURCE_ID, url = "/doujinshi/slug-123.html", favorite = true),
        )
        val remote = listOf(
            remoteManga(source = HitomiIdentity.OLD_SOURCE_ID, url = canonical, favorite = true),
        )

        assertEquals(
            emptyList<Long>(),
            mangaIdsMissingFromFullSnapshot(local, remote, uploaded, fullSnapshot = true),
        )
    }

    @Test
    fun `different hitomi language source ids stay separate in the snapshot check`() {
        val all = HitomiIdentity.SOURCE_IDS.first()
        val english = HitomiIdentity.SOURCE_IDS[1]
        val canonical = "https://hitomi.la/galleries/123.html"
        val local = listOf(localManga(id = 7L, source = english, url = canonical, favorite = true))
        val uploaded = listOf(remoteManga(source = english, url = "/doujinshi/slug-123.html", favorite = true))
        val remote = listOf(remoteManga(source = all, url = canonical, favorite = true))

        assertEquals(
            listOf(7L),
            mangaIdsMissingFromFullSnapshot(local, remote, uploaded, fullSnapshot = true),
        )
    }

    @Test
    fun `non-hitomi urls stay exact in the snapshot check`() {
        val local = listOf(localManga(id = 7L, source = 42L, url = "/doujinshi/slug-123.html", favorite = true))
        val uploaded = listOf(remoteManga(source = 42L, url = "/doujinshi/slug-123.html", favorite = true))
        val remote = listOf(remoteManga(source = 42L, url = "https://hitomi.la/galleries/123.html", favorite = true))

        assertEquals(
            listOf(7L),
            mangaIdsMissingFromFullSnapshot(local, remote, uploaded, fullSnapshot = true),
        )
    }

    @Test
    fun `a full v2 response with history sync on may prune history`() {
        assertTrue(
            canApplySnapshotHistoryPrune(
                full = true,
                protocolV2 = true,
                libraryEntries = true,
                historyEntries = true,
            ),
        )
    }

    @Test
    fun `a delta response never prunes history`() {
        // Its history sections only carry the entries that changed.
        assertFalse(
            canApplySnapshotHistoryPrune(
                full = false,
                protocolV2 = true,
                libraryEntries = true,
                historyEntries = true,
            ),
        )
    }

    @Test
    fun `a v1 response never prunes history`() {
        assertFalse(
            canApplySnapshotHistoryPrune(
                full = true,
                protocolV2 = false,
                libraryEntries = true,
                historyEntries = true,
            ),
        )
    }

    @Test
    fun `history sync disabled never prunes history`() {
        assertFalse(
            canApplySnapshotHistoryPrune(
                full = true,
                protocolV2 = true,
                libraryEntries = true,
                historyEntries = false,
            ),
        )
    }

    @Test
    fun `library sync disabled never prunes history`() {
        // A disabled library uploads no manga, so the response's history sections answer for rows
        // this device never sent.
        assertFalse(
            canApplySnapshotHistoryPrune(
                full = true,
                protocolV2 = true,
                libraryEntries = false,
                historyEntries = true,
            ),
        )
    }

    @Test
    fun `an upload that lost the version merge does not let the history list be read as complete`() {
        // Pre-1.7.3 servers merge history inside the manga payload, so a server copy that won the
        // version comparison carries the server's history section, not ours.
        assertFalse(
            uploadedMangaWonMerge(
                uploaded = backupManga(version = 8, modifiedAt = 800),
                remote = backupManga(version = 9, modifiedAt = 900),
            ),
        )
        assertFalse(
            uploadedMangaWonMerge(
                uploaded = backupManga(version = 9, modifiedAt = 900),
                remote = backupManga(version = 9, modifiedAt = 901),
            ),
        )
    }

    @Test
    fun `an upload that won the merge, or tied it, may prune`() {
        assertTrue(
            uploadedMangaWonMerge(
                uploaded = backupManga(version = 9, modifiedAt = 800),
                remote = backupManga(version = 8, modifiedAt = 900),
            ),
        )
        // equal version and an equal timestamp is a tie the upload keeps
        assertTrue(
            uploadedMangaWonMerge(
                uploaded = backupManga(version = 9, modifiedAt = 900),
                remote = backupManga(version = 9, modifiedAt = 900),
            ),
        )
        assertTrue(
            uploadedMangaWonMerge(
                uploaded = backupManga(version = 9, modifiedAt = 900),
                remote = backupManga(version = 9, modifiedAt = 800),
            ),
        )
    }

    // KUN -->
    @Test
    fun `history prune unions urls across duplicate remote entries`() = runBlocking {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val local = listOf(localManga(id = 7L, source = delegated, url = canonical, favorite = true))
        val history = listOf(
            HistoryChapterEntry(100L, 7L, "/c1", Instant.fromEpochSeconds(500)),
            HistoryChapterEntry(101L, 7L, "/c2", Instant.fromEpochSeconds(500)),
            HistoryChapterEntry(102L, 7L, "/c3", Instant.fromEpochSeconds(500)),
        )
        val uploaded = listOf(
            BackupManga(
                source = delegated,
                url = canonical,
                version = 5,
                lastModifiedAt = 100,
                history = listOf(
                    BackupHistory("/c1", 10),
                    BackupHistory("/c2", 10),
                    BackupHistory("/c3", 10),
                ),
            ),
        )
        val remote = listOf(
            BackupManga(
                source = delegated,
                url = canonical,
                version = 5,
                lastModifiedAt = 100,
                history = listOf(BackupHistory("/c1", 10)),
            ),
            BackupManga(
                source = HitomiIdentity.OLD_SOURCE_ID,
                url = "/doujinshi/slug-123.html",
                version = 4,
                lastModifiedAt = 50,
                history = listOf(BackupHistory("/c2", 10)),
            ),
        )
        val syncRepository = mockk<SyncRepository>()
        coEvery { syncRepository.getAllManga() } returns local
        val historyRepository = mockk<HistoryRepository>()
        coEvery { historyRepository.getHistoryChapterEntriesByMangaIds(listOf(7L)) } returns history

        assertEquals(
            listOf(102L),
            historyIdsMissingFromFullSnapshot(
                full = true,
                protocolV2 = true,
                libraryEntries = true,
                historySyncEnabled = true,
                syncStart = 9_000,
                remoteManga = remote,
                uploadedManga = uploaded,
                syncRepository = syncRepository,
                historyRepository = historyRepository,
            ),
        )
    }

    @Test
    fun `history prune uses the strongest duplicate uploaded entry`() = runBlocking {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val local = listOf(localManga(id = 7L, source = delegated, url = canonical, favorite = true))
        val history = listOf(
            HistoryChapterEntry(100L, 7L, "/c1", Instant.fromEpochSeconds(500)),
            HistoryChapterEntry(101L, 7L, "/c2", Instant.fromEpochSeconds(500)),
        )
        val uploaded = listOf(
            BackupManga(
                source = delegated,
                url = canonical,
                version = 5,
                lastModifiedAt = 100,
                history = listOf(BackupHistory("/c1", 10), BackupHistory("/c2", 10)),
            ),
            // Stale duplicate placed last: associateBy would pick this one and lose the prune.
            BackupManga(
                source = HitomiIdentity.OLD_SOURCE_ID,
                url = "/doujinshi/slug-123.html",
                version = 1,
                lastModifiedAt = 10,
                history = listOf(BackupHistory("/c1", 10)),
            ),
        )
        val remote = listOf(
            BackupManga(
                source = delegated,
                url = canonical,
                version = 5,
                lastModifiedAt = 100,
                history = listOf(BackupHistory("/c1", 10)),
            ),
        )
        val syncRepository = mockk<SyncRepository>()
        coEvery { syncRepository.getAllManga() } returns local
        val historyRepository = mockk<HistoryRepository>()
        coEvery { historyRepository.getHistoryChapterEntriesByMangaIds(listOf(7L)) } returns history

        assertEquals(
            listOf(101L),
            historyIdsMissingFromFullSnapshot(
                full = true,
                protocolV2 = true,
                libraryEntries = true,
                historySyncEnabled = true,
                syncStart = 9_000,
                remoteManga = remote,
                uploadedManga = uploaded,
                syncRepository = syncRepository,
                historyRepository = historyRepository,
            ),
        )
    }
    // KUN <--

    // KUN -->
    @TempDir
    lateinit var dir: File

    private val parser = ProtoBuf

    private var stageCounter = 0

    private fun stage(manga: List<BackupManga>): StagedBackup {
        val file = dir.resolve("staged-${stageCounter++}.pb")
        return StagedBackup.stageBackup(Backup(backupManga = manga), file, parser)
    }

    @Test
    fun `stagedMangaKeys streams the normalized key of every entry`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        stage(
            listOf(
                // Legacy URL and legacy source id collapse onto the delegated canonical identity.
                remoteManga(source = delegated, url = "/doujinshi/slug-123.html", favorite = true),
                remoteManga(source = HitomiIdentity.OLD_SOURCE_ID, url = canonical, favorite = true),
                remoteManga(source = 42L, url = "/manga/other", favorite = true),
            ),
        ).use { staged ->
            assertEquals(
                setOf(delegated to canonical, 42L to "/manga/other"),
                stagedMangaKeys(staged),
            )
        }
    }

    @Test
    fun `the key-set manga deletion overload matches the list overload`() {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        data class Scenario(
            val expected: List<Long>,
            val local: List<Manga>,
            val remote: List<BackupManga>,
            val uploaded: List<BackupManga>,
        )
        val scenarios = listOf(
            // Favourite uploaded and absent from the snapshot: deleted.
            Scenario(
                expected = listOf(7L),
                local = listOf(localManga(7L, 1L, "gone", true), localManga(8L, 1L, "kept", true)),
                remote = listOf(remoteManga(1L, "kept", true)),
                uploaded = listOf(remoteManga(1L, "gone", true), remoteManga(1L, "kept", true)),
            ),
            // Empty remote snapshot: fail closed, nothing is deleted.
            Scenario(
                expected = emptyList(),
                local = listOf(localManga(7L, 1L, "a", true)),
                remote = emptyList(),
                uploaded = listOf(remoteManga(1L, "a", true)),
            ),
            // Legacy Hitomi urls/ids on both sides are the same manga: nothing is deleted.
            Scenario(
                expected = emptyList(),
                local = listOf(localManga(7L, delegated, canonical, true)),
                remote = listOf(remoteManga(delegated, "/manga/legacy-slug-123.html", true)),
                uploaded = listOf(remoteManga(HitomiIdentity.OLD_SOURCE_ID, "/doujinshi/slug-123.html", true)),
            ),
            // A favourite never uploaded was never sent, so the server cannot have tombstoned it.
            Scenario(
                expected = emptyList(),
                local = listOf(localManga(7L, 1L, "added-mid-sync", true)),
                remote = listOf(remoteManga(1L, "other", true)),
                uploaded = listOf(remoteManga(1L, "other", true)),
            ),
            // Distinct Hitomi language source ids stay distinct: the row is deleted.
            Scenario(
                expected = listOf(7L),
                local = listOf(localManga(7L, HitomiIdentity.SOURCE_IDS[1], canonical, true)),
                remote = listOf(remoteManga(delegated, canonical, true)),
                uploaded = listOf(remoteManga(HitomiIdentity.SOURCE_IDS[1], "/doujinshi/slug-123.html", true)),
            ),
        )
        scenarios.forEach { scenario ->
            val expected = mangaIdsMissingFromFullSnapshot(
                scenario.local,
                scenario.remote,
                scenario.uploaded,
                fullSnapshot = true,
            )
            assertEquals(scenario.expected, expected)
            stage(scenario.remote).use { remoteStaged ->
                stage(scenario.uploaded).use { uploadedStaged ->
                    assertEquals(
                        expected,
                        mangaIdsMissingFromFullSnapshot(
                            scenario.local,
                            stagedMangaKeys(remoteStaged),
                            stagedMangaKeys(uploadedStaged),
                            fullSnapshot = true,
                        ),
                    )
                }
            }
        }
    }

    @Test
    fun `the key-set manga deletion overload fails closed on a non-snapshot response`() {
        val local = listOf(localManga(7L, 1L, "a", true))
        val keys = setOf(1L to "a")
        assertEquals(
            emptyList<Long>(),
            mangaIdsMissingFromFullSnapshot(local, keys, keys, fullSnapshot = false),
        )
    }

    /**
     * Runs the list overload (coalesced inputs, the way SyncManager calls it) and the staged
     * overload over the same data and pins both to [expected].
     */
    private suspend fun assertHistoryPruneParity(
        local: List<Manga>,
        remote: List<BackupManga>,
        uploaded: List<BackupManga>,
        history: List<HistoryChapterEntry>,
        syncStart: Long,
        expected: List<Long>,
    ) {
        val listSyncRepository = mockk<SyncRepository>()
        coEvery { listSyncRepository.getAllManga() } returns local
        val listHistoryRepository = mockk<HistoryRepository>()
        coEvery { listHistoryRepository.getHistoryChapterEntriesByMangaIds(any()) } returns history
        assertEquals(
            expected,
            historyIdsMissingFromFullSnapshot(
                full = true,
                protocolV2 = true,
                libraryEntries = true,
                historySyncEnabled = true,
                syncStart = syncStart,
                remoteManga = remote,
                uploadedManga = uploaded,
                syncRepository = listSyncRepository,
                historyRepository = listHistoryRepository,
                entriesAlreadyCoalesced = true,
            ),
        )
        coVerify(exactly = 1) { listSyncRepository.getAllManga() }

        val stagedSyncRepository = mockk<SyncRepository>()
        coEvery { stagedSyncRepository.getAllManga() } returns local
        val stagedHistoryRepository = mockk<HistoryRepository>()
        coEvery { stagedHistoryRepository.getHistoryChapterEntriesByMangaIds(any()) } returns history
        stage(remote).use { remoteStaged ->
            stage(uploaded).use { uploadedStaged ->
                assertEquals(
                    expected,
                    historyIdsMissingFromFullSnapshot(
                        full = true,
                        protocolV2 = true,
                        libraryEntries = true,
                        historySyncEnabled = true,
                        syncStart = syncStart,
                        remote = remoteStaged,
                        uploaded = uploadedStaged,
                        syncRepository = stagedSyncRepository,
                        historyRepository = stagedHistoryRepository,
                    ),
                )
            }
        }
        coVerify(exactly = 1) { stagedSyncRepository.getAllManga() }
    }

    @Test
    fun `staged history prune unions urls across duplicate remote entries like the list overload`() = runBlocking {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val local = listOf(localManga(id = 7L, source = delegated, url = canonical, favorite = true))
        val history = listOf(
            HistoryChapterEntry(100L, 7L, "/c1", Instant.fromEpochSeconds(500)),
            HistoryChapterEntry(101L, 7L, "/c2", Instant.fromEpochSeconds(500)),
            HistoryChapterEntry(102L, 7L, "/c3", Instant.fromEpochSeconds(500)),
        )
        val uploaded = listOf(
            BackupManga(
                source = delegated,
                url = canonical,
                version = 5,
                lastModifiedAt = 100,
                history = listOf(BackupHistory("/c1", 10), BackupHistory("/c2", 10), BackupHistory("/c3", 10)),
            ),
        )
        val remote = listOf(
            BackupManga(
                source = delegated,
                url = canonical,
                version = 5,
                lastModifiedAt = 100,
                history = listOf(BackupHistory("/c1", 10)),
            ),
            BackupManga(
                source = HitomiIdentity.OLD_SOURCE_ID,
                url = "/doujinshi/slug-123.html",
                version = 4,
                lastModifiedAt = 50,
                history = listOf(BackupHistory("/c2", 10)),
            ),
        )

        assertHistoryPruneParity(local, remote, uploaded, history, syncStart = 9_000, expected = listOf(102L))
    }

    @Test
    fun `staged history prune uses the strongest duplicate uploaded entry like the list overload`() = runBlocking {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val local = listOf(localManga(id = 7L, source = delegated, url = canonical, favorite = true))
        val history = listOf(
            HistoryChapterEntry(100L, 7L, "/c1", Instant.fromEpochSeconds(500)),
            HistoryChapterEntry(101L, 7L, "/c2", Instant.fromEpochSeconds(500)),
        )
        val uploaded = listOf(
            BackupManga(
                source = delegated,
                url = canonical,
                version = 5,
                lastModifiedAt = 100,
                history = listOf(BackupHistory("/c1", 10), BackupHistory("/c2", 10)),
            ),
            // Stale duplicate placed last: an associateBy-style pick would lose the prune.
            BackupManga(
                source = HitomiIdentity.OLD_SOURCE_ID,
                url = "/doujinshi/slug-123.html",
                version = 1,
                lastModifiedAt = 10,
                history = listOf(BackupHistory("/c1", 10)),
            ),
        )
        val remote = listOf(
            BackupManga(
                source = delegated,
                url = canonical,
                version = 5,
                lastModifiedAt = 100,
                history = listOf(BackupHistory("/c1", 10)),
            ),
        )

        assertHistoryPruneParity(local, remote, uploaded, history, syncStart = 9_000, expected = listOf(101L))
    }

    @Test
    fun `staged history prune skips a manga whose upload lost the merge like the list overload`() = runBlocking {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val local = listOf(localManga(id = 7L, source = delegated, url = canonical, favorite = true))
        val history = listOf(
            HistoryChapterEntry(100L, 7L, "/c1", Instant.fromEpochSeconds(500)),
            HistoryChapterEntry(101L, 7L, "/c2", Instant.fromEpochSeconds(500)),
        )
        val uploaded = listOf(
            BackupManga(
                source = delegated,
                url = canonical,
                version = 8,
                lastModifiedAt = 800,
                history = listOf(BackupHistory("/c1", 10), BackupHistory("/c2", 10)),
            ),
        )
        val remote = listOf(
            BackupManga(
                source = delegated,
                url = canonical,
                version = 9,
                lastModifiedAt = 900,
                history = listOf(BackupHistory("/c1", 10)),
            ),
        )

        assertHistoryPruneParity(local, remote, uploaded, history, syncStart = 9_000, expected = emptyList())
    }

    @Test
    fun `staged history prune keeps rows read at or after syncStart like the list overload`() = runBlocking {
        val delegated = HitomiIdentity.SOURCE_IDS.first()
        val canonical = "https://hitomi.la/galleries/123.html"
        val local = listOf(localManga(id = 7L, source = delegated, url = canonical, favorite = true))
        val history = listOf(
            // Read before the sync: missing from the snapshot, so pruned.
            HistoryChapterEntry(100L, 7L, "/c2", Instant.fromEpochSeconds(500)),
            // Read during this sync: kept even though the snapshot omits it.
            HistoryChapterEntry(101L, 7L, "/c3", Instant.fromEpochSeconds(9_500)),
        )
        val uploaded = listOf(
            BackupManga(
                source = delegated,
                url = canonical,
                version = 5,
                lastModifiedAt = 100,
                history = listOf(BackupHistory("/c1", 10)),
            ),
        )
        val remote = listOf(
            BackupManga(
                source = delegated,
                url = canonical,
                version = 5,
                lastModifiedAt = 100,
                history = listOf(BackupHistory("/c1", 10)),
            ),
        )

        assertHistoryPruneParity(local, remote, uploaded, history, syncStart = 9_000, expected = listOf(100L))
    }

    @Test
    fun `staged history prune fails closed on an empty remote snapshot like the list overload`() = runBlocking {
        val local = listOf(localManga(id = 7L, source = 1L, url = "/m", favorite = true))
        val history = listOf(HistoryChapterEntry(100L, 7L, "/c1", Instant.fromEpochSeconds(500)))
        val uploaded = listOf(
            BackupManga(source = 1L, url = "/m", version = 5, lastModifiedAt = 100),
        )

        // List overload: an empty remote list deletes nothing.
        assertEquals(
            emptyList<Long>(),
            historyIdsMissingFromFullSnapshot(
                full = true,
                protocolV2 = true,
                libraryEntries = true,
                historySyncEnabled = true,
                syncStart = 9_000,
                remoteManga = emptyList(),
                uploadedManga = uploaded,
                syncRepository = mockk(),
                historyRepository = mockk(),
                entriesAlreadyCoalesced = true,
            ),
        )
        // Staged overload: entryCount 0 fails closed the same way.
        stage(emptyList()).use { emptyRemote ->
            stage(uploaded).use { uploadedStaged ->
                assertEquals(
                    emptyList<Long>(),
                    historyIdsMissingFromFullSnapshot(
                        full = true,
                        protocolV2 = true,
                        libraryEntries = true,
                        historySyncEnabled = true,
                        syncStart = 9_000,
                        remote = emptyRemote,
                        uploaded = uploadedStaged,
                        syncRepository = mockk(),
                        historyRepository = mockk(),
                    ),
                )
            }
        }
    }

    @Test
    fun `staged history prune honors the same gates as the list overload`() = runBlocking {
        val local = listOf(localManga(id = 7L, source = 1L, url = "/m", favorite = true))
        val history = listOf(HistoryChapterEntry(100L, 7L, "/c1", Instant.fromEpochSeconds(500)))
        val uploaded = listOf(BackupManga(source = 1L, url = "/m", version = 5, lastModifiedAt = 100))
        val remote = listOf(BackupManga(source = 1L, url = "/m", version = 5, lastModifiedAt = 100))

        stage(remote).use { remoteStaged ->
            stage(uploaded).use { uploadedStaged ->
                val cases = listOf(
                    listOf(false, true, true, true),
                    listOf(true, false, true, true),
                    listOf(true, true, false, true),
                    listOf(true, true, true, false),
                )
                for ((full, protocolV2, libraryEntries, historySyncEnabled) in cases) {
                    assertEquals(
                        emptyList<Long>(),
                        historyIdsMissingFromFullSnapshot(
                            full = full,
                            protocolV2 = protocolV2,
                            libraryEntries = libraryEntries,
                            historySyncEnabled = historySyncEnabled,
                            syncStart = 9_000,
                            remote = remoteStaged,
                            uploaded = uploadedStaged,
                            syncRepository = mockk(),
                            historyRepository = mockk(),
                        ),
                        "gate full=$full protocolV2=$protocolV2 libraryEntries=$libraryEntries " +
                            "historySyncEnabled=$historySyncEnabled must prune nothing",
                    )
                }
            }
        }
    }
    // KUN <--

    private fun backupManga(version: Long, modifiedAt: Long) = BackupManga(
        source = 1L,
        url = "/m",
        title = "/m",
        version = version,
        lastModifiedAt = modifiedAt,
    )
}
