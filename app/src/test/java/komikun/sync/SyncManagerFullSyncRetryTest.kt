package komikun.sync

import android.content.Context
import android.util.Log
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.sync.PreSyncBackup
import eu.kanade.tachiyomi.data.sync.SettingsRecord
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.data.sync.SyncOutcome
import eu.kanade.tachiyomi.data.sync.drive.DriveFile
import eu.kanade.tachiyomi.data.sync.drive.DriveMergeCounts
import eu.kanade.tachiyomi.data.sync.drive.DriveSyncResult
import eu.kanade.tachiyomi.data.sync.service.GoogleDriveSyncService
import eu.kanade.tachiyomi.data.sync.service.SyncResult
import eu.kanade.tachiyomi.data.sync.settingsCoverage
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.unmockkConstructor
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.sync.repository.SyncRepository
import java.io.File
import java.io.IOException
import kotlin.time.Clock

/**
 * A failed full sync must not suppress or pause the next full sync attempt: the 24-hour failure
 * backoff and its persisted attempt marker were removed, so a retry after a final failure or an
 * out-of-memory death during staging still runs the full sync work.
 */
class SyncManagerFullSyncRetryTest {

    private val prefs = SyncPreferences(InMemoryPreferenceStore())

    private fun emptyBackupCreator(): BackupCreator = mockk<BackupCreator>(relaxed = true).also {
        every { it.backupMangas(any(), any()) } returns emptyFlow()
    }

    private fun stagingSyncRepository(): SyncRepository = mockk<SyncRepository>(relaxed = true).also {
        coEvery { it.getMangasToSync(any()) } returns emptyList()
        coEvery { it.getMangasModifiedSince(any()) } returns emptyList()
    }

    private fun manager(
        syncRepository: SyncRepository = stagingSyncRepository(),
        backupCreator: BackupCreator = emptyBackupCreator(),
        notifier: SyncNotifier = mockk(relaxed = true),
        mangaRepository: MangaRepository = mockk(relaxed = true),
        // KNS -->
        preSyncBackup: PreSyncBackup? = null,
        // KNS <--
    ): SyncManager {
        val factory = mockk<BackupCreator.Factory>()
        every { factory.create(any()) } returns backupCreator
        return SyncManager(
            context = mockk<Context>(relaxed = true),
            syncRepository = syncRepository,
            chapterRepository = mockk(relaxed = true),
            historyRepository = mockk(relaxed = true),
            categoryRepository = mockk(relaxed = true),
            mangaRepository = mangaRepository,
            syncPreferences = prefs,
            getCategories = mockk(relaxed = true),
            pruneCategoryReferences = mockk(relaxed = true),
            downloadManager = mockk(relaxed = true),
            sourceManager = mockk(relaxed = true),
            savedSearchRepository = mockk(relaxed = true),
            sourceCategoryRepository = mockk(relaxed = true),
            backupCreatorFactory = factory,
            notifier = notifier,
            restorer = mockk<MangaRestorer>(relaxed = true),
            pendingTombstones = mockk(relaxed = true),
            chapterActions = mockk(relaxed = true),
            // KNS -->
            preSyncBackup = preSyncBackup,
            // KNS <--
        )
    }

    /**
     * Points the run at WebDAV, the one service whose failure path reaches the JVM unharmed: the
     * SyncYomi service reads [Build.MODEL] (null in a JVM test) while building its request headers.
     */
    private fun useWebDav(url: String) {
        prefs.syncService.set(SyncManager.SyncService.WEB_DAV.value)
        prefs.webDavUrl.set(url)
        prefs.webDavUsername.set("user")
        prefs.webDavPassword.set("pass")
        prefs.webDavFolder.set("")
    }

    /**
     * Points the run at SyncYomi answering v2 from the cached capability probe, so no probe request
     * leaves the process.
     */
    private fun useSyncYomiV2Cached() {
        prefs.syncService.set(SyncManager.SyncService.SYNCYOMI.value)
        prefs.clientHost.set("http://127.0.0.1:1")
        prefs.v2ProbedHost.set("http://127.0.0.1:1")
        prefs.serverSupportsV2.set(true)
        prefs.serverKnownFieldKinds.set(emptySet())
        prefs.serverFeatures.set(emptySet())
        prefs.v2ProbedAtMillis.set(Clock.System.now().toEpochMilliseconds())
    }

    /**
     * The JVM's `android.util.Log` stub throws "not mocked"; WebDAV's failure handler logs through
     * `xLogE`, which falls back to `Log` when XLog is not initialized.
     */
    private fun mockAndroidLogFallback() {
        mockkStatic(Log::class)
        every { Log.getStackTraceString(any()) } returns ""
        every { Log.println(any(), any(), any()) } returns 0
    }

    @Test
    fun `a final failed full sync does not suppress the next full sync attempt`() = runBlocking {
        useWebDav("http://127.0.0.1:99999/webdav")
        val backupCreator = emptyBackupCreator()
        mockAndroidLogFallback()
        try {
            val firstOutcome = manager(backupCreator = backupCreator).syncData()
            assertEquals(SyncOutcome.FAILED, firstOutcome)
            verify(exactly = 1) { backupCreator.backupMangas(any(), any()) }

            val secondOutcome = manager(backupCreator = backupCreator).syncData()
            assertEquals(SyncOutcome.FAILED, secondOutcome)
            verify(exactly = 2) { backupCreator.backupMangas(any(), any()) }
        } finally {
            unmockkStatic(Log::class)
        }
    }

    @Test
    fun `an out-of-memory failure mid-staging does not suppress the next full sync attempt`() = runBlocking {
        useWebDav("http://127.0.0.1:99999/webdav")
        var calls = 0
        var secondRunEntries = 0
        val backupCreator = mockk<BackupCreator>(relaxed = true)
        every { backupCreator.backupMangas(any(), any()) } answers {
            calls++
            if (calls == 1) {
                flow {
                    emit(BackupManga(source = 1, url = "https://example.org/1", title = "A"))
                    throw OutOfMemoryError("simulated mid-sync death")
                }
            } else {
                flow {
                    secondRunEntries++
                    emit(BackupManga(source = 1, url = "https://example.org/1", title = "A"))
                }
            }
        }
        mockAndroidLogFallback()
        try {
            assertThrows<OutOfMemoryError> { manager(backupCreator = backupCreator).syncData() }
            assertEquals(1, calls)

            val secondOutcome = manager(backupCreator = backupCreator).syncData()
            assertEquals(SyncOutcome.FAILED, secondOutcome)
            assertEquals(2, calls)
            assertEquals(1, secondRunEntries)
        } finally {
            unmockkStatic(Log::class)
        }
    }

    @Test
    fun `force full uploads the full library despite normal delta state`() = runBlocking {
        useSyncYomiV2Cached()
        // Normal delta state: a cursor, a recent full sync, no pending full request and a recorded
        // settings fingerprint, so an ordinary sync would upload only changes.
        prefs.syncCursor.set(123L)
        prefs.lastFullSync.set(Clock.System.now().toEpochMilliseconds())
        prefs.fullSyncRequested.set(false)
        prefs.setSyncedSettings(
            SettingsRecord(prefs.getSyncSettings().settingsCoverage(), emptyMap()),
        )

        val libraryManga = mockk<Manga>()
        val syncRepository = mockk<SyncRepository>(relaxed = true)
        coEvery { syncRepository.getMangasToSync(any()) } returns listOf(libraryManga)
        coEvery { syncRepository.getMangasModifiedSince(any()) } returns emptyList()
        val emitted = mutableListOf<Int>()
        val backupCreator = mockk<BackupCreator>(relaxed = true)
        every { backupCreator.backupMangas(any(), any()) } returns flow {
            emitted += 1
            emit(BackupManga(source = 1, url = "https://example.org/1", title = "A"))
            emitted += 2
            emit(BackupManga(source = 2, url = "https://example.org/2", title = "B"))
        }

        val outcome = manager(
            syncRepository = syncRepository,
            backupCreator = backupCreator,
        ).syncData(forceFull = true)

        assertEquals(SyncOutcome.FAILED, outcome)
        assertEquals(listOf(1, 2), emitted)
        coVerify(exactly = 1) { syncRepository.getMangasToSync(any()) }
        coVerify(exactly = 0) { syncRepository.getMangasModifiedSince(any()) }
        verify(exactly = 1) { backupCreator.backupMangas(listOf(libraryManga), any()) }
    }

    // KNS -->
    @Test
    fun `a sync does not run when its backup can't be saved`() = runBlocking {
        useWebDav("http://127.0.0.1:99999/webdav")
        val backupCreator = emptyBackupCreator()
        val backup = mockk<PreSyncBackup>()
        coEvery { backup.create() } throws IOException("disk full")

        assertThrows<IOException> { manager(backupCreator = backupCreator, preSyncBackup = backup).syncData() }
        verify(exactly = 0) { backupCreator.backupMangas(any(), any()) }

        prefs.backupBeforeSync.set(false)
        mockAndroidLogFallback()
        try {
            manager(backupCreator = backupCreator, preSyncBackup = backup).syncData()
            verify(exactly = 1) { backupCreator.backupMangas(any(), any()) }
        } finally {
            unmockkStatic(Log::class)
        }
    }

    @Test
    fun `a Google Drive sync deletes nothing just because the answer leaves it out`() = runBlocking {
        prefs.syncService.set(SyncManager.SyncService.GOOGLE_DRIVE.value)
        val syncRepository = stagingSyncRepository()
        coEvery { syncRepository.getAllManga() } returns
            listOf(Manga.create().copy(id = 5, source = 1, url = "/a", favorite = true))
        val answer = StagedBackup.stageBackup(Backup(), File.createTempFile("answer", ".proto"), ProtoBuf)
        val result = DriveSyncResult(
            mockk(relaxed = true),
            answer,
            DriveFile("file", "main"),
            seq = 4,
            emptyMap(),
            DriveMergeCounts(),
        )
        mockkConstructor(GoogleDriveSyncService::class)
        mockkStatic("tachiyomi.core.common.i18n.LocalizeKt")
        try {
            every { any<Context>().stringResource(any()) } returns "text"
            coEvery { anyConstructed<GoogleDriveSyncService>().needsFullSync() } returns true
            coEvery { anyConstructed<GoogleDriveSyncService>().doSync(any(), any(), any(), any()) } returns SyncResult(
                backup = null,
                changed = true,
                protocolV2 = true,
                stagedBackup = answer,
                driveSync = result,
            )

            assertEquals(SyncOutcome.COMPLETED, manager(syncRepository = syncRepository).syncData())
        } finally {
            unmockkConstructor(GoogleDriveSyncService::class)
            unmockkStatic("tachiyomi.core.common.i18n.LocalizeKt")
        }
        coVerify(exactly = 0) { syncRepository.deleteManga(any()) }
        assertEquals(4L, prefs.driveSeq.get())
        assertEquals("file", prefs.driveFileId.get())
    }
    // KNS <--
}
