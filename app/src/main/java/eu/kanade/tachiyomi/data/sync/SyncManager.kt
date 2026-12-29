package eu.kanade.tachiyomi.data.sync

import android.content.Context
import android.net.Uri
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.filterAppPreferencesBySections
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSyncItem
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreWorker
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.sync.drive.DriveBusyException
import eu.kanade.tachiyomi.data.sync.drive.DriveLibrary
import eu.kanade.tachiyomi.data.sync.drive.DriveLogEntry
import eu.kanade.tachiyomi.data.sync.drive.DriveMergeCounts
import eu.kanade.tachiyomi.data.sync.drive.DriveSyncResult
import eu.kanade.tachiyomi.data.sync.drive.DriveVault
import eu.kanade.tachiyomi.data.sync.drive.generation
import eu.kanade.tachiyomi.data.sync.drive.seq
import eu.kanade.tachiyomi.data.sync.service.DriveReplacement
import eu.kanade.tachiyomi.data.sync.service.GoogleDriveSyncService
import eu.kanade.tachiyomi.data.sync.service.SyncData
import eu.kanade.tachiyomi.data.sync.service.SyncResult
import eu.kanade.tachiyomi.data.sync.service.SyncYomiSyncService
import eu.kanade.tachiyomi.data.sync.service.WebDavSyncService
import eu.kanade.tachiyomi.data.sync.service.withUserMessage
import komikun.hitomi.HitomiIdentity
import komikun.sync.StagedBackup
import komikun.sync.TombstoneIdentity
import komikun.sync.applyForcePushVersionsToCategories
import komikun.sync.collectForcePushSections
import komikun.sync.transformForcePushUpload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.withIndex
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import logcat.LogPriority
import logcat.logcat
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.PruneCategoryReferences
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.repository.SavedSearchRepository
import tachiyomi.domain.source.repository.SourceCategoryRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.sync.repository.SyncRepository
import tachiyomi.i18n.kmk.KMR
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.Date
import java.util.UUID
import kotlin.time.Clock

/**
 * A manager to handle synchronization tasks in the app, such as updating
 * sync preferences and performing synchronization with a remote server.
 *
 * @property context The application context.
 */
class SyncManager(
    private val context: Context,
    private val syncRepository: SyncRepository,
    private val chapterRepository: ChapterRepository,
    private val historyRepository: HistoryRepository,
    private val categoryRepository: CategoryRepository,
    // KUN -->
    /** Raises the versions of manga holding a part whose sync setting was just turned on. */
    private val mangaRepository: MangaRepository,
    // KUN <--
    private val syncPreferences: SyncPreferences,
    private val getCategories: GetCategories,
    // KUN -->
    private val pruneCategoryReferences: PruneCategoryReferences,
    /** Owns the files and queued chapters of a manga row removed by a sync. */
    private val downloadManager: DownloadManager,
    private val sourceManager: SourceManager,
    /** Selected by a `saved_search` tombstone: one local row per name and source. */
    private val savedSearchRepository: SavedSearchRepository,
    /** SY source categories, restored and pruned alongside the library categories. */
    private val sourceCategoryRepository: SourceCategoryRepository,
    // KUN <--
    private val backupCreatorFactory: BackupCreator.Factory,
    private val notifier: SyncNotifier,
    restorer: MangaRestorer,
    // KUN -->
    /** Owns the queued tombstones as a whole; see [PendingTombstones]. */
    private val pendingTombstones: PendingTombstones,
    /** Applies the download rules to the chapters a sync changed; see [SyncChapterActions]. */
    private val chapterActions: SyncChapterActions,
    // KUN <--
    // KNS -->
    private val preSyncBackup: PreSyncBackup? = null,
    private val driveLibrary: DriveLibrary? = null,
    // KNS <--
    private var json: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    },
) {
    private val backupCreator: BackupCreator = backupCreatorFactory.create(isAutoBackup = false)
    private val mangaRestorer: MangaRestorer = restorer.also { it.isSync = true }

    enum class SyncService(val value: Int) {
        NONE(0),
        SYNCYOMI(1),
        GOOGLE_DRIVE(2),
        // KMK -->
        WEB_DAV(3),
        // KMK <--
        ;

        companion object {
            fun fromInt(value: Int) = entries.firstOrNull { it.value == value } ?: NONE
        }
    }

    /**
     * Syncs data with a sync service.
     *
     * This function retrieves local data (favorites, manga, extensions, and categories)
     * from the database using the BackupManager, then synchronizes the data with a sync service.
     *
     * KUN -->
     * @param forceFull one-shot request to upload the whole library even when the service would accept
     * a delta. No-op for services that always upload everything (Google Drive, WebDAV, v1).
     * @param forcePush one-shot SyncYomi v2 repair: raise this device's sync versions so its library,
     * chapters and read state win the version-first merge. It requires library entries and chapters.
     * Disabled manga-payload sections (history, tracking, custom info) and categories are copied from
     * the server snapshot into the upload so the forced payloads do not blank them. The raised
     * versions live only in the upload until the server accepts it; an interrupted run resumes on a
     * later sync through [SyncPreferences.forcePushPending].
     * KUN <--
     *
     * Returns whether the run completed, may be repeated, or failed for good; `SyncDataJob` retries
     * only a retryable automatic run.
     */
    suspend fun syncData(
        // KUN -->
        forceFull: Boolean = false,
        forcePush: Boolean = false,
        // KUN <--
    ): SyncOutcome {
        // SY -->
        // Epoch seconds. Everything modified before this instant is in this upload; the next delta starts here.
        val syncStart = Clock.System.now().epochSeconds
        // KNS --> the completion notification times the whole run, not only the local apply
        val syncStartedAtMs = System.currentTimeMillis()
        // KNS <--
        // SY <--

        // Reset isSyncing in case it was left over or failed syncing during restore.
        syncRepository.resetSyncing()

        // KUN -->
        // A force push interrupted after the server accepted it left this flag set. Resume it, so a
        // later ordinary sync cannot upload the bumped rows with empty disabled sections.
        val pendingForcePush = syncPreferences.forcePushPending.get()
        // KUN <--

        val syncOptions = syncPreferences.getSyncSettings()

        // Handle sync based on the selected service
        val syncService = when (val syncService = SyncService.fromInt(syncPreferences.syncService.get())) {
            SyncService.SYNCYOMI -> {
                SyncYomiSyncService(
                    context,
                    json,
                    syncPreferences,
                    notifier,
                    // KUN -->
                    historyRepository = historyRepository,
                    // KUN <--
                )
            }

            SyncService.GOOGLE_DRIVE -> {
                // KNS -->
                GoogleDriveSyncService(
                    context,
                    json,
                    syncPreferences,
                    historyRepository = historyRepository,
                    notifier = notifier,
                )
                // KNS <--
            }

            // KMK -->
            SyncService.WEB_DAV -> {
                WebDavSyncService(context, json, syncPreferences, notifier)
            }
            // KMK <--

            else -> {
                logcat(LogPriority.ERROR) { "Invalid sync service type: $syncService" }
                null
            }
        }

        // SY -->
        // Whether to upload the whole library or only what changed since the last successful sync (SyncYomi v2).
        // KUN -->
        // A force push is a SyncYomi v2-only repair: Drive/WebDAV always upload everything and v1
        // merges locally, so there is nothing to make authoritative there. Probe v2 even though
        // force push already implies a full upload; `needsFullSync()` alone would short-circuit.
        //
        // A pending force push is only meaningful for SyncYomi. On another service it is ignored for
        // this run but kept: a previous repair may already have written the database bump, and
        // clearing the marker would let an ordinary SyncYomi sync later upload those still-high
        // versions with empty disabled sections. Switching back to SyncYomi resumes the repair.
        val resumingForcePush = resumesPendingForcePush(
            pendingForcePush = pendingForcePush,
            isSyncYomi = syncService is SyncYomiSyncService,
        )
        if (resumingForcePush) {
            logcat(LogPriority.DEBUG) { "Resuming unfinished force push" }
        }
        val effectiveForcePush = forcePush || resumingForcePush
        var forcePushV2 = false
        val serviceNeedsFull = try {
            val service = syncService
            if (effectiveForcePush && service is SyncYomiSyncService) {
                forcePushV2 = service.supportsV2(forceProbe = true)
            }
            service?.needsFullSync() ?: true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e) { "Failed to probe sync server" }
            notifier.showSyncError(e.message)
            return outcomeOf(e)
        }
        // KNS --> Nothing in the library has been touched yet, and nothing will be without this file
        val driveService = syncService as? GoogleDriveSyncService
        val replacement = driveService?.replacement
        if (syncService != null && (syncPreferences.backupBeforeSync.get() || replacement != null)) {
            notifier.showStage(SyncStage.BACKING_UP)
            val backup = preSyncBackup?.create()
            driveService?.backup = backup
        }
        if (replacement != null) return replaceLibrary(driveService, replacement, syncOptions, syncStart, syncStartedAtMs)
        // KNS <--
        val full = forcePushV2 || shouldUploadFullLibrary(forceFull, serviceNeedsFull)
        // KUN -->
        // Whether a source category travels as a client-defined item this run: only a SyncYomi host
        // that merges for us and lists the items capability stores and echoes one back.
        val itemsMode = syncPreferences.syncsItems()
        // KUN <--

        // KUN -->
        // A tombstone queued for a SyncYomi configuration that no longer applies (another service
        // selected, history sync off, a host that is not v2) has no run that would send it, so it is
        // dropped rather than left to outlive the configuration that queued it. Only a *verdict* may
        // drop the queue, so this runs after the capability probe above: a host that has not answered
        // yet (a changed host, a fresh install) is UNKNOWN, and clearing there would discard a queue
        // that this run's probe may well turn out to deliver.
        pendingTombstones.dropHistoryNoServerCanReceive()
        // KUN <--

        // KUN -->
        // A force push is a SyncYomi v2-only repair, and it needs the library and chapters. Other
        // manga-payload sections may stay disabled: their server-side values are copied into the
        // upload below so the forced payloads do not replace them with empty data. An unresumable
        // pending force push keeps its flag and uploads nothing.
        if (effectiveForcePush && !forcePushV2) {
            notifier.showSyncError(context.stringResource(KMR.strings.pref_sync_force_push_requires_v2))
            return SyncOutcome.FAILED
        }
        if (forcePushV2 && !syncOptions.supportsForcePush) {
            notifier.showSyncError(context.stringResource(KMR.strings.pref_sync_force_push_requires_sections))
            return SyncOutcome.FAILED
        }
        // KUN <--

        // Shared by the in-memory upload bump and the database bump that server acceptance triggers.
        var forceVersion = 0L
        var forceModifiedAt = 0L
        // KUN <--

        // SY -->
        // KUN -->
        val mergesOnServer = syncPreferences.mergesOnServer()
        // KNS --> What a SyncYomi server once answered says nothing about Google Drive
        val serverKnownFieldKinds =
            if (mergesOnServer && driveService == null) syncPreferences.serverKnownFieldKinds.get() else emptySet()
        // KNS <--
        val serverFeatures = syncPreferences.serverFeatures.get()
        val uploadPlan = mangaUploadPlan(
            options = syncOptions,
            serverKinds = serverKnownFieldKinds,
        )
        val backupOptions = uploadPlan.backupOptions
        // A force push already carries every local row at its forced version and records the bump
        // only once the server accepts it, so the turned-on parts must not raise the database here:
        // that would stamp them outside the forced window. A successful force push records the parts
        // after acceptance instead; an abandoned one leaves the old record for the next sync to raise.
        // KNS --> The first sync that keeps track of the parts mustn't make a stale device outrank the others
        if (driveService != null && syncPreferences.syncedMangaParts() == null) {
            syncPreferences.setSyncedMangaParts(syncOptions.mangaPartsSynced())
        }
        // KNS <--
        if (mergesOnServer && !forcePushV2) raiseVersionsOfPartsTurnedOn(syncOptions)
        // KUN <--
        // SY <--

        val databaseManga = if (full) {
            getAllMangaThatNeedsSync()
        } else {
            getMangasModifiedSince(syncPreferences.lastPushedAt.get())
        }
        // SY <--

        // KUN -->
        // The settings this device holds, and what a merged upload may carry of them. Only a server
        // that merges for us gets the delta: Drive, WebDAV and SyncYomi v1 always upload everything,
        // since the merge there keeps the remote value anyway.
        val settingsAsDelta = mergesOnServer
        val settingsRecord = syncPreferences.syncedSettings()
        val settingsCoverage = syncOptions.settingsCoverage()
        val syncPinnedSources = syncOptions.syncPinnedSources
        // KUN <--

        // KUN -->
        // The resources of this run that outlive the block creating them. The finally closes
        // whichever were assigned; every close is idempotent, and a local echo aliases the upload.
        var uploadStaged: StagedBackup? = null
        var remoteStaged: StagedBackup? = null
        var coalescedRemote: StagedBackup? = null
        var restoreStaged: StagedBackup? = null
        var remoteSnapshot: StagedBackup? = null
        try {
            // KUN -->
            // The upload is staged, not held in memory: the backup creator's entry flow is streamed
            // into a temp file — Hitomi coalescing across the whole stream first, then the delta
            // filter, the old order — and the metadata Backup (everything but the entries) is built
            // when the stream ends, from the source ids the final entries carry.
            logcat(LogPriority.DEBUG) { "Begin create backup (full=$full)" }
            var uploadedCategories: SourceCategoryUpload? = null
            var uploadedSettings: SettingsItems? = null
            var uploadedSettingsDelta: SettingsUpload? = null
            val stagedUpload = StagedBackup.stageLocal(
                destination = File.createTempFile("sync-upload", ".proto"),
                protoBuf = ProtoBuf,
                // KNS -->
                entries = backupCreator.backupMangas(databaseManga, backupOptions)
                    .withIndex()
                    .map { (index, manga) ->
                        notifier.showStage(SyncStage.PREPARING, index + 1, databaseManga.size)
                        manga
                    }
                    // Every entry is collected, but the upload is still being written from them
                    .onCompletion { notifier.showStage(SyncStage.PACKING) },
                // KNS <--
                // The delta window: only a partial upload keeps the last push's boundary.
                since = if (full) null else syncPreferences.lastPushedAt.get(),
                coalesceHitomi = true,
                completeChapterList = false,
                metadataFor = { sourceIds, _ ->
                    // The source categories as the server will receive them (one item each, or the
                    // legacy field when the server does not list items) and what was sent, for the
                    // settlement.
                    val categoriesUpload = sourceCategoryUpload(
                        categories = backupCreator.backupSourceCategories(backupOptions),
                        itemsMode = itemsMode,
                        enabled = syncOptions.sourceCategories,
                        stored = syncPreferences.syncedItems(),
                        now = syncStart,
                        protoBuf = ProtoBuf,
                    )
                    val settings = settingsItems(
                        sourceIds,
                        backupOptions,
                        syncOptions,
                        forServerMerge = settingsAsDelta,
                    )
                    val settingsDelta = if (settingsAsDelta) {
                        settingsUpload(settings, settingsRecord.fingerprintsFor(settingsCoverage), ProtoBuf)
                    } else {
                        SettingsUpload(settings, emptyMap())
                    }
                    uploadedCategories = categoriesUpload
                    uploadedSettings = settings
                    uploadedSettingsDelta = settingsDelta
                    // KNS --> The merge on this device needs every setting, and is told which ones changed
                    val sentSettings = if (driveService != null) settings else settingsDelta.items
                    // KNS <--
                    // Only the settings that changed here, when the server merges the upload for
                    // us. The filter also keeps derived flags, unmapped category IDs, device-specific
                    // hardware and layout settings, and credentials out of the upload.
                    Backup(
                        backupCategories = backupCreator.backupCategories(backupOptions),
                        backupSources = sentSettings.sources,
                        backupPreferences = sentSettings.preferences,
                        backupSourcePreferences = sentSettings.sourcePreferences,
                        backupExtensionStores = sentSettings.extensionStores,
                        backupSavedSearches = sentSettings.savedSearches,
                        backupFeeds = backupCreator.backupFeeds(backupOptions),
                        backupSourceCategories = categoriesUpload.legacy,
                        syncItems = categoriesUpload.items,
                    )
                },
            )
            uploadStaged = stagedUpload
            var uploadMetadata = stagedUpload.metadata
            val sourceCategoriesUpload = requireNotNull(uploadedCategories)
            val localSettings = requireNotNull(uploadedSettings)
            val settingsUpload = requireNotNull(uploadedSettingsDelta)
            logcat(LogPriority.DEBUG) { "End create backup" }

            // Fetch the server's copy only once the upload snapshot is built, which keeps the window
            // between reading the server and sending the forced payload short. It is still fetched
            // before any DB mutation, so a failure can be retried without half a repair applied.
            if (forcePushV2 && syncOptions.forcePushNeedsSnapshot) {
                remoteSnapshot = try {
                    (syncService as SyncYomiSyncService).fetchSnapshot()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e) { "Failed to fetch snapshot for force push" }
                    notifier.showSyncError(e.message)
                    // A connectivity failure may succeed next run.
                    val outcome = outcomeOf(e)
                    return outcome
                }
            }

            // A 404 or empty snapshot means the server cannot tell us what to preserve. A brand-new
            // server has nothing to lose; an established one would be wiped by the forced payloads, so
            // fail closed instead of uploading.
            if (forcePushV2 && syncOptions.forcePushNeedsSnapshot && remoteSnapshot == null) {
                val hadRemoteSync = syncPreferences.syncCursor.get() != 0L ||
                    syncPreferences.lastFullSync.get() != 0L
                if (forcePushMissingSnapshotIsFatal(
                        needsSnapshot = syncOptions.forcePushNeedsSnapshot,
                        snapshotAvailable = false,
                        hadRemoteSync = hadRemoteSync,
                    )
                ) {
                    logcat(LogPriority.ERROR) { "Force push aborted: server snapshot unavailable" }
                    notifier.showSyncError(
                        context.stringResource(KMR.strings.pref_sync_force_push_snapshot_unavailable),
                    )
                    return SyncOutcome.FAILED
                }
            }

            // A forced payload replaces every manga field, so put the server's copy back for
            // sections the user deliberately does not sync, and raise the versions in the upload
            // only. The database is bumped once the server accepts it, so an interrupted run cannot
            // leave epoch versions behind for an ordinary sync to upload with empty disabled
            // sections. The transform streams the staged upload one entry at a time: neither the
            // local library nor the remote snapshot is ever held whole.
            var currentUpload = stagedUpload
            if (forcePushV2) {
                forceVersion = Clock.System.now().toEpochMilliseconds()
                forceModifiedAt = (syncStart - 1).coerceAtLeast(0)
                val forceFavoriteAt = Clock.System.now().epochSeconds
                // The categories the upload carries: the server's copy when this device does not
                // sync categories and the snapshot is there to preserve it, otherwise the local
                // ones. Categories are raised only when they sync; an upload carrying the server's
                // copy must not outrank the server's own version.
                val baseCategories = if (remoteSnapshot != null && !syncOptions.categories) {
                    remoteSnapshot.metadata.backupCategories
                } else {
                    uploadMetadata.backupCategories
                }
                val finalCategories = applyForcePushVersionsToCategories(
                    categories = baseCategories,
                    forceVersion = forceVersion,
                    forceModifiedAt = forceModifiedAt,
                    bumpCategories = syncOptions.categories,
                )
                var coalescedSnapshot: StagedBackup? = null
                try {
                    // The preserved sections are collected from the coalesced snapshot: duplicate
                    // Hitomi entries must merge before they can match a local entry.
                    val preserved = if (remoteSnapshot != null) {
                        val coalesced = remoteSnapshot.coalesceTo(
                            File.createTempFile("sync-force-push-snapshot", ".proto"),
                            ProtoBuf,
                            completeChapterList = false,
                        )
                        coalescedSnapshot = coalesced
                        collectForcePushSections(coalesced, syncOptions)
                    } else {
                        // A brand-new server has no sections to preserve; the transform still
                        // normalizes the identities and raises the versions.
                        emptyMap()
                    }
                    val transformed = transformForcePushUpload(
                        local = currentUpload,
                        destination = File.createTempFile("sync-force-push-upload", ".proto"),
                        protoBuf = ProtoBuf,
                        preserved = preserved,
                        settings = syncOptions,
                        forceVersion = forceVersion,
                        forceModifiedAt = forceModifiedAt,
                        forceFavoriteAt = forceFavoriteAt,
                        metadata = uploadMetadata.copy(backupCategories = finalCategories),
                    )
                    // The transformed file replaces the staged upload.
                    currentUpload.close()
                    currentUpload = transformed
                    uploadStaged = transformed
                    uploadMetadata = transformed.metadata
                } finally {
                    // The snapshot itself is closed by the run's finally below.
                    coalescedSnapshot?.close()
                }
            }
            // KUN <--

            // Create the SyncData object
            // KUN -->
            // What every success exit records for the merged settings; see [SettingsSettlement].
            val settingsSettlement = SettingsSettlement(
                asDelta = settingsAsDelta,
                record = settingsRecord,
                coverage = settingsCoverage,
                upload = settingsUpload,
                localBefore = localSettings,
                syncOptions = syncOptions,
                backupOptions = backupOptions,
            )

            // The staged upload, streamed one entry at a time.
            val syncData = SyncData(
                deviceId = syncPreferences.uniqueDeviceID(),
                stagedBackup = currentUpload,
                // KNS -->
                changedSettings = settingsUpload.sent.keys,
                // KNS <--
            )
            // KUN <--

            // KUN -->
            // A category that is live locally again must not be tombstoned on the server. This has to
            // run before the sync sends its pending tombstones.
            syncPreferences.forgetDeletedCategory(getCategories.await().map { it.uid })
            // KUN <--

            // KUN -->
            // A manga or chapter that is live locally again must not be tombstoned on the server. A
            // queued raw and canonical Hitomi tombstone for a live row is cancelled here; deleted rows
            // are not live and stay queued. This covers every non-source re-add path (restore, import,
            // direct insert) as well as source updates. It runs at the old pre-send point after the
            // backup/snapshot/force-push sections and forget-processing, directly before the sync
            // sends its pending tombstones, so a row re-added while the upload snapshot was built is
            // still cancelled.
            //
            // Runs only when a queue is non-empty and resolves only candidate rows whose normalized
            // identity matches a pending tombstone, selecting identity/time columns: never 'all manga
            // plus all chapters'. A queued tombstone is only cancelled when the live row is strictly
            // newer than it (see SyncPreferences): a sync run that snapshotted these rows just before a
            // concurrent deletion queued its tombstone still sees the same time, so the fresh tombstone
            // survives. A queue change during the candidate lookup retries from a fresh snapshot, so a
            // tombstone queued concurrently is not missed or cancelled against stale rows. An explicit
            // restore cancels its own tombstones unconditionally in MangaRestorer.
            cancelLiveTombstonesForNewerRows()
            // KUN <--

            // KUN -->
            // Persist the intent before the upload: if the process dies after the server accepted it,
            // the next run resumes the force push instead of uploading the raised versions as an
            // ordinary delta with empty disabled sections.
            if (forcePushV2) {
                syncPreferences.forcePushPending.set(true)
            }
            // KUN <--

            // SY -->
            val result: SyncResult = syncService?.doSync(
                syncData,
                full,
                itemsMode,
                // KUN -->
                uploadPlan.knownFields,
                // KUN <--
            ) ?: return SyncOutcome.FAILED
            // SY <--

            // KUN -->
            // A success answer carries the payload staged, or — for a service that still answers in
            // memory — the in-memory Backup staged here. Neither payload shape is ever both empty.
            if (result.stagedBackup == null && result.backup == null) {
                logcat(LogPriority.DEBUG) { "Skip restore due to network issues" }
                // Keep forcePushPending for transient failures: a null result can mean the server
                // accepted the merge and only the response was lost. A permanent rejection (the forced
                // payload can never fit, bad credentials) would otherwise retry forever, so drop it.
                if (forcePushV2) {
                    if (isPermanentForcePushFailure(result.failureStatus, result.permanentFailure)) {
                        syncPreferences.forcePushPending.set(false)
                        logcat(LogPriority.WARN) {
                            "Force push permanently rejected (status=${result.failureStatus}); dropping resume state"
                        }
                    } else {
                        logcat(LogPriority.DEBUG) {
                            "Force push not completed (status=${result.failureStatus}); keeping resume state"
                        }
                    }
                }
                // KNS --> SyncYomi already reported the HTTP or transport cause; keep it visible.
                if (syncService !is SyncYomiSyncService) {
                    notifier.showSyncError(
                        result.failure?.message.takeIf { driveService != null } ?: "Sync failed to get remote data",
                    )
                }
                // KNS <--
                // A merge the server rejected (a status it answered with) is final; a request that
                // never reached it is not, and the next run may get through.
                val outcome = outcomeOfFailedSync(result.failure)
                return outcome
            }
            val remote = result.stagedBackup
                ?: StagedBackup.stageBackup(
                    result.backup!!,
                    File.createTempFile("sync-remote", ".proto"),
                    ProtoBuf,
                )
            remoteStaged = remote
            // The metadata-only Backup the rest of the run works from: everything the answer carries
            // except the manga entries, which stream one at a time below.
            val remoteMetadata = remote.metadata

            // Raw remote entries preserve the identity that carried each favorite flag for the
            // alias-unfavorite guard; every identity decision below reads the coalesced entries so
            // duplicate canonical/legacy payload entries collapse to one canonical record. A complete
            // v2 chapter list makes only the authoritative entry's chapters survive coalescing.
            // KNS --> A merge made on this device names what was deleted, and only holds what differs here
            val driveSync = result.driveSync
            val listsEverything = result.protocolV2 && driveSync == null
            // KNS <--
            val completeChapterList = /* KNS --> */ listsEverything /* KNS <-- */ && syncOptions.chapters
            // The identity decisions below read the coalesced entries; the raw entries stay for the
            // alias-unfavorite guard. A local echo is this run's own upload, already coalesced while
            // it was staged, so it is used as the coalesced side directly.
            val coalesced = if (result.localEcho) {
                remote
            } else {
                remote.coalesceTo(
                    File.createTempFile("sync-remote-coalesced", ".proto"),
                    ProtoBuf,
                    completeChapterList = completeChapterList,
                )
            }
            coalescedRemote = coalesced
            // KUN <--
            // KUN -->
            // A v2 full response is the only one whose omissions mean deletion; `full` is the local
            // signal that the request asked for a full snapshot. A delta omits unchanged entries, so
            // its absences say nothing, and a non-library response is not about the library at all.
            //
            // This heuristic is the fallback for a server that predates the explicit tombstone list
            // (`Backup.deletions`): a delta that carries the list says what was deleted, and the list
            // wins, so the snapshot comparison does not even have to run.
            val mangaIdsToDelete = if (
                remoteMetadata.deletions.isEmpty() &&
                canApplySnapshotDeletions(full, /* KNS --> */ listsEverything /* KNS <-- */, syncOptions.libraryEntries)
            ) {
                mangaIdsMissingFromFullSnapshot(
                    localManga = syncRepository.getAllManga(),
                    remoteKeys = stagedMangaKeys(coalesced),
                    // The upload built before the round trip: a local favourite that was never sent
                    // cannot have been tombstoned by the server, so it is never a deletion candidate.
                    uploadedKeys = stagedMangaKeys(currentUpload),
                    fullSnapshot = true,
                )
            } else {
                emptyList()
            }

            // A full v2 response lists every live history entry of each manga it carries, so an entry
            // missing from that list was removed on a peer. The push in this mode is a full upload, so
            // the server holds every local row the comparison may delete. Gated and applied like the
            // manga deletions: a delta, a disabled library or history section, a manga this run never
            // uploaded, or a failed restore prunes nothing.
            val historyIdsToPrune = historyIdsMissingFromFullSnapshot(
                full = full,
                protocolV2 = /* KNS --> */ listsEverything, /* KNS <-- */
                libraryEntries = syncOptions.libraryEntries,
                historySyncEnabled = syncOptions.history,
                syncStart = syncStart,
                remote = coalesced,
                // The upload built before the round trip. Only a manga it carried, and whose copy the
                // server kept (the old per-manga shape can discard the uploaded history section), has a
                // history list on the server this device is answering for; a manga read without being
                // added to the library is never uploaded, so its local reads cannot be judged either.
                uploaded = currentUpload,
                syncRepository = syncRepository,
                historyRepository = historyRepository,
            )
            // KUN <--

            // KUN -->
            // The server accepted the forced upload. Persist the raised versions now, before the
            // restore branches, so the local rows keep outranking peers even if the restore fails.
            if (forcePushV2) {
                syncRepository.markForForcePush(
                    version = forceVersion,
                    lastModifiedAt = forceModifiedAt,
                    bumpCategories = syncOptions.categories,
                )
                // The accepted forced upload already carried every part enabled now at the forced
                // version, so record the parts without a later ordinary sync re-raising them.
                syncPreferences.setSyncedMangaParts(syncOptions.mangaPartsSynced())
                logcat(LogPriority.DEBUG) { "Force push: local sync versions raised above every peer" }
            }
            // KUN <--

            // SY -->
            if (
                skipRemoteResponse(
                    // KUN -->
                    // The service reports that the answer echoed this run's own upload; the caller
                    // no longer compares the payload's object identity.
                    ownBackup = result.localEcho,
                    // KUN <--
                    protocolV2 = result.protocolV2,
                    changed = result.changed,
                    deletions = remoteMetadata.deletions,
                )
            ) {
                // nothing changed
                logcat(LogPriority.DEBUG) { "Skip restore, nothing new on the remote" }
                // KUN -->
                // KNS --> A failed local deletion must leave the cursor available for replay.
                applySnapshotMangaDeletions(mangaIdsToDelete)
                applySnapshotHistoryPrune(historyIdsToPrune)
                commitRemoteState(result, syncOptions, syncStart)
                markFullSyncCompleted(full, result)
                // KNS <--
                // The server answered; it carried no setting change, so what was sent is the record.
                settingsSettlement.settle(
                    remoteMetadata,
                    restored = false,
                    answerIsFull = false,
                    // KNS -->
                    sent = driveSync?.sentSettings,
                    // KNS <--
                )
                // The answer echoed the items that were sent, so record what the server now holds.
                if (itemsMode && syncOptions.sourceCategories) {
                    settleSourceCategoryItems(remoteMetadata.syncItems, sourceCategoriesUpload.sent)
                }
                // KUN <--
                finishWithSuccess(syncStart, "Sync completed successfully", forcePushCompleted = forcePushV2)
                return SyncOutcome.COMPLETED
            }

            // KUN -->
            // Apply the delta's explicit tombstones before the restore reads the library, so a row the
            // server deleted elsewhere is never restored back out of this payload. The gate above never
            // skips a response that carries tombstones, so a delta whose only change is a deletion
            // reaches this line instead of being dropped as "nothing new on the remote".
            //
            // Parsed once: the deletions below apply the plan, and the category merge further down needs
            // its identities to keep a category this run deletes out of the restore.
            val tombstones = deletionPlan(remoteMetadata.deletions)
            if (remoteMetadata.deletions.isNotEmpty()) {
                val skippedKinds = applyDeletions(
                    plan = tombstones,
                    syncRepository = syncRepository,
                    chapterRepository = chapterRepository,
                    historyRepository = historyRepository,
                    categoryRepository = categoryRepository,
                    pruneCategoryReferences = pruneCategoryReferences,
                    savedSearchRepository = savedSearchRepository,
                    sourceCategoryRepository = sourceCategoryRepository,
                    // Downloads and queued chapters go before the row that names them disappears.
                    deleteManga = { deleteMangaRow(it) },
                    // The same user settings the snapshot fallback honours: a section the user disabled
                    // is not deleted on the server's word.
                    librarySyncEnabled = syncOptions.libraryEntries,
                    historySyncEnabled = syncOptions.history,
                    chaptersEnabled = syncOptions.chapters,
                    categoriesEnabled = syncOptions.categories,
                    sourceCategoriesEnabled = syncOptions.sourceCategories,
                    savedSearchesEnabled = syncOptions.savedSearchesFeeds,
                )
                logcat(LogPriority.DEBUG) {
                    "Applied ${remoteMetadata.deletions.size} remote tombstones" +
                        if (skippedKinds.isEmpty()) "" else "; not applying kinds ${skippedKinds.joinToString()}"
                }
            }
            // KUN <--

            // KNS -->
            if (driveSync != null) driveLibrary?.deleteRows(remoteMetadata.deletions, syncOptions)
            // KNS <--

            // KUN -->
            // What the answer changes in the source categories. With a server that lists items this is
            // the item merge (echoed items are ignored, a pending deletion is skipped unless the answer
            // is newer, same-name twins collapse, the order item sets the sequence); otherwise it is the
            // legacy field, whose omissions prune below. `local` is read after the tombstones above, so a
            // category this run just deleted is not planned back.
            val sourceCategoryPlan = planSourceCategories(
                itemsMode = itemsMode,
                enabled = syncOptions.sourceCategories,
                local = if (itemsMode) {
                    backupCreator.backupSourceCategories(BackupOptions(sourceCategories = true))
                } else {
                    emptyList()
                },
                uploaded = uploadMetadata.backupSourceCategories,
                remote = remoteMetadata,
                pending = syncPreferences.pendingSourceCategoryDeletions(),
                stored = syncPreferences.syncedItems(),
                sent = sourceCategoriesUpload.sent,
                protoBuf = ProtoBuf,
            )
            deleteSourceCategoryLosers(sourceCategoryPlan)
            if (!sourceCategoryPlan.changed) settleSourceCategoryDeletions(sourceCategoryPlan)
            // KUN <--

            // KUN -->
            // Legacy SY had checks here that aborted sync on empty remote manga list or skipped restore
            // on first sync. That broke first-sync restores and prevented syncing non-manga data.
            // KUN <--
            // SY <--

            // KUN -->
            // A full v2 response lists every live category, so the server's copy replaces the local
            // union: a local category missing from it was deleted on a peer, and the restore must not
            // re-insert the row the prune below removes. A delta only carries the categories that
            // changed, so it keeps the union. An empty list fails closed, like the v1 fallback.
            // KNS --> The merge already settled the categories, down to none when they were all deleted
            val mergedBackupCategories = if (driveSync != null) {
                remoteMetadata.backupCategories
                // KNS <--
            } else if (full && result.protocolV2 && syncOptions.categories) {
                remoteMetadata.backupCategories.ifEmpty { uploadMetadata.backupCategories }
            } else {
                mergeSyncCategories(
                    // The upload snapshot was taken before the tombstones above ran, so a category this
                    // run deleted is still in it. Drop it, or the merge hands it to the restore and the
                    // restore re-inserts the row the tombstone just removed.
                    local = if (syncOptions.categories) {
                        withoutTombstonedCategories(uploadMetadata.backupCategories, tombstones.categories)
                    } else {
                        uploadMetadata.backupCategories
                    },
                    remote = remoteMetadata.backupCategories,
                    protocolV2 = result.protocolV2,
                )
            }
            // KUN <--

            // The restore metadata: everything the restore applies except the manga entries, which
            // stream into the staged restore file one at a time below.
            val newSyncMetadata = uploadMetadata.copy(
                backupManga = emptyList(),
                backupCategories = mergedBackupCategories,
                // SY -->
                // a v2 delta only carries changed sources
                backupSources = remoteMetadata.backupSources.ifEmpty { localSettings.sources },
                // SY <--
                // KUN -->
                // The server may still carry the device-local pinned-source key from when it was
                // synced; drop it when the set is not synced so the comparison below converges.
                // App preferences of a settings section this device does not sync are dropped from
                // the restore view and the change comparison too.
                backupPreferences = withoutDeviceLocalPinnedSources(
                    filterAppPreferencesBySections(
                        remoteMetadata.backupPreferences,
                        syncOptions.appSettings,
                        syncOptions.sourceSettings,
                    ),
                    syncOptions.syncPinnedSources,
                ),
                backupSourcePreferences = remoteMetadata.backupSourcePreferences,
                backupExtensionStores = remoteMetadata.backupExtensionStores,
                // SY -->
                // KUN -->
                // A saved search this run tombstoned is already deleted locally, so the payload the
                // restore applies must not name it again (the restorer would insert it back).
                backupSavedSearches = withoutTombstonedSavedSearches(
                    remoteMetadata.backupSavedSearches,
                    tombstones.savedSearches,
                ),
                // SY source categories: the plan's list is what the restore applies. A server that
                // lists items ignores the legacy field, and outside items mode this is that field.
                backupSourceCategories = sourceCategoryPlan.restore,
                // The answer's items are settled into the records, never restored, so the cached
                // payload the restorer reads carries none.
                syncItems = emptyList(),
                // KUN <--
                // SY <--
                // KMK -->
                // KUN -->
                // A feed that still names a tombstoned saved search would have the restorer recreate
                // both: the server keeps feeds in its opaque `extra` blob, which a `saved_search`
                // tombstone does not rewrite.
                backupFeeds = withoutFeedsOfTombstonedSavedSearches(
                    remoteMetadata.backupFeeds,
                    tombstones.savedSearches,
                ),
                // KUN <--
                // KMK <--
            )

            // The remote entries are already coalesced, so a legacy/canonical duplicate favorite is
            // one canonical entry and cannot append two records; the raw entries stay for alias
            // safety. The favorites that need restoring are streamed one entry at a time into the
            // staged restore file: the local library is read once, every remote favorite is decided
            // against it with the exact old filter, and the entries that need restoring are written
            // straight into the file — the library is never held in memory.
            var favoriteCount = 0
            val chaptersBeforeRestore = HashMap<Long, Map<Long, Boolean>>()
            val localMangaMap = localMangaIndexByNormalizedKey(getAllMangaFromDB())
            restoreStaged = StagedBackup.stageLocal(
                destination = File.createTempFile("sync-restore", ".proto"),
                protoBuf = ProtoBuf,
                entries = flow {
                    // KNS -->
                    var compared = 0
                    // KNS <--
                    coalesced.entries().collect { remoteManga ->
                        // KNS -->
                        notifier.showStage(SyncStage.COMPARING, ++compared, coalesced.entryCount)
                        // KNS <--
                        val compositeKey = normalizedRemoteMangaKey(remoteManga)
                        val localManga = localMangaMap[compositeKey]
                        if (!remoteManga.favorite) return@collect
                        val wantsRestore = favoriteRestoreWanted(
                            localManga,
                            remoteManga.favoriteModifiedAt,
                        ) { local ->
                            // KNS --> The merge only lists entries that differ
                            driveSync != null ||
                                // KNS <--
                                isMangaDifferent(local, remoteManga, completeChapterList)
                        }
                        if (wantsRestore) {
                            // The upload carried the server's values for disabled sections so the
                            // forced payload would not blank them. They must not be written back
                            // locally either: clear them per entry, exactly like the old
                            // clearDisabledSectionsForRestore did for the whole list. Categories are
                            // already gated by RestoreOptions.categories and stay untouched.
                            if (forcePushV2) {
                                clearDisabledSectionsForRestoreEntry(remoteManga, syncOptions)
                            }
                            favoriteCount++
                            // The download rules compare against the chapters each entry has before
                            // the restore; the database does not change chapters between entries, so
                            // accumulating per entry matches the old single snapshot.
                            chaptersBeforeRestore.putAll(chapterActions.snapshot(listOf(remoteManga)))
                            emit(remoteManga)
                        }
                    }
                },
                since = null,
                coalesceHitomi = false,
                metadataFor = { _, _ -> newSyncMetadata },
            )
            val hasMangaChanges = favoriteCount > 0

            // Applying remote non-favorites unfavorites local entries. That is only meaningful when the
            // user syncs library entries; a full response lists every non-favorite manga, so running this
            // with library sync off would silently drop favorites.
            if (syncOptions.libraryEntries) {
                updateNonFavoritesStreaming(coalesced, remote)
            }
            // KUN <--
            // SY -->
            // the restore below may not run, so its reset of the sync flag cannot be relied on
            syncRepository.resetSyncing()
            // SY <--

            // SY -->
            // KUN -->
            // KNS -->
            val hasCategoryChanges = if (driveSync != null) {
                syncOptions.categories &&
                    remoteMetadata.backupCategories.shape() != uploadMetadata.backupCategories.shape()
                // KNS <--
            } else if (result.protocolV2) {
                remoteMetadata.backupCategories.isNotEmpty()
            } else {
                categoriesDiffer(uploadMetadata.backupCategories, remoteMetadata.backupCategories)
            }
            // KUN <--
            // a v2 delta leaves out the sections nothing changed in; an absent section is not a change
            val hasSourceChanges = newSyncMetadata.backupSources != localSettings.sources
            // KUN -->
            // Compare the same filtered view the upload used, or a server that still carries the
            // device-local pinned key would look changed on every sync and force the restore path.
            // Compared against the settings this device holds, not the upload: a merged upload carries
            // only what changed here, while the answer still describes the whole section.
            val hasPreferenceChanges = hasSyncPreferenceChanges(
                remotePreferences = remoteMetadata.backupPreferences,
                uploadedPreferences = localSettings.preferences,
                syncPinnedSources = syncPinnedSources,
                // KUN -->
                appSettings = syncOptions.appSettings,
                sourceSettings = syncOptions.sourceSettings,
                // KUN <--
            )
            // KUN <--
            val hasSourcePreferenceChanges = remoteMetadata.backupSourcePreferences.isNotEmpty() &&
                remoteMetadata.backupSourcePreferences != localSettings.sourcePreferences
            val hasExtensionRepoChanges = remoteMetadata.backupExtensionStores.isNotEmpty() &&
                extensionStoresDiffer(localSettings.extensionStores, remoteMetadata.backupExtensionStores)
            val hasSavedSearchChanges = remoteMetadata.backupSavedSearches.isNotEmpty() &&
                remoteMetadata.backupSavedSearches != localSettings.savedSearches
            // KUN -->
            val hasFeedChanges = remoteMetadata.backupFeeds.isNotEmpty() &&
                remoteMetadata.backupFeeds != uploadMetadata.backupFeeds
            val hasSourceCategoryChanges = sourceCategoryPlan.changed
            // KUN <--
            // KNS --> A setting this device can't hold would otherwise be applied again on every sync
            val driveSettingsRepeat = driveSync != null &&
                remoteMetadata.settingsDigest() == syncPreferences.driveAppliedSettings.get()
            // KNS <--

            // KNS -->
            val hasSettingsChanges = !driveSettingsRepeat && (
                hasSourceChanges || hasPreferenceChanges || hasSourcePreferenceChanges || hasExtensionRepoChanges ||
                    hasSavedSearchChanges || hasFeedChanges
                )
            if (!hasMangaChanges && !hasCategoryChanges && !hasSettingsChanges && !hasSourceCategoryChanges) {
                // KNS <--
                // update the sync timestamp
                // KUN -->
                // KNS --> A failed local deletion must leave the cursor available for replay.
                applySnapshotMangaDeletions(mangaIdsToDelete)
                applySnapshotHistoryPrune(historyIdsToPrune)
                commitRemoteState(result, syncOptions, syncStart)
                markFullSyncCompleted(full, result)
                // KNS <--
                // The server answered; it carried no setting change, so what was sent is the record.
                settingsSettlement.settle(
                    remoteMetadata,
                    restored = false,
                    answerIsFull = false,
                    // KNS -->
                    sent = driveSync?.sentSettings,
                    // KNS <--
                )
                // The answer carried no source-category change, so what was sent is what the server holds.
                if (itemsMode && syncOptions.sourceCategories) {
                    settleSourceCategoryItems(remoteMetadata.syncItems, sourceCategoriesUpload.sent)
                }
                // KUN <--
                finishWithSuccess(syncStart, "Sync completed successfully", forcePushCompleted = forcePushV2)
                return SyncOutcome.COMPLETED
            }
            // SY <--

            // SY -->
            // KUN -->
            // A full v2 snapshot lists every live category, so absence there means a peer deleted it; a
            // v2 delta only carries the categories that changed, so it can never prune. An empty list
            // fails closed either way: "the server has no categories" must not wipe the local ones.
            if (
                // KNS -->
                driveSync == null &&
                // KNS <--
                (full || !result.protocolV2) &&
                syncOptions.categories &&
                newSyncMetadata.backupCategories.isNotEmpty()
            ) {
                val deletedCategories = pruneCategoriesMissingFromSnapshot(
                    localCategories = getCategories.await(),
                    snapshot = newSyncMetadata.backupCategories,
                    uploaded = uploadMetadata.backupCategories,
                    // Only a full v2 response is a complete list, and only a category this run uploaded
                    // can have been deleted by the server: one created after the upload was built was
                    // never sent, so its absence is a race between the upload and this read.
                    requireUploaded = result.protocolV2 && full,
                    categoryRepository = categoryRepository,
                    pruneCategoryReferences = pruneCategoryReferences,
                )
                // remembered for the next v2 request, which tombstones them on the server
                deletedCategories.forEach { syncPreferences.rememberDeletedCategory(it.uid) }
            }
            // KUN <--
            // SY <--

            // KUN -->
            // A full v2 snapshot lists every live source category, so the server's copy replaces the
            // local union: a local category missing from it was deleted on a peer, and the restore must
            // not re-insert what the prune below removes. An empty list fails closed. A v2 *delta* only
            // carries the categories that changed, so it can never prune — doing so would delete every
            // local category it does not mention and queue tombstones that push that loss to the server
            // and every device. Only the legacy path infers deletions here; an items answer already
            // carries its own tombstones, and the prune itself gates on `full`/`protocolV2` exactly like
            // the library-category prune above.
            if (syncOptions.sourceCategories && sourceCategoryPlan.inferDeletions /* KNS --> */ && driveSync == null /* KNS <-- */) {
                val prune = pruneSourceCategoriesMissingFromSnapshot(
                    full = full,
                    protocolV2 = result.protocolV2,
                    enabled = syncOptions.sourceCategories,
                    listed = newSyncMetadata.backupSourceCategories,
                    sourceCategoryRepository = sourceCategoryRepository,
                )
                // Only a full v2 answer may queue the deletion for the server; see the prune.
                if (prune.queueTombstones) {
                    prune.deleted.forEach { syncPreferences.rememberDeletedSourceCategory(it.uid) }
                }
            }
            // KUN <--

            // SY -->
            if (newSyncMetadata.hasNothingToRestore() && !hasMangaChanges) {
                // the category deletions above were the whole change; an empty backup cannot be decoded
                // KUN -->
                // KNS --> A failed local deletion must leave the cursor available for replay.
                applySnapshotMangaDeletions(mangaIdsToDelete)
                applySnapshotHistoryPrune(historyIdsToPrune)
                commitRemoteState(result, syncOptions, syncStart)
                markFullSyncCompleted(full, result)
                // KNS <--
                // The server answered; it carried no setting change, so what was sent is the record.
                settingsSettlement.settle(
                    remoteMetadata,
                    restored = false,
                    answerIsFull = false,
                    // KNS -->
                    sent = driveSync?.sentSettings,
                    // KNS <--
                )
                // A source-category change that emptied the payload still settled its deletions above.
                if (itemsMode && syncOptions.sourceCategories) {
                    settleSourceCategoryItems(remoteMetadata.syncItems, sourceCategoriesUpload.sent)
                }
                // KUN <--
                finishWithSuccess(syncStart, "Sync completed successfully", forcePushCompleted = forcePushV2)
                return SyncOutcome.COMPLETED
            }
            // SY <--

            // KUN -->
            // The restore payload is the staged file the favorites streamed into: entries plus the
            // restore metadata. Its raw bytes are the cache copy the restore worker reads; the staged
            // file itself is released by the finally below — the worker reads the cache copy.
            val backupUri = writeSyncDataToCache(context, requireNotNull(restoreStaged))
            // KUN <--
            logcat(LogPriority.DEBUG) { "Got Backup Uri: $backupUri" }
            if (backupUri != null) {
                // SY -->
                // Await the apply so a failed restore fails the sync instead of
                // silently reporting success with nothing written.
                val applied = BackupRestoreWorker.startAndAwaitSuccess(
                    context,
                    backupUri,
                    sync = true,
                    // KUN -->
                    // Honour the user's "choose what to sync" flags instead of forcing everything on.
                    // Pinned sources are only replaced when the server merged the upload for us
                    // (SyncYomi v2); see [syncRestoreOptions].
                    // KUN <--
                    options = syncRestoreOptions(syncOptions, result.protocolV2),
                    // KUN -->
                    // Drop local chapters that the v2 server no longer returns (tombstoned there).
                    // Chapters added after this snapshot survive; the restorer also skips everything
                    // when library entries are disabled, before it ever reaches this call.
                    removeMissingChaptersBefore = syncStart.takeIf { completeChapterList },
                    // Only an answer merged by a server that keeps unlisted fields lists every category
                    // of a manga, so only then may an empty answer clear the local categories.
                    replacesMangaCategories = /* KNS --> */
                    (driveSync != null && syncOptions.categories) || /* KNS <-- */ answerListsEveryMangaCategory(
                        protocolV2 = result.protocolV2,
                        syncsCategories = syncOptions.categories,
                        serverFeatures = serverFeatures,
                        serverKnownFieldKinds = serverKnownFieldKinds,
                    ),
                    // A v2 delta only carries the saved searches that changed, so its order values
                    // must not renumber the searches it leaves out.
                    savedSearchOrderComplete = /* KNS --> */ driveSync == null && /* KNS <-- */
                        savedSearchOrderComplete(result.protocolV2, full),
                    // KUN <--
                    // KNS -->
                    startedAt = syncStartedAtMs,
                    // KNS <--
                )
                // SY <--
                if (applied) {
                    // KNS --> Commit the checkpoint only after the entire local snapshot is applied.
                    applySnapshotMangaDeletions(mangaIdsToDelete)
                    applySnapshotHistoryPrune(historyIdsToPrune)
                    commitRemoteState(result, syncOptions, syncStart)
                    markFullSyncCompleted(full, result)
                    // KNS <--
                    // KUN -->
                    // The restore is applied, so the answer describes the settings the server holds: a
                    // full one lists all of them, a delta only the ones it changed.
                    settingsSettlement.settle(
                        remoteMetadata,
                        restored = true,
                        answerIsFull = /* KNS --> */ driveSync == null && /* KNS <-- */ (full || result.fullSyncRequested),
                        // KNS -->
                        sent = driveSync?.sentSettings,
                        // KNS <--
                    )
                    // The restore is applied, so the chapters it changed are known: delete and download
                    // what the user's rules say, as if the change had happened on this device. A failure
                    // here does not undo the sync.
                    try {
                        chapterActions.apply(chaptersBeforeRestore)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logcat(LogPriority.ERROR, e) { "Failed to apply download rules after sync" }
                    }
                    // The source categories the answer changed are settled only once the restore that
                    // applies them actually landed; otherwise ask for a full sync next run.
                    val sourceCategoriesRestored = !sourceCategoryPlan.changed ||
                        sourceCategoryRestoreHappened(sourceCategoryPlan)
                    if (sourceCategoryPlan.changed) {
                        if (sourceCategoriesRestored) {
                            settleSourceCategoryDeletions(sourceCategoryPlan)
                        } else {
                            logcat(LogPriority.ERROR) {
                                "Source categories do not match the restore; the answer is not settled"
                            }
                            syncPreferences.fullSyncRequested.set(true)
                        }
                    }
                    if (sourceCategoriesRestored && itemsMode && syncOptions.sourceCategories) {
                        settleSourceCategoryItems(remoteMetadata.syncItems, sourceCategoriesUpload.sent)
                    }
                    // KUN <--
                    // KNS -->
                    finishWithSuccess(syncStart, "Sync completed successfully", forcePushCompleted = forcePushV2)
                    return SyncOutcome.COMPLETED
                    // KNS <--
                } else {
                    // SY -->
                    // The restore failed, so ask the server for everything on the next run to self-heal.
                    syncPreferences.fullSyncRequested.set(true)
                    notifier.showSyncError("Failed to apply synced data; will retry with a full sync")
                    logcat(LogPriority.ERROR) { "Sync restore failed; requesting full sync on next run" }
                    // SY <--
                }
                // KUN -->
                // The delta was applied, so the run completed; a failed restore is not a connectivity
                // failure and repeating it would only fail again.
                // KUN <--
                // KNS --> Only a completed local apply counts as success.
                return SyncOutcome.FAILED
                // KNS <--
            } else {
                // KUN -->
                syncPreferences.fullSyncRequested.set(true)
                notifier.showSyncError("Failed to write sync data to cache; will retry with a full sync")
                // KUN <--
                logcat(LogPriority.ERROR) { "Failed to write sync data to file" }
                return SyncOutcome.FAILED
            }
            // KUN -->
        } catch (e: Exception) {
            // An exception that escapes the service (a WebDAV MKCOL or a Drive token refresh run
            // before their own failure handling, staging, the merge) reaches SyncDataJob's generic
            // reporting as before.
            throw e
            // KUN <--
        } finally {
            // Every close is idempotent; a local echo aliases the upload and the coalesced file
            // aliases the remote one, so closing all of them is safe.
            uploadStaged?.close()
            remoteStaged?.close()
            coalescedRemote?.close()
            restoreStaged?.close()
            remoteSnapshot?.close()
        }
        // KUN <--
    }

    // SY -->
    private fun finishWithSuccess(
        syncStart: Long,
        message: String,
        // KUN -->
        // Clear the force-push marker only after the cursor advanced, so a crash between the two
        // cannot leave the repair marked done while `lastPushedAt` still points at the old window.
        forcePushCompleted: Boolean = false,
        // KUN <--
    ) {
        syncPreferences.lastSyncTimestamp.set(Date().time)
        // everything modified before this instant reached the server; the next delta starts here
        syncPreferences.lastPushedAt.set(syncStart)
        // KUN -->
        if (forcePushCompleted) {
            syncPreferences.forcePushPending.set(false)
        }
        // KUN <--
        notifier.showSyncSuccess(message)
    }
    // SY <--

    // KUN -->
    /**
     * Commits what the server reported once the sync reached it. Every success exit uses this so the
     * cursor, the server's full-sync flag and the pending category tombstones stay in step with
     * [finishWithSuccess]'s `lastPushedAt`.
     */
    private suspend fun commitRemoteState(
        result: SyncResult,
        // KNS -->
        syncOptions: SyncSettings,
        syncStart: Long,
        // KNS <--
    ) {
        // KNS -->
        result.driveSync?.let { commitDriveSync(it, syncOptions, syncStart) }
        // KNS <--
        result.cursor?.let { syncPreferences.syncCursor.set(it) }
        syncPreferences.fullSyncRequested.set(result.fullSyncRequested)
        syncPreferences.pendingDeletedCategoryUids.set(
            syncPreferences.pendingDeletedCategoryUids.get() - result.pendingDeletedCategories,
        )
        syncPreferences.forgetDeletedSourceCategories(result.pendingDeletedSourceCategories)
    }

    // KNS -->
    private suspend fun commitDriveSync(sync: DriveSyncResult, syncOptions: SyncSettings, syncStart: Long) {
        val deletions = sync.answer.metadata.deletions
        driveLibrary?.unlinkTrackers(deletions, syncOptions)
        syncPreferences.driveAppliedSettings.set(sync.answer.metadata.settingsDigest())
        syncPreferences.driveFileId.set(sync.file.id)
        syncPreferences.driveGeneration.set(sync.file.generation)
        syncPreferences.drivePushedAt.set(syncStart)
        syncPreferences.driveSeq.set(sync.seq)
        driveLibrary?.rememberRows()
        if (sync.counts != DriveMergeCounts() || deletions.isNotEmpty()) {
            recordInDrive(sync.vault, sync.seq, DriveLogEntry.KIND_SYNC, sync.counts, deletions.size)
        }
    }

    /** The log is only there to look at, so a sync that couldn't write it still worked. */
    private fun recordInDrive(
        vault: DriveVault,
        seq: Long,
        kind: String,
        counts: DriveMergeCounts = DriveMergeCounts(),
        deleted: Int = 0,
    ) {
        try {
            val device = driveLibrary?.device(seq, vault.now) ?: return
            val entry = DriveLogEntry(
                at = device.lastSync,
                deviceId = device.id,
                deviceName = device.name,
                kind = kind,
                added = counts.added,
                updated = counts.updated,
                removed = counts.removed,
                received = counts.received + deleted,
            )
            vault.record(device, entry)
        } catch (e: IOException) {
            logcat(LogPriority.WARN, throwable = e) { "Failed to write the Google Drive sync log" }
        }
    }

    /**
     * Goes back to an older copy, here or as another device already did. This device's library is emptied first, so
     * nothing added after the copy can return with the next sync. What was agreed to stays noted until the end: a run
     * that is cut short starts over with the next sync.
     */
    private suspend fun replaceLibrary(
        service: GoogleDriveSyncService,
        replacement: DriveReplacement,
        syncOptions: SyncSettings,
        syncStart: Long,
        startedAtMs: Long,
    ): SyncOutcome {
        val library = driveLibrary ?: return SyncOutcome.FAILED
        var staged: StagedBackup? = null
        try {
            notifier.showStage(SyncStage.DOWNLOADING)
            val vault = service.openVault()
            val file = when (replacement) {
                is DriveReplacement.UseRestored -> {
                    staged = vault.download(replacement.file)
                    replacement.file
                }
                is DriveReplacement.RestoreCopy -> {
                    val copy = vault.copies().firstOrNull { it.id == replacement.copyId }
                    if (copy == null) {
                        syncPreferences.driveCopyToRestore.delete()
                        error(context.stringResource(KMR.strings.sync_drive_copy_missing))
                    }
                    val content = vault.download(copy).also { staged = it }
                    if (content.entryCount == 0) {
                        syncPreferences.driveCopyToRestore.delete()
                        error(context.stringResource(KMR.strings.sync_drive_copy_empty))
                    }
                    val main = vault.main()
                    main?.let { vault.keepCopy(it, force = true) }
                    val generation = UUID.randomUUID().toString()
                    syncPreferences.driveApprovedGeneration.set(generation)
                    notifier.showStage(SyncStage.SENDING)
                    if (!vault.isUnchanged(main)) throw DriveBusyException()
                    vault.upload(
                        current = main,
                        content = content,
                        seq = maxOf(main?.seq ?: 0, copy.seq, syncPreferences.driveSeq.get()) + 1,
                        generation = generation,
                        deviceId = syncPreferences.uniqueDeviceID(),
                        restoredBy = DriveLibrary.deviceName,
                    ).also { syncPreferences.driveCopyToRestore.delete() }
                }
            }
            val content = requireNotNull(staged)
            if (content.entryCount == 0) error(context.stringResource(KMR.strings.sync_drive_copy_empty))

            // Written before anything is removed, so a full disk can't leave the library empty
            val uri = writeSyncDataToCache(context, content)
                ?: error("Failed to write sync data to cache")
            library.clearFor(content, syncOptions, notifier)
            val applied = BackupRestoreWorker.startAndAwaitSuccess(
                context,
                uri,
                sync = true,
                // The entries were removed whole, so every part of them comes back whatever is synced here
                options = syncRestoreOptions(
                    syncOptions.copy(tracking = true, history = true, customInfo = true),
                    protocolV2 = true,
                ),
                replacesMangaCategories = syncOptions.categories,
                startedAt = startedAtMs,
            )
            syncRepository.resetSyncing()
            if (!applied) error("Failed to apply the restored library")
            library.putCoversBack()

            pendingTombstones.dropAll()
            syncPreferences.driveFileId.set(file.id)
            syncPreferences.driveSeq.set(file.seq)
            syncPreferences.drivePushedAt.set(syncStart)
            syncPreferences.driveAppliedSettings.delete()
            library.rememberRows()
            syncPreferences.driveGeneration.set(file.generation)
            syncPreferences.driveApprovedGeneration.delete()
            syncPreferences.drivePendingGeneration.delete()
            val kind = if (replacement is DriveReplacement.RestoreCopy) {
                DriveLogEntry.KIND_RESTORE
            } else {
                DriveLogEntry.KIND_REPLACE
            }
            recordInDrive(vault, file.seq, kind)
            finishWithSuccess(syncStart, context.stringResource(KMR.strings.sync_drive_restored))
            return SyncOutcome.COMPLETED
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, throwable = e) { "Failed to replace the library" }
            notifier.showSyncError(e.withUserMessage(context).message)
            return outcomeOf(e)
        } finally {
            staged?.close()
        }
    }
    // KNS <--

    /**
     * Only a full v2 sync whose restore succeeded counts as done. `needsFullSync()` reads this
     * timestamp to decide when the next full upload is due, so an aborted or failed run must not
     * move it forward.
     */
    private fun markFullSyncCompleted(full: Boolean, result: SyncResult) {
        if (full) {
            if (result.protocolV2) {
                syncPreferences.lastFullSync.set(Clock.System.now().toEpochMilliseconds())
            }
        }
    }

    /**
     * Applies the manga the server omitted from a full v2 snapshot, deleting them locally. Called
     * only on success exits, after (or instead of) the restore, so a partial restore never deletes
     * rows the server did not actually drop.
     */
    private suspend fun applySnapshotMangaDeletions(ids: List<Long>) {
        if (ids.isEmpty()) return
        // The ids are local row ids; the download cleanup needs the rows themselves. Only the rows
        // being deleted are fetched, not the whole library.
        val localMangaById = mangaRepository.getMangaByIds(ids).associateBy { it.id }
        ids.forEach { id ->
            localMangaById[id]?.let { deleteMangaRow(it) } ?: syncRepository.deleteManga(id)
        }
        logcat(LogPriority.DEBUG) { "Deleted ${ids.size} local manga absent from the full server snapshot" }
    }

    /**
     * Clears the local history entries a full v2 snapshot no longer lists, through the same reset
     * the user's own removal uses (the row keeps its id and loses its read date, which is what the
     * History tab shows as gone). Only the ids [historyIdsMissingFromFullSnapshot] produced reach
     * this, so a delta, a disabled history section or a row read during the sync is never pruned.
     *
     * Called only on the success exits, like the manga absence deletions, so a failed restore
     * leaves the rows for the next full sync to find again.
     */
    private suspend fun applySnapshotHistoryPrune(ids: List<Long>) {
        if (ids.isEmpty()) return
        historyRepository.resetHistory(ids)
        // The reset logs its own failures and returns nothing, so this can only report what was
        // asked for; a failure leaves the rows for the next full sync to find again.
        logcat(LogPriority.DEBUG) {
            "Requested clearing ${ids.size} local history entries absent from the full server snapshot"
        }
    }

    /**
     * Removes a manga row the server deleted elsewhere, after clearing what hangs off its id outside
     * the database: its download directory and its queued chapters would otherwise stay behind with
     * nothing left to name them. Cleanup is best-effort so a file-system failure cannot leave the
     * tombstone unapplied and retried forever; the row is deleted either way.
     */
    private suspend fun deleteMangaRow(manga: Manga) {
        try {
            downloadManager.deleteManga(manga, sourceManager.getOrStub(manga.source))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "Failed to clean up the downloads of ${manga.url}" }
        }
        syncRepository.deleteManga(manga.id)
    }

    private suspend fun raiseVersionsOfPartsTurnedOn(syncOptions: SyncSettings) {
        val synced = syncOptions.mangaPartsSynced()
        val turnedOn = mangaPartsTurnedOn(previous = syncPreferences.syncedMangaParts(), now = synced)
        if (turnedOn.any) mangaRepository.raiseVersions(turnedOn.categories, turnedOn.tracking, turnedOn.customInfo)
        syncPreferences.setSyncedMangaParts(synced)
    }

    /** Records the source-category items the answer settled, dropping the records of categories gone here. */
    private suspend fun settleSourceCategoryItems(answer: List<BackupSyncItem>, sent: Map<ItemId, SyncedItem>) {
        val liveUids = backupCreator.backupSourceCategories(BackupOptions(sourceCategories = true))
            .mapTo(mutableSetOf()) { it.uid }
        val settled = settledSyncedItems(syncPreferences.syncedItems(), sent, answer) { id ->
            id == SOURCE_CATEGORY_ORDER_ID || parseSourceCategoryItemKey(id.key) in liveUids
        }
        syncPreferences.setSyncedItems(settled)
    }

    /** Whether the restore the plan asked for is what the device now holds. */
    private suspend fun sourceCategoryRestoreHappened(plan: SourceCategoryPlan): Boolean =
        restoreMatches(plan.restore, backupCreator.backupSourceCategories(BackupOptions(sourceCategories = true)))

    /** Removes the local rows that lost a same-name twin in the answer, before the restore runs. */
    private suspend fun deleteSourceCategoryLosers(plan: SourceCategoryPlan) {
        if (plan.deleteLocal.isEmpty()) return
        val uids = plan.deleteLocal.toSet()
        val ids = sourceCategoryRepository.getCategoriesAsFlow().first().filter { it.uid in uids }.map { it.id }
        if (ids.isNotEmpty()) sourceCategoryRepository.deleteAll(ids)
    }

    /**
     * Queues the source-category tombstones the plan derived and drops the ones the answer refused
     * (a pending deletion an incoming item outranks).
     */
    private suspend fun settleSourceCategoryDeletions(plan: SourceCategoryPlan) {
        plan.deletions.forEach { syncPreferences.rememberDeletedSourceCategory(it.uid, it.atSeconds) }
        syncPreferences.forgetDeletedSourceCategories(plan.cancelDeletions.map { it.toString() })
    }
    // KUN <--

    // SY -->
    private fun Backup.hasNothingToRestore() = backupManga.isEmpty() &&
        backupCategories.isEmpty() &&
        backupSources.isEmpty() &&
        backupPreferences.isEmpty() &&
        backupSourcePreferences.isEmpty() &&
        backupExtensionStores.isEmpty() &&
        backupSavedSearches.isEmpty() &&
        // KUN -->
        backupSourceCategories.isEmpty() &&
        // KUN <--
        // KMK -->
        backupFeeds.isEmpty()
    // KMK <--
    // SY <--

    // KUN -->
    private fun writeSyncDataToCache(context: Context, staged: StagedBackup): Uri? {
        val cacheFile = File(context.cacheDir, "tachiyomi_sync_data.proto.gz")
        return try {
            // The staged file already is the wire payload (entries, then metadata); the cache copy
            // is its raw bytes, read back by the restore worker through the same decoder.
            staged.copyTo(cacheFile)
            Uri.fromFile(cacheFile)
        } catch (e: IOException) {
            logcat(LogPriority.ERROR, throwable = e) { "Failed to write sync data to cache" }
            null
        }
    }
    // KUN <--

    // KUN -->
    // The cache copy stays private — the structural guard pins its shape — and this seam exposes
    // the same call so the behavioural test can pin the raw-bytes copy.
    internal fun writeSyncDataToCacheForTest(context: Context, staged: StagedBackup): Uri? =
        writeSyncDataToCache(context, staged)
    // KUN <--

    /**
     * Retrieves all manga from the local database.
     *
     * @return a list of all manga stored in the database
     */
    private suspend fun getAllMangaFromDB(): List<Manga> {
        return syncRepository.getAllManga()
    }

    private suspend fun getAllMangaThatNeedsSync(): List<Manga> {
        // KNS --> Google Drive wasn't told what a sync with another service was
        val pushedAt = if (syncPreferences.syncsWithGoogleDrive()) {
            syncPreferences.drivePushedAt
        } else {
            syncPreferences.lastPushedAt
        }
        return syncRepository.getMangasToSync(pushedAt.get())
        // KNS <--
    }

    // KUN -->
    /**
     * Cancels queued manga/chapter tombstones a live local row strictly outranks, driven by the
     * pending queues rather than by scanning the library. An empty queue performs no query, and a
     * non-empty queue only looks up live rows whose normalized identity can match a pending key.
     * One lightweight manga lookup serves both queues; if either queue changes while candidates
     * are queried, the sweep retries from a fresh snapshot (bounded) instead of missing a
     * concurrently queued tombstone.
     */
    private suspend fun cancelLiveTombstonesForNewerRows() {
        repeat(MAX_TOMBSTONE_SWEEP_ATTEMPTS) { attempt ->
            val snapshot = syncPreferences.pendingTombstoneSnapshot()
            if (snapshot.mangaKeys.isEmpty() && snapshot.chapterKeys.isEmpty()) return

            val mangaIdentities = HashSet<Pair<Long, String>>()
            snapshot.mangaKeys.forEach { encoded ->
                val pending = parsePendingMangaDeletion(encoded) ?: return@forEach
                val raw = mangaKeyOf(pending.key) ?: return@forEach
                mangaIdentities += HitomiIdentity.normalizeIdentity(raw.first, raw.second)
            }
            val chapterUrlsByIdentity = LinkedHashMap<Pair<Long, String>, MutableSet<String>>()
            val chapterUrls = LinkedHashSet<String>()
            snapshot.chapterKeys.forEach { encoded ->
                val pending = parsePendingChapterDeletion(encoded) ?: return@forEach
                val raw = chapterKeyOf(pending.key) ?: return@forEach
                val identity = HitomiIdentity.normalizeIdentity(raw.sourceId, raw.mangaUrl)
                chapterUrlsByIdentity.getOrPut(identity) { mutableSetOf() } += raw.chapterUrl
                chapterUrls += raw.chapterUrl
            }
            val candidateIdentities = LinkedHashMap<Pair<Long, String>, TombstoneIdentity>()
            fun addCandidate(identity: Pair<Long, String>) {
                candidateIdentities.putIfAbsent(identity, TombstoneIdentity(identity.first, identity.second))
            }
            mangaIdentities.forEach(::addCandidate)
            chapterUrlsByIdentity.keys.forEach(::addCandidate)

            val mangaRows = if (candidateIdentities.isEmpty()) {
                emptyList()
            } else {
                syncRepository.getMangaTombstoneCandidates(candidateIdentities.values.toList())
            }
            val liveMangaRows = if (mangaIdentities.isEmpty()) {
                emptyList()
            } else {
                mangaRows.mapNotNull { row ->
                    if (HitomiIdentity.normalizeIdentity(row.sourceId, row.url) !in mangaIdentities) {
                        return@mapNotNull null
                    }
                    LiveTombstoneKey(mangaTombstoneKey(row.sourceId, row.url), row.lastModifiedAt)
                }
            }
            val chapterCandidates = if (chapterUrlsByIdentity.isEmpty()) {
                emptyList()
            } else {
                mangaRows.filter { row ->
                    HitomiIdentity.normalizeIdentity(row.sourceId, row.url) in chapterUrlsByIdentity
                }
            }
            val liveChapterRows = if (chapterCandidates.isEmpty()) {
                emptyList()
            } else {
                val mangaById = chapterCandidates.associateBy { it.id }
                val chapterRows = chapterRepository.getChapterTombstoneCandidates(
                    mangaIds = chapterCandidates.map { it.id },
                    chapterUrls = chapterUrls,
                )
                chapterRows.mapNotNull { chapter ->
                    val manga = mangaById[chapter.mangaId] ?: return@mapNotNull null
                    val identity = HitomiIdentity.normalizeIdentity(manga.sourceId, manga.url)
                    if (chapter.url !in chapterUrlsByIdentity[identity].orEmpty()) return@mapNotNull null
                    LiveTombstoneKey(
                        chapterTombstoneKey(manga.sourceId, manga.url, chapter.url),
                        chapter.lastModifiedAt,
                    )
                }
            }
            if (syncPreferences.applyLiveTombstoneSweep(snapshot, liveMangaRows, liveChapterRows)) {
                return
            }
            if (attempt == MAX_TOMBSTONE_SWEEP_ATTEMPTS - 1) {
                // The queues changed during every attempt. Fall back to the strict live-row rules
                // against the current queues with the rows we did fetch, so stale tombstones are
                // not sent as deletions just because a snapshot never matched; a fresh deletion
                // tombstone at the live row's time is still kept by the strict timestamp rule.
                logcat(LogPriority.WARN) {
                    "Tombstone sweep exhausted $MAX_TOMBSTONE_SWEEP_ATTEMPTS attempts; " +
                        "applying strict live-row cancellation to the current queues"
                }
                syncPreferences.applyLiveTombstoneSweepToCurrentQueues(liveMangaRows, liveChapterRows)
            }
        }
    }
    // KUN <--

    // SY -->
    private suspend fun getMangasModifiedSince(since: Long): List<Manga> {
        return syncRepository.getMangasModifiedSince(since)
    }
    // SY <--

    private suspend fun isMangaDifferent(
        localManga: Manga,
        remoteManga: BackupManga,
        completeChapterList: Boolean,
    ): Boolean {
        return needsRestore(localStateOf(localManga), remoteManga, completeChapterList)
    }

    // SY -->
    // KUN -->
    /**
     * Everything the restore decision needs from the local row, gathered in one place so a manga
     * whose local state matches the payload can be skipped without touching its chapters or history.
     */
    private suspend fun localStateOf(manga: Manga): LocalMangaState {
        val chapters = chapterRepository
            .getChapterByMangaId(manga.id, applyFilter = false)
        val chapterUrlById = chapters.associate { it.id to it.url }
        return LocalMangaState(
            manga = manga,
            chapters = chapters,
            categoryOrders = getCategories.await(manga.id).mapTo(mutableSetOf()) { it.order },
            lastReadByChapterUrl = historyRepository.getHistoryByMangaId(manga.id)
                .mapNotNull { history ->
                    val url = chapterUrlById[history.chapterId] ?: return@mapNotNull null
                    history.readAt?.let { url to it.toEpochMilliseconds() }
                }
                .toMap(),
        )
    }
    // KUN <--
    // SY <--

    /**
     * Updates the non-favorite manga in the local database with their favorite status from the backup.
     * @param nonFavorites the list of non-favorite BackupManga objects from the backup.
     */
    // KUN -->
    internal suspend fun updateNonFavorites(
        nonFavorites: List<BackupManga>,
        rawRemoteManga: List<BackupManga>,
    ) {
        val localMangaList = getAllMangaFromDB()
        val localMangaMap = localMangaIndexByNormalizedKey(localMangaList)
        val rawNonFavoritesByKey = rawRemoteManga
            .filter { !it.favorite }
            .groupBy { normalizedMangaKey(it.source, it.url) }

        nonFavorites.forEach { nonFavorite ->
            val key = normalizedRemoteMangaKey(nonFavorite)
            val localManga = localMangaMap[key] ?: return@forEach
            // A legacy Hitomi alias non-favorite must not clear a live canonical favorite: only an
            // entry that already carried the canonical identity may unfavorite it.
            val rawAllowed = rawNonFavoritesByKey[key].orEmpty().any { raw ->
                nonFavoriteUnfavoriteAllowed(
                    remoteSource = raw.source,
                    remoteUrl = raw.url,
                    localSource = localManga.source,
                    localUrl = localManga.url,
                    localFavorite = localManga.favorite,
                )
            }
            unfavoriteDecision(localManga, nonFavorite.favoriteState(), rawAllowed)?.let { mangaRestorer.updateManga(it) }
        }
    }

    /**
     * The streaming counterpart of the non-favorite half of [updateNonFavorites]: the raw remote
     * entries answer the Hitomi alias guard per identity, then the coalesced non-favorites apply
     * the exact same per-entry decision, one entry at a time. Neither entry list is ever held.
     */
    internal suspend fun updateNonFavoritesStreaming(
        coalesced: StagedBackup,
        raw: StagedBackup,
    ) {
        val localMangaMap = localMangaIndexByNormalizedKey(getAllMangaFromDB())
        val rawAllowedKeys = HashSet<Pair<Long, String>>()
        // KNS -->
        // Only the favorite state is read: decoding every entry's chapters took many minutes on a large library
        val total = raw.entryCount + coalesced.entryCount
        var checked = 0
        raw.readEntries(FavoriteState.serializer()) { entry ->
            notifier.showStage(SyncStage.CHECKING_REMOVED, ++checked, total)
            // KNS <--
            if (entry.favorite) return@readEntries
            val key = normalizedMangaKey(entry.source, entry.url)
            val localManga = localMangaMap[key] ?: return@readEntries
            if (nonFavoriteUnfavoriteAllowed(
                    remoteSource = entry.source,
                    remoteUrl = entry.url,
                    localSource = localManga.source,
                    localUrl = localManga.url,
                    localFavorite = localManga.favorite,
                )
            ) {
                rawAllowedKeys += key
            }
        }
        // KNS -->
        val unfavorited = mutableListOf<Manga>()
        coalesced.readEntries(FavoriteState.serializer()) { entry ->
            notifier.showStage(SyncStage.CHECKING_REMOVED, ++checked, total)
            if (entry.favorite) return@readEntries
            // Its identity is already normalized, as the staged merge result is coalesced
            val key = normalizedMangaKey(entry.source, entry.url)
            val localManga = localMangaMap[key] ?: return@readEntries
            // KNS <--
            unfavoriteDecision(localManga, entry, key in rawAllowedKeys)?.let(unfavorited::add)
        }
        // KNS -->
        unfavorited.forEach { mangaRestorer.updateManga(it) }
        // KNS <--
    }

    /**
     * The unfavorite [nonFavorite] authorizes against the matching local row, or null when the row
     * keeps its favorite flag. Shared by the list [updateNonFavorites] and the streaming path so
     * both apply the exact same decision. [rawAllowed] is whether any raw remote non-favorite for
     * the same identity may unfavorite the row (the Hitomi alias guard).
     */
    private fun unfavoriteDecision(
        localManga: Manga,
        // KNS -->
        nonFavorite: FavoriteState,
        // KNS <--
        rawAllowed: Boolean,
    ): Manga? {
        if (localManga.favorite == nonFavorite.favorite) return null
        if (!rawAllowed) return null
        val remoteFavTime = nonFavorite.favoriteModifiedAt
        val localFavTime = localManga.favoriteModifiedAt
        val shouldUnfavorite = when {
            remoteFavTime != null && localFavTime != null -> remoteFavTime > localFavTime
            remoteFavTime != null && localFavTime == null -> {
                val localAddedSeconds = localManga.dateAdded?.epochSeconds ?: 0L
                remoteFavTime > localAddedSeconds
            }
            else -> nonFavorite.version >= localManga.version
        }
        if (!shouldUnfavorite) return null
        return localManga.copy(
            favorite = false,
            favoriteModifiedAt = remoteFavTime,
            version = maxOf(localManga.version, nonFavorite.version),
        )
    }

    /**
     * The settings this device holds: exactly what the fork uploads, filtered for what may be synced
     * at all, and — when a server merges the upload — for what it may carry (no unnamed source).
     */
    private suspend fun settingsItems(
        sourceIds: Set<Long>,
        options: BackupOptions,
        syncOptions: SyncSettings,
        forServerMerge: Boolean,
    ): SettingsItems {
        val settings = SettingsItems(
            sources = backupCreator.backupSources(sourceIds),
            preferences = filterSyncableAppPreferences(
                backupCreator.backupAppPreferences(options),
                syncOptions.syncPinnedSources,
            ),
            sourcePreferences = backupCreator.backupSourcePreferences(options),
            extensionStores = backupCreator.backupExtensionStores(options),
            savedSearches = backupCreator.backupSavedSearches(options),
        )
        return if (forServerMerge) settings.forServerMerge() else settings
    }

    /**
     * Records what was synced for the merged settings, so the next run uploads only what changed
     * afterwards. Settling is a no-op unless this run used a server that merges the upload, and it is
     * called only on a success exit: a run that never reached the server settles nothing.
     */
    private inner class SettingsSettlement(
        private val asDelta: Boolean,
        private val record: SettingsRecord?,
        private val coverage: Set<String>,
        private val upload: SettingsUpload,
        private val localBefore: SettingsItems,
        private val syncOptions: SyncSettings,
        private val backupOptions: BackupOptions,
    ) {
        suspend fun settle(
            remoteBackup: Backup,
            restored: Boolean,
            answerIsFull: Boolean,
            // KNS --> What a merge on this device left in Google Drive
            sent: Map<ItemId, String>? = null,
            // KNS <--
        ) {
            if (!asDelta) return
            // Only an applied restore made the answer's settings the device's own.
            val answeredItems = if (restored) {
                remoteBackup.settingsItems().forServerMerge()
                    // KUN -->
                    // Keys of a disabled settings section are not settled from the answer.
                    .withEnabledSectionPreferences(syncOptions.appSettings, syncOptions.sourceSettings)
                // KUN <--
            } else {
                SettingsItems()
            }
            val answered = answeredItems.fingerprints(ProtoBuf)
            val before = localBefore.fingerprints(ProtoBuf)
            val after = if (answered.isEmpty()) {
                before
            } else {
                // A setting changed between the restore and this read is recorded as it is now, so
                // the change is uploaded next run instead of being lost.
                val sourceIds = (localBefore.sources + answeredItems.sources).mapTo(mutableSetOf()) { it.sourceId }
                settingsItems(sourceIds, backupOptions, syncOptions, forServerMerge = true).fingerprints(ProtoBuf)
            }
            syncPreferences.setSyncedSettings(
                settledSettings(record, coverage, /* KNS --> */ sent ?: /* KNS <-- */ upload.sent, answered, before, after, answerIsFull),
            )
        }
    }

    companion object {
        // KUN -->
        /** Bounded retries if a pending tombstone queue changes while candidates are queried. */
        private const val MAX_TOMBSTONE_SWEEP_ATTEMPTS = 3
        // KUN <--
        private val NON_SYNCABLE_PREFERENCE_KEYS = setOf(
            "categorized_display",
            // Local unmapped category IDs
            "pref_filter_upcoming_included_categories",
            "pref_filter_upcoming_excluded_categories",
            "pref_filter_updates_included_categories",
            "pref_filter_updates_excluded_categories",
            "discord_rpc_incognito_categories",
            "eh_enabled_categories",
            // Biometrics & screen privacy
            "use_biometric_lock",
            "lock_app_after",
            "secure_screen_v2",
            // Hardware & display profiles (file URIs or device GPU constraints)
            "pref_high_quality_renderer_key",
            "pref_display_profile_key",
            "pref_always_decode_long_strip_with_ssiv",
            // WebGPU shaders are files in this device's filesDir; syncing their names would point
            // the other device at files it does not have (prune() then deletes the entries).
            "webgpu_image_filters",
            "webgpu_tile_filters",
            // Removed from the app; upgraded installs still carry the stale value.
            "split_tall_images",
            // Form factor & device layout
            "tablet_ui_mode",
            "pref_library_columns_portrait_key",
            "pref_library_columns_landscape_key",
            "pref_dual_page_view",
            "pref_dual_page_split",
            "pref_dual_page_rotate",
            "page_layout",
            "pref_default_orientation_type_key",
            "cutout_short",
            "webgpu_cutout_mode",
            "webgpu_dual_cutout_mode",
            // Network & battery constraints
            "pref_download_only_over_wifi_key",
            "pref_reader_load_ahead_only_over_wifi",
            "library_update_restriction",
            // Sync engine service selector & credentials
            "sync_service",
            "connection_sync_client_host",
            "connection_sync_client_api_key",
        )

        /**
         * Restore options for a sync run.
         *
         * Pinned sources are only replaced when the server merged the upload for us (SyncYomi
         * protocol v2): Google Drive, WebDAV and SyncYomi v1 merge preferences locally with the
         * remote value winning whenever both sides carry the key, so a local pin or un-pin is
         * discarded there and the server's set is the only one the restore sees. Replacing in that
         * case would delete local pins the server does not know about; the restorer therefore
         * unions instead, which never removes a local pin.
         */
        internal fun syncRestoreOptions(syncOptions: SyncSettings, protocolV2: Boolean): RestoreOptions {
            return RestoreOptions(
                appSettings = syncOptions.appSettings,
                sourceSettings = syncOptions.sourceSettings,
                libraryEntries = syncOptions.libraryEntries,
                categories = syncOptions.categories,
                extensionStores = syncOptions.extensionStores,
                savedSearchesFeeds = syncOptions.savedSearchesFeeds,
                // KUN -->
                sourceCategories = syncOptions.sourceCategories,
                // KUN <--
                tracking = syncOptions.tracking,
                history = syncOptions.history,
                customInfo = syncOptions.customInfo,
                skipPinnedSources = !syncOptions.syncPinnedSources,
                replacePinnedSources = syncOptions.syncPinnedSources && protocolV2,
            )
        }

        // KUN -->
        // Whether a sync answer lists the complete saved-search order of every source it covers:
        // a non-v2 upload carries everything, and a full v2 answer lists every search, while a v2
        // delta only carries the searches that changed and must not renumber the rest.
        internal fun savedSearchOrderComplete(protocolV2: Boolean, full: Boolean): Boolean = !protocolV2 || full
        // KUN <--

        /**
         * App preferences that are safe to upload in a sync. Pinned sources are device-local unless
         * the user enabled [SyncSettings.syncPinnedSources]; manual/file backups do not use this
         * filter and still contain them.
         */
        internal fun filterSyncableAppPreferences(
            preferences: List<BackupPreference>,
            syncPinnedSources: Boolean,
        ): List<BackupPreference> {
            return preferences.filterNot {
                it.key in NON_SYNCABLE_PREFERENCE_KEYS ||
                    it.key.startsWith("connection_webdav_") ||
                    it.key.startsWith("pref_connections_password_") ||
                    it.key in LibraryPreferences.categoryPreferenceKeys ||
                    it.key in DownloadPreferences.categoryPreferenceKeys ||
                    (!syncPinnedSources && it.key == SourcePreferences.PINNED_SOURCES_PREF_KEY)
            }
        }

        /**
         * Drops the pinned-source preference from a server preference list when this device does
         * not sync it. Applying the same filter to the uploaded list and to the server payload
         * makes the change comparison converge after one sync instead of reporting the stale remote
         * key as a difference forever.
         */
        internal fun withoutDeviceLocalPinnedSources(
            preferences: List<BackupPreference>,
            syncPinnedSources: Boolean,
        ): List<BackupPreference> {
            if (syncPinnedSources) return preferences
            return preferences.filterNot { it.key == SourcePreferences.PINNED_SOURCES_PREF_KEY }
        }

        /** Whether the server's app preferences differ from what this device uploaded. */
        internal fun hasSyncPreferenceChanges(
            remotePreferences: List<BackupPreference>,
            uploadedPreferences: List<BackupPreference>,
            syncPinnedSources: Boolean,
            // KUN -->
            appSettings: Boolean = true,
            sourceSettings: Boolean = true,
            // KUN <--
        ): Boolean {
            // KUN -->
            val remote = withoutDeviceLocalPinnedSources(
                filterAppPreferencesBySections(remotePreferences, appSettings, sourceSettings),
                syncPinnedSources,
            )
            val uploaded = filterAppPreferencesBySections(uploadedPreferences, appSettings, sourceSettings)
            return remote.isNotEmpty() && remote != uploaded
            // KUN <--
        }
    }
    // KUN <--
}

// KUN -->
/**
 * Local manga indexed by normalized identity, so a legacy Hitomi row matches the canonical key a
 * remote entry now carries.
 */
internal fun localMangaIndexByNormalizedKey(manga: List<Manga>): Map<Pair<Long, String>, Manga> =
    manga.associateBy { normalizedMangaKey(it.source, it.url) }

/**
 * Normalizes a remote [BackupManga]'s Hitomi identity in place and returns its normalized lookup
 * key: a legacy remote URL matches the canonical local row and the restored object converges.
 */
internal fun normalizedRemoteMangaKey(manga: BackupManga): Pair<Long, String> {
    manga.normalizeHitomiIdentity()
    return normalizedMangaKey(manga.source, manga.url)
}

/**
 * Whether a raw remote non-favorite entry may clear the matched local favorite.
 *
 * A Hitomi legacy alias (old in-app id or non-canonical URL) must never unfavorite a live
 * canonical local favorite; an unfavorite is only authoritative when the remote entry already
 * carried the canonical identity, or the local row is not that live canonical favorite. Every
 * non-Hitomi entry keeps its exact unfavorite behavior.
 */
internal fun nonFavoriteUnfavoriteAllowed(
    remoteSource: Long,
    remoteUrl: String,
    localSource: Long,
    localUrl: String,
    localFavorite: Boolean,
): Boolean {
    if (!HitomiIdentity.isHitomiSourceId(remoteSource)) return true
    val (canonicalSource, canonicalUrl) = HitomiIdentity.normalizeIdentity(remoteSource, remoteUrl)
    val remoteIsCanonical = remoteSource == canonicalSource && remoteUrl == canonicalUrl
    if (remoteIsCanonical) return true
    val localIsLiveCanonical = localFavorite &&
        localSource == canonicalSource &&
        localUrl == canonicalUrl
    return !localIsLiveCanonical
}

// KUN -->
/**
 * The per-entry favorite-restore gate: a local row the user unfavorited more recently than the
 * remote favorite's timestamp keeps its local state — re-adding the manga would undo that
 * decision — and otherwise the entry is restored when the row is absent or [differs] says the
 * entry changed. [differs] is the per-entry comparison, consulted lazily: a row this gate skips
 * costs no database reads. Pure, so the decision is pinnable without a database.
 */
internal suspend fun favoriteRestoreWanted(
    localManga: Manga?,
    remoteFavTime: Long?,
    differs: suspend (Manga) -> Boolean,
): Boolean {
    val localFavTime = localManga?.favoriteModifiedAt
    val localUnfavoritedMoreRecently = localManga != null &&
        !localManga.favorite &&
        localFavTime != null &&
        (remoteFavTime == null || localFavTime > remoteFavTime)
    return !localUnfavoritedMoreRecently && (localManga == null || differs(localManga))
}

// KNS -->
/** The categories as the user sees them: two devices can number the same order differently. */
private fun List<BackupCategory>.shape() = sortedBy { it.order }.map {
    listOf(it.uid, it.name, it.flags, it.version, it.parentUid)
}

private fun Backup.settingsDigest(): String {
    val settings = Backup(
        backupSources = backupSources,
        backupPreferences = backupPreferences,
        backupSourcePreferences = backupSourcePreferences,
        backupExtensionStores = backupExtensionStores,
        backupSavedSearches = backupSavedSearches,
        backupFeeds = backupFeeds,
    )
    val bytes = ProtoBuf.encodeToByteArray(Backup.serializer(), settings)
    if (bytes.isEmpty()) return ""
    return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
}

/** The only fields of a remote entry that decide whether it leaves the library. */
@Serializable
internal class FavoriteState(
    @ProtoNumber(1) val source: Long = 0,
    @ProtoNumber(2) val url: String = "",
    @ProtoNumber(100) val favorite: Boolean = true,
    @ProtoNumber(107) val favoriteModifiedAt: Long? = null,
    @ProtoNumber(109) val version: Long = 0,
)

private fun BackupManga.favoriteState() = FavoriteState(source, url, favorite, favoriteModifiedAt, version)
// KNS <--

/**
 * Clears the manga-payload sections the user disabled from one streaming restore entry, exactly
 * like [clearDisabledSectionsForRestore] did for the whole list: history, tracking and custom
 * info per the sync flags, including the `customInfoIncluded` marker so a cleared section never
 * looks like an explicit "the user removed every override". Categories are gated by
 * `RestoreOptions.categories` upstream and are never touched here. The entry must be one this run
 * decoded itself — streaming entries are fresh instances — so it is cleared in place.
 */
internal fun clearDisabledSectionsForRestoreEntry(
    manga: BackupManga,
    syncOptions: SyncSettings,
): BackupManga {
    if (!syncOptions.history) manga.history = emptyList()
    if (!syncOptions.tracking) manga.tracking = emptyList()
    if (!syncOptions.customInfo) {
        manga.customTitle = null
        manga.customArtist = null
        manga.customAuthor = null
        manga.customThumbnailUrl = null
        manga.customDescription = null
        manga.customGenre = null
        manga.customStatus = 0
        manga.customInfoIncluded = false
    }
    return manga
}
// KUN <--

/**
 * The live local manga rows as tombstone keys with their own modification times.
 * `SyncPreferences.cancelDeletedMangaForNewerRows` expands each key to raw and canonical Hitomi
 * aliases and cancels only a queued tombstone this row is strictly newer than, so a fresh deletion
 * tombstone is never lost to a pre-deletion snapshot.
 */
internal fun liveMangaTombstoneRows(mangas: List<Manga>): List<LiveTombstoneKey> =
    mangas.map { LiveTombstoneKey(mangaTombstoneKey(it.source, it.url), it.lastModifiedAt) }

/**
 * The live local chapter rows as tombstone keys with their own modification times, built from the
 * owning manga's row identity. `SyncPreferences.cancelDeletedChaptersForNewerRows` expands each key
 * to raw and canonical Hitomi aliases and cancels only an older queued tombstone.
 */
internal fun liveChapterTombstoneRows(mangas: List<Manga>, chapters: List<Chapter>): List<LiveTombstoneKey> {
    val mangaById = mangas.associateBy { it.id }
    return chapters.mapNotNull { chapter ->
        val manga = mangaById[chapter.mangaId] ?: return@mapNotNull null
        LiveTombstoneKey(
            chapterTombstoneKey(manga.source, manga.url, chapter.url),
            chapter.lastModifiedAt,
        )
    }
}
// KUN <--
