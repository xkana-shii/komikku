package komikun.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File

// Module-relative paths (the test working directory is the app module).
private const val SYNC_MANAGER = "src/main/java/eu/kanade/tachiyomi/data/sync/SyncManager.kt"
private const val SYNC_DELTA = "src/main/java/eu/kanade/tachiyomi/data/sync/SyncDelta.kt"
private const val SYNC_SERVICE = "src/main/java/eu/kanade/tachiyomi/data/sync/service/SyncService.kt"
private const val SYNC_HTTP = "src/main/java/eu/kanade/tachiyomi/data/sync/service/SyncHttp.kt"
private const val SYNC_YOMI = "src/main/java/eu/kanade/tachiyomi/data/sync/service/SyncYomiSyncService.kt"
private const val GOOGLE_DRIVE = "src/main/java/eu/kanade/tachiyomi/data/sync/service/GoogleDriveSyncService.kt"
private const val WEB_DAV = "src/main/java/eu/kanade/tachiyomi/data/sync/service/WebDavSyncService.kt"
private const val FORCE_PUSH_STAGING_TEST = "src/test/java/komikun/sync/ForcePushStagingTest.kt"

/**
 * Comments are stripped so a needle can only be satisfied (or broken) by code, and so a comment that
 * mentions the old shape cannot keep a test green.
 */
private fun String.withoutComments(): String = replace(Regex("""/\*[\s\S]*?\*/"""), "")
    .replace(Regex("""(?m)//[^\n]*$"""), "")

private fun sourceOf(path: String): String = File(path).readText().withoutComments()

private fun assertContains(source: String, path: String, needle: String) {
    if (!source.contains(needle)) fail("missing in $path: $needle")
}

private fun assertNotContains(source: String, path: String, needle: String) {
    if (source.contains(needle)) fail("forbidden in $path: $needle")
}

/** How many times [needle] occurs in [source]. */
private fun occurrences(source: String, needle: String): Int {
    var count = 0
    var at = source.indexOf(needle)
    while (at >= 0) {
        count++
        at = source.indexOf(needle, at + needle.length)
    }
    return count
}

/** The substring of [source] from [from] up to its balanced [close] character. */
private fun block(source: String, path: String, from: String, open: Char = '(', close: Char = ')'): String {
    val start = source.indexOf(from)
    if (start < 0) fail("missing in $path: $from")
    var depth = 0
    var i = source.indexOf(open, start)
    if (i < 0) fail("missing `$open` after $from in $path")
    val fromIndex = i
    while (i < source.length) {
        when (source[i]) {
            open -> depth++
            close -> {
                depth--
                if (depth == 0) return source.substring(fromIndex, i + 1)
            }
        }
        i++
    }
    fail("unbalanced `$open` after $from in $path")
}

/** The substring of [source] from [startNeedle] up to its next [endNeedle]. */
private fun segmentBetween(source: String, path: String, startNeedle: String, endNeedle: String): String {
    val start = source.indexOf(startNeedle)
    if (start < 0) fail("missing in $path: $startNeedle")
    val end = source.indexOf(endNeedle, start + startNeedle.length)
    if (end < 0) fail("missing `$endNeedle` after `$startNeedle` in $path")
    return source.substring(start, end)
}

/** Every production Kotlin file of the sync pipeline, keyed by its module-relative path. */
private fun productionSyncSources(): Map<String, String> =
    listOf(
        "src/main/java/eu/kanade/tachiyomi/data/sync",
        "src/main/java/komikun/sync",
    )
        .flatMap { root ->
            File(root).walkTopDown().filter { it.isFile && it.extension == "kt" }.map {
                it.invariantSeparatorsPath /* KNS: Windows */
            }
        }
        .associateWith(::sourceOf)

/**
 * Structural source guard against the sync memory regressions: the whole-library materialisations
 * the streaming sync pipeline replaced.
 *
 * The OOM class these fixes address is shape-shaped, not arithmetic-shaped: a decode of the whole
 * `Backup` out of a response body, a `backupMangas(...).toList()`, a list-based force-push helper
 * applied to the whole library — each passes every behavioural test on a small fixture and only
 * blows up on a real library. So this test reads the production sources instead, the way
 * `WebtoonOcrViewportScaleWiringTest` guards the OCR adapter's inputs.
 *
 * What is pinned:
 *  1. No sync source decodes a whole `Backup` or reads a response/download body into memory
 *     (capped `peekBody` previews and SyncService's per-entry `BackupManga` index decode allowed).
 *  2. Every HTTP body read is capped, and every service streams the wire payload to a file under
 *     `MAX_SYNC_WIRE_BYTES` before staging it.
 *  3. `SyncManager` stages the upload from the backup creator's entry flow, writes the restore
 *     cache copy by file copy, and fetches only the rows a snapshot deletion actually deletes.
 *  4. The full-sync attempt marker is written before staging, cleared only on a retryable failure
 *     or a completed full sync, and kept on a final failure.
 *  5. Force push and the legacy local-merge services go through the staged pipeline; the list
 *     helpers they replaced stay defined in SyncDelta.kt for the differential test only.
 *
 * Runtime proof stays elsewhere: `SyncManagerFullSyncBackoffTest` and `FullSyncScheduleTest` for
 * the marker, `ForcePushStagingTest` for force-push parity, `StagedBackupTest` and
 * `SyncServiceMergeTest` for the staged pipeline. This guard only pins that the production shapes
 * those tests assume are still in place — source text cannot prove the running process's memory.
 */
class SyncMemoryRegressionTest {

    @Test
    fun `no sync source decodes a whole backup or reads a response body into memory`() {
        val guarded = listOf(SYNC_MANAGER, SYNC_SERVICE, SYNC_HTTP, SYNC_YOMI, GOOGLE_DRIVE, WEB_DAV)
        for (path in guarded) {
            val source = sourceOf(path)
            // A whole-backup decode holds the entire library in one heap allocation. SyncService.kt
            // keeps its small per-entry `BackupManga` index decode (see the staged-merge guard),
            // which is why the needle is the `Backup.serializer()` shape alone.
            assertNotContains(source, path, "decodeFromByteArray(Backup.serializer()")
            // Uncapped reads of a response or download body: the OOM itself. Capped previews go
            // through `peekBody(...)` (pinned in the per-service guards below), never these.
            assertNotContains(source, path, "response.body.bytes()")
            assertNotContains(source, path, "response.body.string()")
            assertNotContains(source, path, ".readByteArray()")
            assertNotContains(source, path, ".readBytes()")
        }
    }

    @Test
    fun `the HTTP layer caps every body read and streams payloads to files`() {
        val source = sourceOf(SYNC_HTTP)
        // No unbounded default body limit anywhere: every read is bounded by a real cap.
        assertNotContains(source, SYNC_HTTP, "Long.MAX_VALUE")
        assertContains(source, SYNC_HTTP, "bodyLimit: Long = MAX_SYNC_WIRE_BYTES")
        assertContains(source, SYNC_HTTP, "bodyLimitBytes: Long = MAX_SYNC_WIRE_BYTES")
        // Fixed-size answers (errors, capability probes) stay on the small fixed cap ...
        assertContains(source, SYNC_HTTP, "internal const val BODY_LIMIT_BYTES = 64L * 1024")
        assertContains(source, SYNC_HTTP, "response.peekBody(limit).bytes()")
        assertContains(source, SYNC_HTTP, "response.peekBody(BODY_LIMIT_BYTES).bytes()")
        // ... and every whole payload has a file-streaming entry point.
        assertContains(source, SYNC_HTTP, "fun sendToFile(")
        assertContains(source, SYNC_HTTP, "fun sendOnceToFile(")
        assertContains(source, SYNC_HTTP, "fun writeResponseBodyToFile(")
        assertContains(source, SYNC_HTTP, "fun copyInputStreamToFile(")
    }

    @Test
    fun `each service streams the wire payload to disk under the cap`() {
        val syncYomi = sourceOf(SYNC_YOMI)
        assertContains(syncYomi, SYNC_YOMI, "sendOnceToFile(request, wireFile, bodyLimitBytes = MAX_SYNC_WIRE_BYTES)")
        assertContains(syncYomi, SYNC_YOMI, "sendToFile(request, wireFile, bodyLimitBytes = MAX_SYNC_WIRE_BYTES)")
        assertContains(syncYomi, SYNC_YOMI, "writeResponseBodyToFile(response, wireFile, MAX_SYNC_WIRE_BYTES)")
        assertContains(syncYomi, SYNC_YOMI, "bodyLimit = BODY_LIMIT_BYTES")
        assertContains(syncYomi, SYNC_YOMI, "StagedBackup.fromWireFile(")
        assertContains(syncYomi, SYNC_YOMI, """newStagedFile("sync-v2-remote")""")
        assertContains(syncYomi, SYNC_YOMI, """newStagedFile("sync-v1-remote")""")
        assertContains(syncYomi, SYNC_YOMI, """newStagedFile("sync-snapshot")""")
        // Only capped previews of error bodies are read.
        assertContains(syncYomi, SYNC_YOMI, "response.peekBody(BODY_LIMIT_BYTES).string()")

        val drive = sourceOf(GOOGLE_DRIVE)
        assertContains(drive, GOOGLE_DRIVE, "copyInputStreamToFile(inputStream, wireFile, MAX_SYNC_WIRE_BYTES)")
        assertContains(drive, GOOGLE_DRIVE, "StagedBackup.fromWireFile(")
        assertContains(drive, GOOGLE_DRIVE, """newStagedFile("drive-remote")""")

        val webDav = sourceOf(WEB_DAV)
        assertContains(webDav, WEB_DAV, "writeResponseBodyToFile(response, wireFile, MAX_SYNC_WIRE_BYTES)")
        assertContains(webDav, WEB_DAV, "StagedBackup.fromWireFile(")
        assertContains(webDav, WEB_DAV, """newStagedFile("webdav-remote")""")
        assertContains(webDav, WEB_DAV, "response.peekBody(BODY_LIMIT_BYTES).string()")
    }

    @Test
    fun `the legacy local-merge services merge staged payloads, never whole lists`() {
        for (path in listOf(SYNC_YOMI, GOOGLE_DRIVE, WEB_DAV)) {
            val source = sourceOf(path)
            assertContains(source, path, "mergeStagedSyncData(")
            // The whole-list merge is metadata-only now (SyncService.kt); a service calling it here
            // would hold both libraries in memory for the merge.
            assertNotContains(source, path, "mergeSyncData(")
        }
    }

    @Test
    fun `SyncService's staged merge is disk-backed and decodes one entry at a time`() {
        val source = sourceOf(SYNC_SERVICE)
        assertContains(source, SYNC_SERVICE, "protected suspend fun mergeStagedSyncData(")
        assertContains(source, SYNC_SERVICE, "private class EntryIndex : Closeable")
        assertContains(source, SYNC_SERVICE, "EntryIndex.build(localCoalesced)")
        assertContains(source, SYNC_SERVICE, "EntryIndex.build(remoteCoalesced)")
        // The only decode left in the file is the per-entry one off the index file ...
        assertContains(source, SYNC_SERVICE, "ProtoBuf.decodeFromByteArray(BackupManga.serializer(), bytes)")
        // ... and the metadata merge stays the exact list-based one.
        assertContains(source, SYNC_SERVICE, "val mergedMetadata = mergeSyncData(")
    }

    @Test
    fun `SyncManager stages the upload from the backup creator flow`() {
        val source = sourceOf(SYNC_MANAGER)
        val staging = block(source, SYNC_MANAGER, "StagedBackup.stageLocal(")
        // The entry flow goes in as-is ...
        assertContains(staging, SYNC_MANAGER, "entries = backupCreator.backupMangas(databaseManga, backupOptions)")
        // ... never materialised: a `.toList()` here holds the whole library in memory.
        assertNotContains(staging, SYNC_MANAGER, "toList")
        // The restore payload streams into its own staged file the same way.
        assertContains(source, SYNC_MANAGER, "restoreStaged = StagedBackup.stageLocal(")
    }

    @Test
    fun `the restore cache copy is the staged file, not a whole backup`() {
        val source = sourceOf(SYNC_MANAGER)
        // The cache copy takes the staged file, not a whole `Backup`; re-encoding one here is the
        // OOM the streaming pipeline removed.
        assertContains(source, SYNC_MANAGER, "private fun writeSyncDataToCache(context: Context, staged: StagedBackup)")
        val cacheWrite = block(source, SYNC_MANAGER, "private fun writeSyncDataToCache(", open = '{', close = '}')
        assertContains(cacheWrite, SYNC_MANAGER, "staged.copyTo(cacheFile)")
        assertNotContains(cacheWrite, SYNC_MANAGER, "backup: Backup")
        assertNotContains(cacheWrite, SYNC_MANAGER, "encodeToByteArray")
    }

    @Test
    fun `snapshot deletions fetch only the rows being deleted`() {
        val source = sourceOf(SYNC_MANAGER)
        val deletions = block(source, SYNC_MANAGER, "private suspend fun applySnapshotMangaDeletions(", open = '{', close = '}')
        // The ids are local row ids: only the rows being deleted are fetched for the download
        // cleanup, never the whole library.
        assertContains(deletions, SYNC_MANAGER, "mangaRepository.getMangaByIds(ids)")
        assertNotContains(deletions, SYNC_MANAGER, "syncRepository.getAllManga()")
        assertNotContains(deletions, SYNC_MANAGER, "getAllMangaFromDB()")
    }

    @Test
    fun `the full-sync attempt marker is written first and cleared only when the run settles`() {
        val source = sourceOf(SYNC_MANAGER)
        // Suppression consults the marker ...
        assertContains(source, SYNC_MANAGER, "lastAttemptMillis = syncPreferences.fullSyncAttemptAtMillis.get()")
        // ... before any staging work, so a run that dies after the marker leaves it behind and the
        // next ordinary full sync is suppressed instead of repeating the work that failed.
        val markerWrite = source.indexOf("fullSyncAttemptAtMillis.set(Clock.System.now().toEpochMilliseconds())")
        val firstStaging = source.indexOf("StagedBackup.stageLocal(")
        assertTrue(
            markerWrite >= 0 && markerWrite < firstStaging,
            "the attempt marker must be written before any staging work",
        )
        // A retryable failure clears it, so the existing connectivity retry still works ...
        assertContains(source, SYNC_MANAGER, "if (outcome == SyncOutcome.RETRYABLE) {")
        assertContains(source, SYNC_MANAGER, "if (full && outcome == SyncOutcome.RETRYABLE) {")
        // ... and so does a retryable exception that escapes the service's own failure handling
        // during a full run (a WebDAV MKCOL or a Drive token refresh): the marker guards this
        // run's work, and a connectivity failure the next run may get past must not suppress it.
        assertContains(source, SYNC_MANAGER, "if (full && outcomeOf(e) == SyncOutcome.RETRYABLE) {")
        // ... and a completed full sync clears it too.
        val completion = block(source, SYNC_MANAGER, "private fun markFullSyncCompleted(", open = '{', close = '}')
        assertContains(completion, SYNC_MANAGER, "if (full) {")
        assertContains(completion, SYNC_MANAGER, "syncPreferences.fullSyncAttemptAtMillis.set(0L)")
        // Those are the only four clears — the two retryable exits, the escaping retryable
        // exception and the completion — so no other path can quietly defeat the backoff.
        assertEquals(
            4,
            occurrences(source, "fullSyncAttemptAtMillis.set(0L)"),
            "the only marker clears are the two retryable exits, the escaping retryable exception and markFullSyncCompleted",
        )
        // A final failure keeps it: neither the failed restore nor the failed cache write clears.
        val restoreFailure = segmentBetween(
            source,
            SYNC_MANAGER,
            "Failed to apply synced data; will retry with a full sync",
            // KNS --> the fork never counts a failed restore as a completed run
            "return SyncOutcome.FAILED",
            // KNS <--
        )
        assertNotContains(restoreFailure, SYNC_MANAGER, "fullSyncAttemptAtMillis.set(0L)")
        val cacheFailure = segmentBetween(
            source,
            SYNC_MANAGER,
            "Failed to write sync data to cache; will retry with a full sync",
            "return SyncOutcome.FAILED",
        )
        assertNotContains(cacheFailure, SYNC_MANAGER, "fullSyncAttemptAtMillis.set(0L)")
    }

    @Test
    fun `force push streams through the staged pipeline and the list helpers stay in SyncDelta`() {
        val manager = sourceOf(SYNC_MANAGER)
        // The streaming pipeline ...
        assertContains(manager, SYNC_MANAGER, "transformForcePushUpload(")
        assertContains(manager, SYNC_MANAGER, "collectForcePushSections(")
        assertContains(manager, SYNC_MANAGER, "applyForcePushVersionsToCategories(")
        assertContains(manager, SYNC_MANAGER, "remoteSnapshot.coalesceTo(")
        // ... and no list-based whole-library call remains.
        assertNotContains(manager, SYNC_MANAGER, "preserveForcePushSections(")
        assertNotContains(manager, SYNC_MANAGER, "applyForcePushVersions(")
        assertNotContains(manager, SYNC_MANAGER, "clearDisabledSectionsForRestore(")
        // The list helpers stay defined in SyncDelta.kt — and nowhere else — because the
        // differential `ForcePushStagingTest` still exercises them against the streaming pipeline.
        for (name in listOf("preserveForcePushSections", "applyForcePushVersions", "clearDisabledSectionsForRestore")) {
            val definers = productionSyncSources()
                .filterValues { it.contains("fun $name(") }
                .keys
            assertEquals(setOf(SYNC_DELTA), definers, "the list helper $name must only be defined in SyncDelta.kt")
        }
        val differential = sourceOf(FORCE_PUSH_STAGING_TEST)
        assertContains(differential, FORCE_PUSH_STAGING_TEST, "preserveForcePushSections(local, rawRemote, settings)")
        assertContains(differential, FORCE_PUSH_STAGING_TEST, "applyForcePushVersions(")
    }
}
