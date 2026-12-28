package eu.kanade.tachiyomi.data.sync.service

import android.content.Context
import android.os.Build
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.sync.ITEM_KIND_SOURCE_CATEGORY
import eu.kanade.tachiyomi.data.sync.PendingChapterDeletion
import eu.kanade.tachiyomi.data.sync.PendingMangaDeletion
import eu.kanade.tachiyomi.data.sync.PendingSourceCategoryDeletion
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.data.sync.SyncStage
import eu.kanade.tachiyomi.data.sync.chapterTombstoneKey
import eu.kanade.tachiyomi.data.sync.dropTombstonedHistory
import eu.kanade.tachiyomi.data.sync.fingerprintsFor
import eu.kanade.tachiyomi.data.sync.fullSyncDue
import eu.kanade.tachiyomi.data.sync.settingsCoverage
import eu.kanade.tachiyomi.data.sync.sourceCategoryItemKey
import eu.kanade.tachiyomi.data.sync.withoutDeletedSourceCategories
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.PUT
import eu.kanade.tachiyomi.network.await
import komikun.sync.InvalidStagedBackupException
import komikun.sync.MAX_SYNC_WIRE_BYTES
import komikun.sync.StagedBackup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import logcat.logcat
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.apache.http.HttpStatus
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.history.repository.PendingHistoryDeletion
import tachiyomi.i18n.MR
import java.io.File
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

// KUN -->
/**
 * A failed SyncYomi request or answer. [statusCode] is the HTTP status when the server answered one;
 * `SyncManager` uses it to tell a permanent rejection (a force push that can never fit) from a
 * transient failure. File-level so the request-header builder below can raise the same error.
 */
internal class SyncYomiException(message: String?, val statusCode: Int? = null) : Exception(message)

/** The app name a sync request identifies itself with. */
// KNS --> this fork is published as Komikku, not Komi-kun
internal const val SYNC_APP_NAME = "Komikku"
// KNS <--

/**
 * The headers of a SyncYomi v2 merge request: cursor, full flag, gzip body, pending deletion
 * tombstones and the fields this upload carries (omitted when null).
 */
internal fun mergeRequestHeaders(
    base: Headers.Builder,
    cursor: Long,
    full: Boolean,
    deletedCategories: Set<String> = emptySet(),
    deletedSourceCategories: Set<String> = emptySet(),
    knownFields: String? = null,
): Headers.Builder {
    val headers = base
        .add("X-Sync-Cursor", cursor.toString())
        .add("X-Sync-Full", full.toString())
        .add("Content-Encoding", "gzip")
    if (deletedCategories.isNotEmpty()) {
        headers.add("X-Sync-Deleted-Categories", deletedCategories.joinToString(","))
    }
    if (deletedSourceCategories.isNotEmpty()) {
        headers.add("X-Sync-Deleted-Source-Categories", deletedSourceCategories.joinToString(","))
    }
    knownFields?.let { headers.add("X-Sync-Known-Fields", it) }
    return headers
}

/** The version a sync request reports: the nightly's own version name already carries its build count. */
internal fun syncAppVersion(versionName: String): String = versionName

/**
 * The headers every SyncYomi request carries: the device identity, the app's name and version, and
 * the user's extra proxy headers while that switch is on.
 */
internal fun syncRequestHeaders(
    apiKey: String,
    deviceId: String,
    deviceName: String,
    appVersion: String,
    extraHeadersEnabled: Boolean = false,
    extraHeaders: String = "",
): Headers.Builder {
    val headers = try {
        Headers.Builder()
            .add("X-API-Token", apiKey)
            .add("X-Device-ID", deviceId)
            .add("X-Device-Name", deviceName)
            .add("X-App-Name", SYNC_APP_NAME)
            .add("X-App-Version", appVersion)
    } catch (e: IllegalArgumentException) {
        throw SyncYomiException(INVALID_SYNC_HEADER_MESSAGE)
    }
    if (!extraHeadersEnabled) return headers
    val pairs = try {
        extraHeaderPairs(extraHeaders)
    } catch (e: IllegalArgumentException) {
        throw SyncYomiException(e.message)
    }
    pairs.forEach { (name, value) ->
        try {
            headers.add(name, value)
        } catch (e: IllegalArgumentException) {
            throw SyncYomiException(INVALID_EXTRA_HEADER_MESSAGE)
        }
    }
    return headers
}
// KUN <--

// KUN -->
/**
 * The v2 upload transform of a staged payload, re-staged into [destination] one entry at a time
 * (the library is never materialized as a list): the reset history rows (`lastRead = 0`) are
 * dropped per entry — the removal already travels as an explicit `history` tombstone — and the
 * metadata's `syncItems` lose the items of the source categories this run also tombstones, so the
 * upload cannot revive them. Everything else in the metadata is preserved. [destination] is
 * deleted when the transform fails: the caller only uses it on success.
 */
internal suspend fun stageV2Upload(
    stagedInput: StagedBackup,
    submittedSourceCategories: Set<Long>,
    destination: File,
    protoBuf: ProtoBuf,
): StagedBackup {
    try {
        return StagedBackup.stageLocal(
            destination = destination,
            protoBuf = protoBuf,
            entries = stagedInput.entries().map { entry ->
                // The staged layer owns each decoded entry, so dropping the reset rows in
                // place is safe.
                dropTombstonedHistory(listOf(entry))
                entry
            },
            since = null,
            coalesceHitomi = false,
            metadataFor = { _, _ ->
                stagedInput.metadata.copy(
                    syncItems = withoutDeletedSourceCategories(
                        stagedInput.metadata.syncItems,
                        submittedSourceCategories,
                    ),
                )
            },
        )
    } catch (e: Throwable) {
        // A failed staging leaves the fresh destination behind: remove it.
        destination.delete()
        throw e
    }
}
// KUN <--

// KUN -->
// internal so the internal StagedBackup can appear in these signatures
internal class SyncYomiSyncService(
    context: Context,
    json: Json,
    syncPreferences: SyncPreferences,
    private val notifier: SyncNotifier,

    // KUN -->
    // Metro DI: the shared ProtoBuf singleton replaces the old `Injekt.get()` default.
    private val protoBuf: ProtoBuf = ProtoBuf,
    // The history tombstone queue is the `pending_history_deletion` table, so the deletions request
    // reads and clears it here rather than through a preference set.
    private val historyRepository: HistoryRepository,
    // KUN <--
) : SyncService(context, json, syncPreferences) {
// KUN <--

    // KMK -->
    companion object {
        private val client by lazy { OkHttpClient() }

        // SY -->
        // KUN -->
        // A dead server should be given up on quickly; a legitimate request should not.
        val CONNECT_TIMEOUT = 30.seconds
        // The SyncYomi server bounds one sync request at ten minutes. The client must not give up
        // before the server does: a slow merge aborted at 30 s leaves the delta unacknowledged and
        // the whole of it is re-sent on the next attempt.
        val SYNC_TIMEOUT = 10.minutes
        // Only the capabilities probe keeps a short budget: it is the single fixed-size call that
        // touches no store, so a hung server is detected at once instead of stalling sync start-up.
        // Every other v2 call can reach the item store (a merge, a full-library snapshot, and a
        // deletions page, which applies tombstones, runs a pending import and re-renders the whole
        // library), so they use `syncClient` below.
        val QUICK_TIMEOUT = 30.seconds
        // KUN <--
        // SY <--
    }
    // KMK <--

    @Serializable
    private data class SyncEvent(
        val event: SyncEventStatus,
        // SY -->
        @SerialName("device_id")
        val deviceId: String? = null,
        // SY <--
        @SerialName("device_name")
        val deviceName: String? = null,
        val message: String? = null,
    )

    @Serializable
    private enum class SyncEventStatus {
        SYNC_STARTED,
        SYNC_SUCCESS,
        SYNC_FAILED,
        SYNC_ERROR,
        SYNC_CANCELLED,
    }

    // SY -->
    // KUN -->
    // The deletion request types live at file level so the body builder is testable.
    // KUN <--
    // SY <--

    // SY -->
    /**
     * Protocol v1: download, merge locally, upload the merged library.
     */
    private suspend fun doSyncV1(syncData: SyncData): SyncResult {
        val (remoteData, etag) = pullSyncData()

        // KUN -->
        // Streaming merge: neither side's library is held in memory, the merged payload is staged.
        // A caller that still carries the local payload in memory has it staged for the merge and
        // the temp file is cleaned up by the merge.
        val finalSyncData = if (remoteData != null) {
            assert(etag.isNotEmpty()) { "ETag should never be empty if remote data is not null" }
            logcat(LogPriority.DEBUG, "SyncService") {
                "Try update remote data with ETag($etag)"
            }
            try {
                mergeStagedSyncData(
                    syncData,
                    SyncData(stagedBackup = remoteData),
                    newStagedFile("sync-v1-merged"),
                )
            } finally {
                // The pulled remote payload is spent once the merge has read it.
                remoteData.close()
            }
        } else {
            // init or overwrite remote data
            logcat(LogPriority.DEBUG) {
                "Try overwrite remote data with ETag($etag)"
            }
            SyncData(
                deviceId = syncData.deviceId,
                stagedBackup = syncData.stagedBackup ?: stagedPayloadOf(syncData),
            )
        }

        val success = try {
            pushSyncData(finalSyncData, etag)
        } catch (e: Throwable) {
            // The push threw: the payload this run staged is not a result, so close it — but
            // never the caller's own staged payload. Throwable, not Exception: an
            // OutOfMemoryError must not leak the temp file either.
            if (finalSyncData.stagedBackup !== syncData.stagedBackup) finalSyncData.stagedBackup?.close()
            throw e
        }
        // KUN <--

        if (success) {
            reportSyncEvent(SyncEventStatus.SYNC_SUCCESS)
        } else {
            reportSyncEvent(SyncEventStatus.SYNC_FAILED, "Failed to push sync data")
            // KMK -->
            // KUN -->
            // The push failed: close the payload this run staged — but never the caller's own.
            if (finalSyncData.stagedBackup !== syncData.stagedBackup) finalSyncData.stagedBackup?.close()
            return SyncResult(null, changed = false, protocolV2 = false)
            // KUN <--
            // KMK <--
        }

        // KUN -->
        // The merged (or echoed) staged payload is the result; a run with no remote payload only
        // pushed the local one back, so the caller can skip the restore.
        return SyncResult(
            backup = null,
            changed = remoteData != null,
            protocolV2 = false,
            stagedBackup = finalSyncData.stagedBackup,
            localEcho = remoteData == null,
        )
        // KUN <--
    }
    // SY <--

    // KNS -->
    private fun showSent(sent: Long, total: Long) {
        if (sent < total) {
            notifier.showStage(SyncStage.SENDING, percentOf(sent, total), 100)
        } else {
            // The server merges and renders the whole library before it answers
            notifier.showStage(SyncStage.WAITING)
        }
    }

    private fun percentOf(done: Long, total: Long): Int = if (total > 0) (done * 100 / total).toInt() else 0

    private val bytesPerMegabyte = 1024 * 1024
    // KNS <--

    // SY -->
    /**
     * Protocol v2: the server merges. We upload what changed since the last successful sync (or the whole
     * library when [full]) and restore whatever the server says we are missing. No local merge.
     */
    private suspend fun doSyncV2(
        syncData: SyncData,
        full: Boolean,
        itemsMode: Boolean,
        // KUN -->
        knownFields: String?,
        // KUN <--
    ): SyncResult {
        // KUN -->
        // The payload arrives either staged or in memory; a run with neither has nothing to merge.
        if (syncData.stagedBackup == null && syncData.backup == null) {
            return SyncResult(null, changed = false, protocolV2 = true)
        }
        // KUN <--
        val host = syncPreferences.clientHost.get()
        val apiKey = syncPreferences.clientAPIKey.get()

        // SY -->
        // KUN -->
        // The source category deletions submitted here are the ones whose items must not be uploaded
        // again in the same run, or the server would recreate the rows the tombstones remove.
        val submittedSourceCategories = if (itemsMode) {
            syncPreferences.pendingSourceCategoryDeletions().mapTo(mutableSetOf()) { it.uid }
        } else {
            emptySet()
        }
        // KUN <--
        submitDeletedItems(host, apiKey, sourceCategoriesAsItems = itemsMode)
        // SY <--

        // KUN -->
        // A history entry the user removed is a reset row (`read_at = NULL`). It already travels as
        // an explicit `history` tombstone above; sending the row as `lastRead = 0` as well would
        // lose the server's version-first history merge (0 is never newer) and the live entry would
        // be handed straight back. Only the v2 upload drops it: a manual backup, and the v1/Drive/
        // WebDAV paths that still express a removal that way, keep their rows.
        //
        // A staged payload drops the rows per entry while its upload file is staged below; an
        // in-memory payload drops them here before it is encoded.
        if (syncData.stagedBackup == null) {
            dropTombstonedHistory(syncData.backup!!.backupManga)
        }
        // KUN <--

        // KUN -->
        // A disabled category sync must not tombstone the server's categories: a force push uploads
        // the server's copy, and an ordinary sync does not manage them either. Report nothing as
        // sent (so the pending set survives) and leave it for a later categories-enabled sync.
        val pendingDeleted = if (syncPreferences.getSyncSettings().categories) {
            syncPreferences.pendingDeletedCategoryUids.get()
        } else {
            emptySet()
        }
        // KUN <--
        // KUN -->
        // Source category tombstones ride the same merge request as the library-category ones: the
        // legacy shape is the header, and a server that does not list the `items` capability only
        // knows that one.
        val pendingDeletedSourceCategories = if (
            syncPreferences.getSyncSettings().sourceCategories && !itemsMode
        ) {
            syncPreferences.pendingSourceCategoryUids()
        } else {
            emptySet()
        }
        // KUN <--
        // KUN -->
        val headersBuilder = mergeRequestHeaders(
            base = baseHeaders(apiKey),
            cursor = syncPreferences.syncCursor.get(),
            full = full,
            deletedCategories = pendingDeleted,
            deletedSourceCategories = pendingDeletedSourceCategories,
            knownFields = knownFields,
        )
        // KUN <--

        // KUN -->
        // The source category items this run also tombstones must not travel in the upload. A
        // staged payload is transformed into a bounded upload file (the history drop per entry,
        // the metadata syncItems filter) instead of copying the library; an in-memory payload is
        // transformed the way it always was.
        //
        // The upload payload this run staged — the transformed file; stageV2Upload never returns
        // the caller's own staged input — is closed on every exit: after a successful send, and on
        // any throw from the upload construction, the request construction or the send, so an
        // OutOfMemoryError mid-build leaks no temp file either.
        var uploadStaged: StagedBackup? = null
        // The wire file is created first: if its creation throws, nothing this run allocated exists
        // yet; from here on the catch below removes it — empty or partial — on any failure, while a
        // success keeps it for the answer staging below.
        val wireFile = newStagedFile("sync-v2-wire")
        val response = try {
            val uploadBody: BackupRequestBody
            val stagedInput = syncData.stagedBackup
            if (stagedInput != null) {
                val uploadFile = newStagedFile("sync-v2-upload")
                val transformed = stageV2Upload(stagedInput, submittedSourceCategories, uploadFile, protoBuf)
                uploadStaged = transformed
                uploadBody = BackupRequestBody(transformed, protoBuf, gzip = true, /* KNS --> */ ::showSent /* KNS <-- */)
            } else {
                val backup = syncData.backup!!
                val uploadBackup = backup.copy(
                    syncItems = withoutDeletedSourceCategories(backup.syncItems, submittedSourceCategories),
                )
                uploadBody = BackupRequestBody(uploadBackup, protoBuf, gzip = true)
            }
            val request = POST(
                url = "$host/api/sync/v2/merge",
                headers = headersBuilder.build(),
                body = uploadBody,
            )

            // The merge lets the server's whole ten-minute budget run: any call where the server may
            // import or render the library gets this budget (merge, snapshot, deletions).
            //
            // Sent once and never retried. The merge is the one request the server applies on receipt, and
            // a merge it applied but did not answer cannot be told apart from one it never applied, so a
            // replay would merge the same cursor a second time; the next run retries it instead.
            //
            // The answer is a whole-library payload: it is streamed to the wire file under the cap and
            // staged from there, never decoded into memory whole.
            syncHttp.sendOnceToFile(request, wireFile, bodyLimitBytes = MAX_SYNC_WIRE_BYTES) { read, total ->
                // KNS -->
                if (total > 0) {
                    notifier.showStage(SyncStage.DOWNLOADING, percentOf(read, total), 100)
                } else {
                    notifier.showStage(SyncStage.DOWNLOADING, (read / bytesPerMegabyte).toInt())
                }
                // KNS <--
            }
        } catch (e: Throwable) {
            // Any failure — the upload or request construction, or the send itself — leaves the wire
            // file (empty or partial) behind: remove it, then propagate. Throwable, not Exception:
            // an OutOfMemoryError must not leak it either.
            wireFile.delete()
            throw e
        } finally {
            // Any exit — a successful send or any throw above — spends the upload payload this run
            // staged, so close it. uploadStaged only ever holds this run's transformed file
            // (stageV2Upload never returns the caller's own staged input), so the caller's payload
            // is never closed here.
            uploadStaged?.close()
        }
        // KUN <--

        if (!response.isSuccessful) {
            // KUN -->
            // A failed answer never writes the wire file, but this run created the destination for
            // it: delete it so a failed merge leaves no stray file behind.
            wireFile.delete()
            // KUN <--
            logcat(LogPriority.ERROR) { "SyncError (${response.code}): ${response.text()}" }
            reportSyncEvent(SyncEventStatus.SYNC_FAILED, "Server answered ${response.code}")
            // KUN -->
            throw SyncYomiException("Failed to sync: ${response.code} ${response.text()}", statusCode = response.code)
            // KUN <--
        }

        // KUN -->
        // Parse the answer's headers before staging: a merge answer without its cursor is a final
        // error, and the wire file is this run's to clean up before staging starts.
        val cursor = response.headers["X-Sync-Cursor"]?.toLongOrNull()
            ?: run {
                wireFile.delete()
                throw SyncYomiException("Missing X-Sync-Cursor")
            }
        val changed = response.headers["X-Sync-Changed"]?.toBoolean() ?: true
        val fullRequested = response.headers["X-Sync-Full-Requested"]?.toBoolean() ?: false

        // Stage the wire answer (gzip or plain) into the payload the caller restores from.
        val remoteFile = try {
            newStagedFile("sync-v2-remote")
        } catch (e: Throwable) {
            // Creating the destination failed: the wire file this run downloaded is spent, so
            // delete it instead of leaking it, then propagate (an OutOfMemoryError included).
            wireFile.delete()
            throw e
        }
        // KNS -->
        notifier.showStage(SyncStage.READING)
        // KNS <--
        val remoteStaged = try {
            StagedBackup.fromWireFile(wireFile, remoteFile, protoBuf)
        } catch (e: Throwable) {
            // A failed staging leaves the fresh destination behind: remove it. Throwable, not
            // Exception: an OutOfMemoryError must not leak the temp files either.
            remoteFile.delete()
            throw e
        } finally {
            wireFile.delete()
        }

        // Defer committing the cursor, clearing pending deletions and moving `lastFullSync` until the
        // restore actually succeeds in SyncManager. A merge alone is not a completed full sync.
        logcat(LogPriority.DEBUG) { "SyncYomi v2 merge done: cursor=$cursor changed=$changed fullRequested=$fullRequested" }

        try {
            reportSyncEvent(SyncEventStatus.SYNC_SUCCESS)
            return SyncResult(
                backup = null,
                changed = changed,
                protocolV2 = true,
                cursor = cursor,
                pendingDeletedCategories = pendingDeleted,
                // KUN -->
                pendingDeletedSourceCategories = pendingDeletedSourceCategories,
                // KUN <--
                fullSyncRequested = fullRequested,
                stagedBackup = remoteStaged,
            )
        } catch (e: Throwable) {
            // KUN -->
            // From here on the staged payload is this run's result: if reporting or building the
            // result throws, close it instead of leaking the temp file. Throwable, not Exception:
            // an OutOfMemoryError must not leak it either.
            remoteStaged.close()
            throw e
            // KUN <--
        }
        // KUN <--
    }

    /**
     * A full library is needed on the first sync, when the server asks for it, and once a week as a
     * safety net.
     */
    override suspend fun needsFullSync(): Boolean {
        if (!supportsV2()) return true
        // KUN -->
        // A weekly net instead of a daily one (ported from TachiyomiSY #1708): a full upload costs a
        // whole library per request, so repeating it every day costs more than the net is worth.
        // KUN <--
        return fullSyncDue(
            cursor = syncPreferences.syncCursor.get(),
            fullRequested = syncPreferences.fullSyncRequested.get(),
            lastFullSyncMillis = syncPreferences.lastFullSync.get(),
            // A device that has never settled a sync has no settings record, so it must first adopt
            // the server's settings (a delta does not carry them).
            settingsRecorded = syncPreferences.syncedSettings()
                .fingerprintsFor(syncPreferences.getSyncSettings().settingsCoverage()) != null,
            now = Clock.System.now(),
        )
    }

    /**
     * Probes the server for protocol v2 support (`GET /api/sync/v2/capabilities`). 200 means v2, 404
     * means an old server; anything else is a transient failure and is not cached.
     *
     * KUN -->
     * The probe lives in [CapabilityProbe], which caches the answer per host, refreshes it daily and
     * remembers whether the server lists sync items. [forceProbe] re-probes the current host for
     * explicit repair actions, so a server that was upgraded in place is detected without waiting for
     * the daily refresh.
     * KUN <--
     */
    suspend fun supportsV2(
        // KUN -->
        forceProbe: Boolean = false,
        // KUN <--
    ): Boolean = capabilityProbe.supportsV2(force = forceProbe)

    // KUN -->
    private val capabilityProbe by lazy { CapabilityProbe(syncPreferences, ::probeCapabilities) }

    private suspend fun probeCapabilities(): ServerCapabilities {
        val host = syncPreferences.clientHost.get()
        val request = GET(
            url = "$host/api/sync/v2/capabilities",
            headers = baseHeaders(syncPreferences.clientAPIKey.get()).build(),
        )
        // A probe is cheap and idempotent, so it is retried; a short budget detects a hung server
        // promptly instead of stalling the whole sync start-up for ten minutes.
        val response = syncHttp.send(request, callTimeout = QUICK_TIMEOUT, bodyLimit = BODY_LIMIT_BYTES)
        return when (response.code) {
            // KUN -->
            HttpStatus.SC_OK -> capabilitiesOf(response.text())
            // KUN <--
            HttpStatus.SC_NOT_FOUND -> ServerCapabilities(v2 = false, items = false)
            else -> throw SyncYomiException("Failed to probe server capabilities: ${response.code}", response.code)
        }
    }
    // KUN <--

    // KUN -->
    /**
     * A full copy of the server's library, used by a force push to keep the sections the user
     * disabled syncing (history, tracking, categories, custom info) instead of replacing them with
     * empty manga payloads.
     *
     * Null means "the server has nothing to preserve": either 404 (no state stored yet) or a 200
     * with a zero-byte body (an existing but empty `sync_state`, which is how an empty protobuf
     * encodes). `SyncManager` then decides whether that is safe: a never-synced device proceeds,
     * while a previously-synced one aborts. Any other failure throws.
     *
     * The payload is streamed to a wire file under the cap and staged from there: a full-library
     * snapshot is never decoded into memory whole.
     */
    suspend fun fetchSnapshot(): StagedBackup? {
        val host = syncPreferences.clientHost.get()
        val request = GET(
            url = "$host/api/sync/v2/snapshot",
            headers = baseHeaders(syncPreferences.clientAPIKey.get()).build(),
        )
        // A read of the server's state changes nothing there, so it may be retried.
        val wireFile = newStagedFile("sync-snapshot-wire")
        try {
            val response = syncHttp.sendToFile(request, wireFile, bodyLimitBytes = MAX_SYNC_WIRE_BYTES)
            if (response.code == HttpStatus.SC_NOT_FOUND) return null
            if (!response.isSuccessful) {
                throw SyncYomiException("Failed to fetch sync snapshot: ${response.code}")
            }
            // 404 and an empty protobuf mean the same thing to the caller: no stored data.
            if (wireFile.length() == 0L) return null
            return StagedBackup.fromWireFile(wireFile, newStagedFile("sync-snapshot"), protoBuf)
        } catch (e: Exception) {
            throw e
        } finally {
            // fromWireFile deletes the wire file on success; every other path owns it.
            wireFile.delete()
        }
    }
    // KUN <--

    private fun baseHeaders(apiKey: String): Headers.Builder = syncRequestHeaders(
        apiKey = apiKey,
        deviceId = syncPreferences.uniqueDeviceID(),
        deviceName = Build.MODEL,
        // KUN -->
        // The app names itself and its version on every request, so the server can tell which client
        // sent it and which builds a problem was seen on.
        appVersion = syncAppVersion(BuildConfig.VERSION_NAME),
        extraHeadersEnabled = syncPreferences.clientExtraHeadersEnabled.get(),
        extraHeaders = syncPreferences.clientExtraHeaders.get(),
        // KUN <--
    )
    // SY <--

    // SY -->
    // KUN -->
    // One client for the whole run, so the dispatcher and connection pool are shared by the requests
    // of one sync run instead of a fresh client (and pool) being built per call. `SyncManager` builds
    // a new service per run, so nothing is shared across runs. The retrying layer is in [SyncHttp];
    // the merge is sent through `sendOnce`, every idempotent request through `send`.
    private val syncHttp by lazy { RetryingHttp(buildSyncClient(CONNECT_TIMEOUT, SYNC_TIMEOUT)) }

    // The server this run belongs to: the pending tombstones were recorded for it, and a change while
    // a request is in flight must not have them cleared for a server that never received them.
    private val server = syncPreferences.syncServer()
    // KUN <--
    // SY <--

    // SY -->
    override suspend fun doSync(
        syncData: SyncData,
        full: Boolean,
        itemsMode: Boolean,
        // KUN -->
        knownFields: String?,
        // KUN <--
    ): SyncResult {
        reportSyncEvent(SyncEventStatus.SYNC_STARTED)

        var v2 = false
        try {
            v2 = supportsV2()
            return if (v2) {
                doSyncV2(
                    syncData,
                    full,
                    itemsMode,
                    // KUN -->
                    knownFields,
                    // KUN <--
                )
            } else {
                doSyncV1(syncData)
            }
        } catch (e: Exception) {
            if (e is CancellationException) {
                reportSyncEvent(SyncEventStatus.SYNC_CANCELLED, e.message)
                throw e
            }
            // KNS --> Keep the causal exception in diagnostics instead of logging its message alone.
            logcat(LogPriority.ERROR, e) { "Error syncing" }
            // KNS <--
            notifier.showSyncError(e.message)
            reportSyncEvent(SyncEventStatus.SYNC_ERROR, e.message)
            // KUN -->
            return SyncResult(
                null,
                changed = false,
                protocolV2 = v2,
                failureStatus = (e as? SyncYomiException)?.statusCode,
                // The cause travels so the worker can tell a connectivity failure from a final one.
                failure = e,
            )
            // KUN <--
        } catch (e: OutOfMemoryError) {
            logcat(LogPriority.ERROR) { "Out of memory while syncing" }
            notifier.showSyncError("Not enough memory to sync this library")
            reportSyncEvent(SyncEventStatus.SYNC_ERROR, "OutOfMemoryError")
            // KUN -->
            // A forced full upload that runs out of memory will do it again; a later delta may fit.
            return SyncResult(null, changed = false, protocolV2 = v2, permanentFailure = true, failure = e)
            // KUN <--
        }
    }
    // SY <--

    // KUN -->
    /**
     * The remote v1 payload as a staged file, or null when the server has nothing (or invalid) to
     * merge with. The wire body is streamed to a temp file under the cap and staged from there;
     * neither the whole payload nor an uncapped error body is ever read into memory.
     */
    private suspend fun pullSyncData(): Pair<StagedBackup?, String> {
        val host = syncPreferences.clientHost.get()
        val apiKey = syncPreferences.clientAPIKey.get()
        val downloadUrl = "$host/api/sync/content"

        val headersBuilder = baseHeaders(apiKey)
        val lastETag = syncPreferences.lastSyncEtag.get()
        if (lastETag != "") {
            headersBuilder.add("If-None-Match", lastETag)
        }
        val headers = headersBuilder.build()

        val downloadRequest = GET(
            url = downloadUrl,
            headers = headers,
        )

        client.newCall(downloadRequest).await().use { response ->
            if (response.code == HttpStatus.SC_NOT_MODIFIED) {
                // not modified
                assert(lastETag.isNotEmpty())
                logcat(LogPriority.INFO) {
                    "Remote server not modified"
                }
                return Pair(null, lastETag)
            } else if (response.code == HttpStatus.SC_NOT_FOUND) {
                // maybe got deleted from remote
                return Pair(null, "")
            }

            if (response.isSuccessful) {
                val newETag = response.headers["ETag"]
                    .takeIf { it?.isNotEmpty() == true } ?: throw SyncYomiException("Missing ETag")

                val wireFile = newStagedFile("sync-v1-wire")
                // Stream the wire payload to disk first: a transport, disk or cap failure
                // propagates out of pullSyncData, because a half-downloaded or oversized payload
                // must never be reported as "the remote has nothing to merge with" — doSyncV1
                // would then overwrite the remote with the local library. Only the decode of a
                // fully downloaded payload can mean "invalid content".
                try {
                    writeResponseBodyToFile(response, wireFile, MAX_SYNC_WIRE_BYTES)
                } catch (e: Throwable) {
                    wireFile.delete()
                    throw e
                }
                val remoteFile = try {
                    newStagedFile("sync-v1-remote")
                } catch (e: Throwable) {
                    // A failed temp creation propagates like the stream did; the wire file dies with it.
                    wireFile.delete()
                    throw e
                }
                try {
                    val staged = StagedBackup.fromWireFile(wireFile, remoteFile, protoBuf)
                    return Pair(staged, newETag)
                } catch (e: InvalidStagedBackupException) {
                    // Only invalid remote content means "the remote has nothing to merge with", so
                    // the run may overwrite it. Every other failure — a cap over, a transport or
                    // disk error, an OutOfMemoryError — propagates instead: reporting those as
                    // "nothing" would let doSyncV1 overwrite the remote with the local library on
                    // the strength of a download that never produced valid content.
                    remoteFile.delete()
                    logcat(LogPriority.INFO) {
                        "Bad content responsed from server"
                    }
                    return Pair(null, "")
                } catch (e: Throwable) {
                    remoteFile.delete()
                    throw e
                } finally {
                    // fromWireFile deletes the wire file on success; every other path owns it.
                    wireFile.delete()
                }
            } else {
                // KUN -->
                // Only the capped preview of the error body is read, never the whole body.
                val responseBody = response.peekBody(BODY_LIMIT_BYTES).string()
                // KUN <--
                notifier.showSyncError("Failed to download sync data: $responseBody")
                logcat(LogPriority.ERROR) { "SyncError: $responseBody" }
                throw SyncYomiException("Failed to download sync data: $responseBody")
            }
        }
    }
    // KUN <--

    /**
     * Return true if update success
     */
    // KUN -->
    private suspend fun pushSyncData(finalSyncData: SyncData, eTag: String): Boolean {
        val staged = finalSyncData.stagedBackup ?: return true

        val host = syncPreferences.clientHost.get()
        val apiKey = syncPreferences.clientAPIKey.get()
        val uploadUrl = "$host/api/sync/content"

        val headersBuilder = baseHeaders(apiKey).add("Content-Encoding", "gzip")
        if (eTag.isNotEmpty()) {
            headersBuilder.add("If-Match", eTag)
        }
        val headers = headersBuilder.build()

        // SY -->
        // KUN -->
        // The staged file streams as the request body; its raw bytes are exactly this body's
        // encoding. An empty payload (no entries, no metadata) is refused like before.
        val body = BackupRequestBody(staged, protoBuf, gzip = true)
        if (body.isEmpty) {
            throw IllegalStateException(context.stringResource(MR.strings.empty_backup_error))
        }
        // KUN <--
        // SY <--

        val uploadRequest = PUT(
            url = uploadUrl,
            headers = headers,
            body = body,
        )

        client.newCall(uploadRequest).await()
            // KMK -->
            .use { response ->
                // KMK <--
                if (response.isSuccessful) {
                    val newETag = response.headers["ETag"]
                        .takeIf { it?.isNotEmpty() == true } ?: throw SyncYomiException("Missing ETag")
                    syncPreferences.lastSyncEtag.set(newETag)
                    logcat(LogPriority.DEBUG) { "SyncYomi sync completed" }
                    return true
                } else if (response.code == HttpStatus.SC_PRECONDITION_FAILED) {
                    // other clients updated remote data, will try next time
                    logcat(LogPriority.DEBUG) { "SyncYomi sync failed with 412" }
                    return false
                } else {
                    // KUN -->
                    // Only the capped preview of the error body is read, never the whole body.
                    val responseBody = response.peekBody(BODY_LIMIT_BYTES).string()
                    // KUN <--
                    notifier.showSyncError("Failed to upload sync data: $responseBody")
                    logcat(LogPriority.ERROR) { "SyncError: $responseBody" }
                    return false
                }
            }
    }
    // KUN <--

    private suspend fun reportSyncEvent(event: SyncEventStatus, message: String? = null) {
        withContext(NonCancellable) {
            try {
                val host = syncPreferences.clientHost.get()
                val apiKey = syncPreferences.clientAPIKey.get()
                val url = "$host/api/sync/event"

                val headers = baseHeaders(apiKey).build()

                val bodyObj = SyncEvent(
                    event = event,
                    // SY -->
                    deviceId = syncPreferences.uniqueDeviceID(),
                    // SY <--
                    deviceName = Build.MODEL,
                    message = message,
                )

                val jsonBody = json.encodeToString(SyncEvent.serializer(), bodyObj)
                val requestBody = jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType())

                val request = POST(
                    url = url,
                    headers = headers,
                    body = requestBody,
                )

                client.newCall(request).await().close()
                // KUN -->
                // Best-effort reporting inside the NonCancellable context above: even an Error
                // must not escape it. An Error thrown here would otherwise unwind a caller that
                // had already merged its payload — doSync's error paths know nothing about that
                // staged file and would leave it unclosed — instead of letting the run return
                // its result. Throwable, not Exception.
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR) { "Failed to report sync event: ${e.message}" }
            }
            // KUN <--
        }
    }

    // KUN -->
    /**
     * Reports the chapter and history entries a source or the user dropped, and the manga deleted
     * locally, to the v2 deletions endpoint before the merge, so the server tombstones them.
     *
     * Keys are cleared only on a 2xx, so an older server without the route (404) loses nothing and
     * they go out once it is upgraded. Chapter keys are also honoured by the legacy request shape;
     * manga and history keys are only cleared once the response reports `applied`, because a server
     * that predates the `items` shape ignores them while still answering 200.
     *
     * The history tombstones come from the database (`pending_history_deletion`) and go out in pages
     * of [HISTORY_DELETION_BATCH], so "clear all history" never builds one unbounded request. Each
     * page is cleared only on its own confirmation; a server that answers without applying the
     * `items` shape ends the run, since it would ignore every later page too, and the queue is left
     * for the next sync. A history entry also carries when the user removed it (`at`, Unix seconds),
     * so the server does not have to stamp the deletion at receipt.
     */
    // KUN <--
    // SY -->
    private suspend fun submitDeletedItems(host: String, apiKey: String, sourceCategoriesAsItems: Boolean) {
        // KUN -->
        // A sync whose server changed before it got here has nothing to delete on the new one, and the
        // queue was already dropped by the change itself.
        if (!isStillOnServer()) {
            logcat(LogPriority.DEBUG) { "SyncYomi v2 deletions not sent: the sync server changed" }
            return
        }
        val syncSettings = syncPreferences.getSyncSettings()
        // A device that does not sync a section does not manage the server's rows for it either, so
        // that section's tombstones stay pending instead of deleting what it never uploaded.
        val historiesEnabled = syncSettings.history
        // Each carries the row's own modification time where this device knows it, so a peer can
        // tell the removal from a copy it modified afterwards; one queued by an older build has no
        // time and is sent as it is.
        val mangas = if (syncSettings.libraryEntries) {
            syncPreferences.pendingMangaDeletions()
        } else {
            emptyList()
        }
        // KUN <--
        // KUN -->
        // Queued chapter tombstones keep their raw key; a timed entry carries its action time to
        // the server, while an untimed legacy entry is sent without `at`.
        val chapters = syncPreferences.pendingChapterDeletions()
        // KUN <--
        // KUN -->
        // Source category deletions only have the `items` shape; a server that does not list the
        // capability is sent them through the merge header instead, so they are left pending here.
        val sourceCategories = if (sourceCategoriesAsItems && syncSettings.sourceCategories) {
            syncPreferences.pendingSourceCategoryDeletions()
        } else {
            emptyList()
        }
        val nowSeconds = Clock.System.now().epochSeconds
        // KUN <--

        // KUN -->
        // The chapter, manga and source category keys ride on the first request, since they have no
        // cursor: they are a set that is either acknowledged or not. The history queue is paged by id.
        var firstBatch = true
        var afterId = 0L
        while (true) {
            val historyRows = if (historiesEnabled) {
                historyRepository.getPendingHistoryDeletions(HISTORY_DELETION_BATCH, afterId)
            } else {
                emptyList()
            }
            val batchChapters = if (firstBatch) chapters else emptyList()
            val batchMangas = if (firstBatch) mangas else emptyList()
            val batchSourceCategories = if (firstBatch) sourceCategories else emptyList()
            if (historyRows.isEmpty() && batchChapters.isEmpty() && batchMangas.isEmpty() &&
                batchSourceCategories.isEmpty()
            ) {
                return
            }

            val tombstones = historyTombstones(historyRows)
            val historyKeys = tombstones.map { it.key }
            val responseBody = postDeletions(
                host,
                apiKey,
                batchChapters,
                batchMangas,
                tombstones,
                batchSourceCategories,
                nowSeconds,
            )
                // A transport failure or a non-2xx status: nothing was confirmed, so every key of
                // this and every later batch stays pending for the next run.
                ?: return
            // The server changed while the request was in flight: the queue no longer belongs to it,
            // so nothing is cleared here.
            if (!isStillOnServer()) return
            // Only the keys actually sent: one recorded while the request was in flight stays
            // pending for the next run. A pre-#335 server answers 200 and ignores `items`, so the
            // kinds that have no legacy shape are only cleared when the response says it applied
            // them.
            val acknowledged = acknowledgedDeletions(
                responseBody,
                batchChapters.map { it.key },
                batchMangas.map { it.key },
                historyKeys,
                batchSourceCategories.map { it.uid.toString() },
            )
            syncPreferences.forgetDeletedChapters(acknowledged.chapters)
            if (acknowledged.mangas.isNotEmpty()) syncPreferences.forgetDeletedManga(acknowledged.mangas)
            // KUN -->
            if (acknowledged.sourceCategories.isNotEmpty()) {
                syncPreferences.forgetDeletedSourceCategories(acknowledged.sourceCategories)
            }
            // KUN <--
            if (batchMangas.isNotEmpty() && acknowledged.mangas.isEmpty()) {
                logcat(LogPriority.DEBUG) {
                    "SyncYomi v2 deletions: manga tombstones stay pending, " +
                        "the server did not report `applied`"
                }
            }
            // The rows this page may drop: all of them once the server accounted for the whole
            // request, none while it did not.
            val rowsToClear = historyRowsToClear(historyRows, acknowledged)
            if (historyKeys.isNotEmpty() && rowsToClear.isEmpty()) {
                // A server that did not report `applied` ignored every `items` entry, not just this
                // page, so the rest of the queue cannot be applied in this run either: keep it
                // queued for the next sync instead of spending one request per page on a server
                // that answers without applying anything.
                logcat(LogPriority.DEBUG) {
                    "SyncYomi v2 deletions: ${historyKeys.size} history tombstones stay pending, " +
                        "the server did not report `applied`"
                }
                return
            }
            // The tombstones have been delivered, so their queue rows go: there is nothing left to
            // restore or to send again, while the removals themselves stand.
            if (rowsToClear.isNotEmpty()) {
                historyRepository.clearPendingHistoryDeletion(rowsToClear.map { it.id })
            }
            logcat(LogPriority.DEBUG) {
                "SyncYomi v2 deletions applied: ${batchChapters.size} chapters, " +
                    "${historyKeys.size} history, ${batchMangas.size} manga"
            }

            // Nothing further to page through.
            if (historyRows.isEmpty()) return
            firstBatch = false
            afterId = historyRows.last().id
        }
    }

    /** Whether this run still targets the server it started with. */
    private fun isStillOnServer(): Boolean = syncPreferences.syncServer() == server

    /**
     * Sends one deletions request. Returns the 2xx response body, or null when the answer is not a
     * confirmation (transport failure or a non-2xx status).
     */
    private suspend fun postDeletions(
        host: String,
        apiKey: String,
        chapters: Collection<PendingChapterDeletion>,
        mangas: Collection<PendingMangaDeletion>,
        histories: List<HistoryTombstone>,
        sourceCategories: Collection<PendingSourceCategoryDeletion> = emptyList(),
        nowSeconds: Long = 0,
    ): String? {
        val request = POST(
            url = "$host/api/sync/v2/deletions",
            headers = baseHeaders(apiKey).build(),
            body = json
                .encodeToString(
                    DeletionRequest.serializer(),
                    DeletionRequest(
                        items = deletionItems(chapters, mangas, histories, sourceCategories, nowSeconds),
                        // An older server only reads the legacy shape; it merges and dedupes both.
                        deletedChapters = chapters.map { it.key },
                    ),
                )
                .toRequestBody("application/json; charset=utf-8".toMediaType()),
        )

        val answer = try {
            // Not a cheap call: the server applies these tombstones, runs any pending legacy import
            // and, if any of them applies, re-renders the whole library inside this request, so it
            // shares the merge's ten-minute budget. It is safe to retry: every entry carries its own
            // key, and the server dedupes a key it already tombstoned. The pending keys are cleared
            // only on the confirmation below, so a lost answer costs nothing but a resend.
            syncHttp.send(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN) { "SyncYomi v2 deletions not sent: ${e.message}" }
            return null
        }
        // The body is read, not just the status: a server that ignores `items` still answers 200.
        // An unreadable body is not a confirmation either, so a failure here keeps every key pending
        // for the next run instead of aborting the sync.
        if (!answer.isSuccessful) {
            logcat(LogPriority.WARN) { "SyncYomi v2 deletions not applied: ${answer.code}" }
            return null
        }
        return answer.text()
    }
    // KUN <--
    // SY <--
}

// KUN -->
internal const val INVALID_SYNC_HEADER_MESSAGE =
    "The sync API key or the device name has a character that cannot be sent. Enter the API key again."
internal const val INVALID_EXTRA_HEADER_MESSAGE =
    "An extra sync header is not a valid \"Name: value\" pair. Check the extra headers in the sync settings."

internal fun clientHeaderMessage(name: String): String =
    "The extra sync header \"$name\" is one the app sends itself. " +
        "Remove it from the extra headers in the sync settings."

/** Headers the client sets itself; an extra header with one of these names would be sent twice. */
private val CLIENT_HEADER_NAMES = setOf(
    "X-API-Token",
    "X-Device-ID",
    "X-Device-Name",
    "X-App-Name",
    "X-App-Version",
    "Content-Encoding",
)
private const val CLIENT_HEADER_PREFIX = "X-Sync-"

/**
 * The name/value pairs of the comma-separated extra-headers setting.
 *
 * Each entry is `Name: value` and a value may not contain a comma, since the setting is one line.
 * Throws [IllegalArgumentException] with the message to show for a pair that cannot be sent, or one
 * that names a header the client sets itself. Ported from TachiyomiSY (jobobby04/TachiyomiSY#1711).
 */
internal fun extraHeaderPairs(raw: String): List<Pair<String, String>> {
    val pairs = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    return pairs.map { pair ->
        val separator = pair.indexOf(':')
        if (separator <= 0) throw IllegalArgumentException(INVALID_EXTRA_HEADER_MESSAGE)
        val name = pair.substring(0, separator).trim()
        val value = pair.substring(separator + 1).trim()
        val isClientHeader = CLIENT_HEADER_NAMES.any { it.equals(name, ignoreCase = true) } ||
            name.startsWith(CLIENT_HEADER_PREFIX, ignoreCase = true)
        if (name.isEmpty() || isClientHeader) {
            throw IllegalArgumentException(if (isClientHeader) clientHeaderMessage(name) else INVALID_EXTRA_HEADER_MESSAGE)
        }
        // Let OkHttp's own header validation decide what can be sent, so the parser refuses exactly
        // what the request builder would refuse, with the message the settings screen can show.
        try {
            Headers.Builder().add(name, value)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException(INVALID_EXTRA_HEADER_MESSAGE)
        }
        name to value
    }
}

/**
 * History tombstones per deletions request. The endpoint takes a list and "clear all history" can
 * queue a whole library, so the queue is sent in bounded pages: 500 keys is a few tens of kB of
 * JSON, small enough for any body limit the merge endpoint tolerates.
 */
internal const val HISTORY_DELETION_BATCH = 500

/**
 * One `history` tombstone: the key its chapter makes, plus the removal time in Unix seconds — null
 * when the row does not know it. The server compares it with the entry's own `modified_at`.
 */
internal data class HistoryTombstone(val key: String, val removedAtSeconds: Long?)

internal fun historyTombstones(rows: List<PendingHistoryDeletion>): List<HistoryTombstone> =
    rows.map {
        HistoryTombstone(
            key = chapterTombstoneKey(it.sourceId, it.mangaUrl, it.chapterUrl),
            removedAtSeconds = removedAtSeconds(it.removedAtMs),
        )
    }

/** The wire unit is Unix seconds; the column is milliseconds and 0 means unknown. */
internal fun removedAtSeconds(removedAtMs: Long): Long? = (removedAtMs / 1000).takeIf { it > 0 }

/**
 * The queued history entries a deletions page may drop: the whole page once the response accounts
 * for every entry of it, and none otherwise.
 *
 * The sets are compared by size rather than by emptiness: a row carries one key and the keys are
 * unique, so a page is covered exactly when the acknowledgement is as long as the page — a page the
 * server applied only in part is sent again next run instead of losing the tombstones it skipped.
 */
internal fun historyRowsToClear(
    rows: List<PendingHistoryDeletion>,
    acknowledged: AcknowledgedDeletions,
): List<PendingHistoryDeletion> =
    if (rows.isNotEmpty() && acknowledged.histories.size == rows.size) rows else emptyList()

/**
 * One entry of the SyncYomi v2 deletions request; [key] is a chapter or manga tombstone key and [at]
 * is the action time, which only a `history` entry has.
 *
 * `at` is omitted when null — for chapter and manga entries and for an untimed removal — rather than
 * defaulted to 0, so those request bodies stay byte-identical to the pre-time shape.
 */
@Serializable
internal data class DeletionItem(
    val kind: String,
    val key: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val at: Long? = null,
)

/**
 * The body of `POST /api/sync/v2/deletions`.
 *
 * [items] is the shape current servers read. [deletedChapters] is the legacy shape an older server
 * still understands; it carries the chapter keys only, and a server that reads both merges and
 * dedupes them. Sending both during the transition means an old server that 2xxes and ignores
 * `items` still applies the chapter tombstones before the client clears its queue.
 */
@Serializable
internal data class DeletionRequest(
    val items: List<DeletionItem> = emptyList(),
    val deletedChapters: List<String> = emptyList(),
)

// Chapters go first: a manga tombstone removes the row, so the server must see the chapter keys
// before it forgets the manga they belong to. History entries go with the chapters: they are keyed
// by a chapter too, and a manga tombstone takes them with it.
internal fun deletionItems(
    // KUN -->
    // Both the typed timed entries and raw keys are accepted, so older callers and tests that build
    // a request from bare chapter keys keep their two-field items.
    chapters: Collection<Any>,
    // KUN <--
    mangas: Collection<PendingMangaDeletion>,
    histories: List<HistoryTombstone> = emptyList(),
    // KUN -->
    sourceCategories: Collection<PendingSourceCategoryDeletion> = emptyList(),
    nowSeconds: Long = 0,
    // KUN <--
): List<DeletionItem> =
    // KUN -->
    chapters.mapNotNull { chapter ->
        when (chapter) {
            is PendingChapterDeletion ->
                DeletionItem("chapter", chapter.key, at = chapter.atSeconds?.takeIf { it > 0 })
            is String -> DeletionItem("chapter", chapter)
            else -> null
        }
    } +
        // KUN <--
        histories.map { DeletionItem("history", it.key, at = it.removedAtSeconds) } +
        // A queued deletion this device has no time for is sent without `at`, as before.
        mangas.map { DeletionItem("manga", it.key, at = it.atSeconds) } +
        // KUN -->
        // A source category deletion has no legacy shape; its `at` is the deletion time, stamped now
        // when the queued entry did not carry one.
        sourceCategories.map {
            DeletionItem(ITEM_KIND_SOURCE_CATEGORY, sourceCategoryItemKey(it.uid), it.atSeconds ?: nowSeconds)
        }
// KUN <--

/**
 * The body of a 2xx `POST /api/sync/v2/deletions`. It carries **counts, not keys**: `applied` counts
 * the entries the server actually changed and only exists on a server that reads the `items` shape;
 * an older one answers `{"acknowledged":n}` after processing the legacy `deletedChapters` list alone.
 * `acknowledged` counts the entries the server read, so a batch it deduplicated to no change
 * (`applied: 0`) still reports the full entry count.
 */
@Serializable
internal data class DeletionResponse(
    val acknowledged: Long = 0,
    val applied: Long? = null,
)

private val deletionResponseJson = Json { ignoreUnknownKeys = true }

/**
 * Whether the response confirms that the server processed **every** entry of a request that carried
 * [itemCount] items.
 *
 * The presence of `applied` only says the server understands the `items` shape; it says nothing
 * about how much of this request it processed, and a partially applied page (or one the server
 * deduplicated against entries it already held) must keep its tombstones. Because the body has no
 * per-key answer, the count is the only evidence available: every entry has to be accounted for,
 * either as a changed row (`applied`) or as a read one (`acknowledged`). A retry against entries the
 * server already tombstoned answers `applied: 0` with the full `acknowledged`, so it still clears.
 */
internal fun deletionResponseCoversEveryItem(body: String?, itemCount: Int): Boolean {
    if (body.isNullOrBlank() || itemCount <= 0) return false
    val response = try {
        deletionResponseJson.decodeFromString(DeletionResponse.serializer(), body)
    } catch (_: IllegalArgumentException) {
        // not JSON, or not the shape above: an older server, so no confirmation
        return false
    }
    // no `applied` at all: a server that only read the legacy `deletedChapters` list
    val applied = response.applied ?: return false
    return maxOf(response.acknowledged, applied) >= itemCount
}

/** The pending keys a 2xx deletions response lets this device forget. */
internal data class AcknowledgedDeletions(
    val chapters: Collection<String>,
    val mangas: Collection<String>,
    val histories: Collection<String>,
    // KUN -->
    val sourceCategories: Collection<String> = emptySet(),
    // KUN <--
)

/**
 * Splits the keys a deletions request carried into the ones the response acknowledged.
 *
 * Chapter keys are safe to clear on any server: the legacy `deletedChapters` shape is still honoured,
 * so even a server that ignores `items` applied them. Manga and history keys have no legacy shape
 * and no per-key answer either, so they are cleared only when the response accounts for every entry
 * of the request — a page the server applied only in part keeps them for the next run.
 */
internal fun acknowledgedDeletions(
    responseBody: String?,
    chapters: Collection<String>,
    mangas: Collection<String>,
    histories: Collection<String>,
    // KUN -->
    sourceCategories: Collection<String> = emptySet(),
    // KUN <--
): AcknowledgedDeletions {
    // the request carries exactly one item per key (the legacy chapter list repeats its own keys)
    val itemCount = chapters.size + mangas.size + histories.size + sourceCategories.size
    return if (deletionResponseCoversEveryItem(responseBody, itemCount)) {
        AcknowledgedDeletions(chapters, mangas, histories, sourceCategories)
    } else {
        AcknowledgedDeletions(chapters, emptySet(), emptySet(), emptySet())
    }
}
// KUN <--
