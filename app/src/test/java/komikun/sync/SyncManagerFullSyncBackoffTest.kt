package komikun.sync

import android.content.Context
import android.util.Log
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.data.sync.SyncOutcome
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.sync.repository.SyncRepository
import java.io.IOException
import kotlin.time.Clock

/**
 * The full-sync failure backoff marker ([SyncPreferences.fullSyncAttemptAtMillis]): an automatic
 * full sync inside the backoff window of an unsettled attempt is suppressed before it reads the
 * library or stages a backup, an explicit force-full bypasses the suppression, the marker is
 * written before any staging work, a retryable failure clears it and a final failure keeps it.
 */
class SyncManagerFullSyncBackoffTest {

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
        )
    }

    /**
     * Points the run at WebDAV, the one service whose failure path reaches the JVM unharmed: the
     * SyncYomi service reads [Build.MODEL] (null in a JVM test) while building its request headers.
     * An empty folder skips the MKCOL round-trip that runs before [doSync]'s failure handling.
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
     * leaves the process (and no [android.os.Build.MODEL] read: that happens per request header,
     * never on the cached probe path). A v2 host merges on the server, so an unsuppressed full run
     * would raise the turned-on parts' database versions before it staged anything.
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
     * `xLogE`, which falls back to `Log` when XLog is not initialized. Mocking the two calls it
     * makes lets the real failure travel to the outcome classification under test.
     */
    private fun mockAndroidLogFallback() {
        mockkStatic(Log::class)
        every { Log.getStackTraceString(any()) } returns ""
        every { Log.println(any(), any(), any()) } returns 0
    }

    @Test
    fun `a recent attempt marker suppresses an automatic full sync before staging or database work`() =
        runBlocking {
            val syncRepository = mockk<SyncRepository>(relaxed = true)
            val backupCreator = mockk<BackupCreator>(relaxed = true)
            val notifier = mockk<SyncNotifier>(relaxed = true)
            val attempt = Clock.System.now().toEpochMilliseconds()
            prefs.fullSyncAttemptAtMillis.set(attempt)

            // No sync service is configured, so an unsuppressed run would fail after staging; the
            // suppression must return before any of that.
            val outcome = manager(syncRepository, backupCreator, notifier).syncData()

            assertEquals(SyncOutcome.FAILED, outcome)
            verify(exactly = 1) { notifier.showSyncError(any()) }
            verify(exactly = 0) { backupCreator.backupMangas(any(), any()) }
            coVerify(exactly = 0) { syncRepository.getMangasToSync(any()) }
            // The suppressed run neither advanced nor rewrote the marker.
            assertEquals(attempt, prefs.fullSyncAttemptAtMillis.get())
        }

    @Test
    fun `a suppressed full run reaches neither the version raise nor the backup flow`() =
        runBlocking {
            // A SyncYomi v2 host merges on the server: an unsuppressed full run would raise the
            // turned-on parts' database versions (with the default settings, categories count as
            // turned on) before it staged anything. The recent marker must suppress the run
            // before any of that.
            useSyncYomiV2Cached()
            val mangaRepository = mockk<MangaRepository>(relaxed = true)
            val backupCreator = emptyBackupCreator()
            prefs.fullSyncAttemptAtMillis.set(Clock.System.now().toEpochMilliseconds())

            val outcome = manager(backupCreator = backupCreator, mangaRepository = mangaRepository).syncData()

            assertEquals(SyncOutcome.FAILED, outcome)
            coVerify(exactly = 0) { mangaRepository.raiseVersions(any(), any(), any()) }
            verify(exactly = 0) { backupCreator.backupMangas(any(), any()) }
            // The suppressed run neither advanced nor rewrote the marker.
            assertTrue(prefs.fullSyncAttemptAtMillis.get() > 0)
        }

    @Test
    fun `the same v2 run raises the turned-on versions when the marker is clear`() =
        runBlocking {
            // The companion of the suppression pin above: the very same v2 scenario without the
            // recent marker does raise the turned-on parts' versions (with the default settings,
            // only categories count as turned on) — exactly once — so the suppressed-run
            // verification cannot pass vacuously.
            //
            // The run then fails before any network access: SyncYomi's request headers read
            // Build.MODEL, which is null in JVM tests. That failure is final, not a connectivity
            // one — a refused connection would classify RETRYABLE and clear the marker — so the
            // marker stays set, as the assertions below pin.
            useSyncYomiV2Cached()
            val mangaRepository = mockk<MangaRepository>(relaxed = true)
            val backupCreator = emptyBackupCreator()
            prefs.fullSyncAttemptAtMillis.set(0L)

            val outcome = manager(backupCreator = backupCreator, mangaRepository = mangaRepository).syncData()

            coVerify(exactly = 1) { mangaRepository.raiseVersions(true, false, false) }
            verify(exactly = 1) { backupCreator.backupMangas(any(), any()) }
            assertEquals(SyncOutcome.FAILED, outcome)
            assertTrue(prefs.fullSyncAttemptAtMillis.get() > 0)
        }

    @Test
    fun `an explicit force full bypasses the suppression and streams the library into the upload`() =
        runBlocking {
            val emitted = mutableListOf<Int>()
            val backupCreator = mockk<BackupCreator>(relaxed = true)
            every { backupCreator.backupMangas(any(), any()) } returns flow {
                emitted += 1
                emit(BackupManga(source = 1, url = "https://example.org/1", title = "A"))
                emitted += 2
                emit(BackupManga(source = 2, url = "https://example.org/2", title = "B"))
            }
            val notifier = mockk<SyncNotifier>(relaxed = true)
            prefs.fullSyncAttemptAtMillis.set(Clock.System.now().toEpochMilliseconds())

            // No sync service is configured, so the run fails after staging; the point is that the
            // user's explicit request got all the way there despite the recent marker.
            val outcome = manager(notifier = notifier, backupCreator = backupCreator).syncData(forceFull = true)

            assertEquals(SyncOutcome.FAILED, outcome)
            // The entry flow was consumed whole, one entry at a time — no suppression, no error.
            assertEquals(listOf(1, 2), emitted)
            verify(exactly = 1) { backupCreator.backupMangas(any(), any()) }
            verify(exactly = 0) { notifier.showSyncError(any()) }
        }

    @Test
    fun `the attempt marker is written before staging, so a run that dies mid-stream stays suppressed`() =
        runBlocking {
            val backupCreator = mockk<BackupCreator>(relaxed = true)
            every { backupCreator.backupMangas(any(), any()) } returns flow {
                emit(BackupManga(source = 1, url = "https://example.org/1", title = "A"))
                // The defect the marker guards against: the process dies while the library is
                // being staged, before anything could settle.
                throw OutOfMemoryError("simulated mid-sync death")
            }
            // A configured service: only a run that would actually sync sets the marker, and the
            // run must die before the service is ever reached for the marker to stay behind.
            useWebDav("http://127.0.0.1:1/webdav")
            prefs.fullSyncAttemptAtMillis.set(0L)

            assertThrows<OutOfMemoryError> { manager(backupCreator = backupCreator).syncData() }

            // The marker predates the staging work, so the run that just died left it behind and
            // the next automatic full sync is suppressed instead of repeating the work that died.
            assertTrue(prefs.fullSyncAttemptAtMillis.get() > 0)
        }

    @Test
    fun `a retryable full sync failure clears the attempt marker so the next run may retry`() =
        runBlocking {
            // A closed local port: the connection is refused instantly, and a refused connection
            // is a connectivity failure the next run may get past.
            useWebDav("http://127.0.0.1:1/webdav")
            prefs.fullSyncAttemptAtMillis.set(0L)
            mockAndroidLogFallback()
            try {
                val outcome = manager().syncData()

                assertEquals(SyncOutcome.RETRYABLE, outcome)
                assertEquals(0L, prefs.fullSyncAttemptAtMillis.get())
            } finally {
                unmockkStatic(Log::class)
            }
        }

    @Test
    fun `a final full sync failure keeps the attempt marker so the next full run is suppressed`() =
        runBlocking {
            // An out-of-range port fails while the request is built — not a connectivity failure,
            // so the retry the marker guards against would only fail the same way.
            useWebDav("http://127.0.0.1:99999/webdav")
            prefs.fullSyncAttemptAtMillis.set(0L)
            mockAndroidLogFallback()
            try {
                val outcome = manager().syncData()

                assertEquals(SyncOutcome.FAILED, outcome)
                assertTrue(prefs.fullSyncAttemptAtMillis.get() > 0)
            } finally {
                unmockkStatic(Log::class)
            }
        }

    @Test
    fun `a retryable exception escaping the service clears the attempt marker`() =
        runBlocking {
            // A WebDAV folder makes the MKCOL round-trip run before doSync's own failure
            // handling: the refused connection escapes the service — and the sync — as an
            // exception. It is a connectivity failure the next run may get past, so this run's
            // attempt marker must not survive it, or the next ordinary full sync is suppressed
            // for the whole backoff window even though the failure was transient.
            useWebDav("http://127.0.0.1:1/webdav")
            prefs.webDavFolder.set("komi")
            prefs.fullSyncAttemptAtMillis.set(0L)
            mockAndroidLogFallback()
            try {
                assertThrows<IOException> { manager().syncData() }

                assertEquals(0L, prefs.fullSyncAttemptAtMillis.get())
            } finally {
                unmockkStatic(Log::class)
            }
        }

    @Test
    fun `a final exception escaping the service keeps the attempt marker`() =
        runBlocking {
            // A backup creator that fails outright produces a final failure that escapes the
            // sync like the pre-flight exceptions above. It is not a connectivity failure, so
            // the marker must stay: the next ordinary full sync is suppressed instead of
            // repeating the work that failed.
            useWebDav("http://127.0.0.1:1/webdav")
            val backupCreator = mockk<BackupCreator>(relaxed = true)
            every { backupCreator.backupMangas(any(), any()) } throws
                IllegalStateException("backup creation is broken")
            prefs.fullSyncAttemptAtMillis.set(0L)

            assertThrows<IllegalStateException> { manager(backupCreator = backupCreator).syncData() }

            assertTrue(prefs.fullSyncAttemptAtMillis.get() > 0)
        }

    @Test
    fun `a run with no sync service configured leaves no attempt marker behind`() =
        runBlocking {
            // An invalid configuration cannot sync anything: the run fails without setting the
            // marker, so later full syncs are not suppressed with a backoff notice about a
            // failure that never started.
            prefs.fullSyncAttemptAtMillis.set(0L)

            val outcome = manager().syncData()

            assertEquals(SyncOutcome.FAILED, outcome)
            assertEquals(0L, prefs.fullSyncAttemptAtMillis.get())
        }
}
