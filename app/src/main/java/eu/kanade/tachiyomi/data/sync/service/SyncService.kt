package eu.kanade.tachiyomi.data.sync.service

import android.content.Context
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.create.filterAppPreferencesBySections
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.sync.ItemId
import eu.kanade.tachiyomi.data.sync.drive.DriveSyncResult
import eu.kanade.tachiyomi.data.sync.normalizeHitomiIdentity
import eu.kanade.tachiyomi.data.sync.siblingNameKey
import komikun.backup.copyForMutation
import komikun.hitomi.coalesceHitomiBackupMangas
import komikun.sync.BackupLimits
import komikun.sync.StagedBackup
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import logcat.logcat
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// KUN -->
@Serializable
internal data class SyncData(
    val deviceId: String = "",
    val backup: Backup? = null,
    /**
     * The payload as a staged file (entries streamed one at a time), the streaming-shaped
     * alternative to [backup]. A sync path that carries one never materializes the library: the
     * file is read entry by entry, written back streaming and uploaded as raw bytes.
     */
    @Transient
    val stagedBackup: StagedBackup? = null,
    // KNS -->
    /** The settings changed here since the last sync, for a merge made on this device. */
    @Transient
    val changedSettings: Set<ItemId> = emptySet(),
    // KNS <--
)
// KUN <--

/**
 * Outcome of [SyncService.doSync].
 *
 * @property backup what the caller should restore; null when the sync failed.
 * @property changed false when the remote had nothing new for us and the restore can be skipped.
 * @property protocolV2 true when the server merged for us (SyncYomi protocol v2).
 */
// KUN -->
// internal so the internal StagedBackup can appear in these signatures
internal data class SyncResult(
    val backup: Backup?,
    val changed: Boolean,
    val protocolV2: Boolean,
    // KUN -->
    val cursor: Long? = null,
    val pendingDeletedCategories: Set<String> = emptySet(),
    // KUN -->
    val pendingDeletedSourceCategories: Set<String> = emptySet(),
    // KUN <--
    val fullSyncRequested: Boolean = false,
    /** HTTP status of a failed request, when the service reported one. */
    val failureStatus: Int? = null,
    /** True when retrying the same request cannot succeed (e.g. the forced payload exceeds a body limit). */
    val permanentFailure: Boolean = false,
    /**
     * The failure behind a null [backup], so the caller can tell a connectivity failure the next run
     * may get past from one that will not (see [eu.kanade.tachiyomi.data.sync.SyncOutcome]).
     */
    val failure: Throwable? = null,
    /**
     * The payload as a staged file (entries streamed one at a time), the streaming-shaped
     * alternative to [backup]: a success path returns either this or [backup], never an empty
     * staged payload as "unchanged".
     */
    val stagedBackup: StagedBackup? = null,
    /**
     * True when there was no remote payload and this run only pushed the local one back, so the
     * caller can skip the restore: nothing arrived from the remote to apply.
     */
    val localEcho: Boolean = false,
    // KUN <--
    // KNS -->
    /** Set when this device merged with the Google Drive file itself; the payload then only holds what differs here. */
    val driveSync: DriveSyncResult? = null,
    // KNS <--
)
// KUN <--

// KUN -->
// internal so the internal StagedBackup can appear in these signatures
internal abstract class SyncService(
    val context: Context,
    val json: Json,
    val syncPreferences: SyncPreferences,
) {
// KUN <--
    /**
     * @param full true when [syncData] carries the complete library rather than a delta.
     * @param itemsMode true when the server lists the client-defined items capability, so a source
     * category rides the item store instead of the legacy field. Ignored by services without items.
     */
    abstract suspend fun doSync(
        syncData: SyncData,
        full: Boolean,
        itemsMode: Boolean,
        // KUN -->
        /** The `X-Sync-Known-Fields` value for a merging upload, or null when the server keeps no fields. */
        knownFields: String?,
        // KUN <--
    ): SyncResult

    /**
     * Whether the next upload has to carry the complete library. Services without delta support always do.
     */
    open suspend fun needsFullSync(): Boolean = true

    /**
     * Merges the local and remote sync data into a single JSON string.
     *
     * @param localSyncData The SData containing the local sync data.
     * @param remoteSyncData The SData containing the remote sync data.
     * @return The JSON string containing the merged sync data.
     */
    protected fun mergeSyncData(localSyncData: SyncData, remoteSyncData: SyncData): SyncData {
        // KUN -->
        val syncSettings = syncPreferences.getSyncSettings()

        val mergedCategoriesList = if (!syncSettings.categories) {
            remoteSyncData.backup?.backupCategories.orEmpty()
        } else {
            mergeCategoriesLists(localSyncData.backup?.backupCategories, remoteSyncData.backup?.backupCategories)
        }

        val mergedMangaList = if (!syncSettings.libraryEntries && !syncSettings.readEntries) {
            remoteSyncData.backup?.backupManga.orEmpty()
        } else {
            mergeMangaLists(
                localSyncData.backup?.backupManga,
                remoteSyncData.backup?.backupManga,
                localSyncData.backup?.backupCategories ?: emptyList(),
                remoteSyncData.backup?.backupCategories ?: emptyList(),
                mergedCategoriesList,
            )
        }

        val mergedSourcesList =
            mergeSourcesLists(localSyncData.backup?.backupSources, remoteSyncData.backup?.backupSources)

        // KUN -->
        // Merge only the local app preferences whose settings section is enabled; the remote list
        // still wins on conflicts and keeps its non-title preferences. With both sections off the
        // remote list is returned untouched.
        val mergedPreferencesList = if (!syncSettings.appSettings && !syncSettings.sourceSettings) {
            remoteSyncData.backup?.backupPreferences.orEmpty()
        } else {
            mergePreferencesLists(
                filterAppPreferencesBySections(
                    localSyncData.backup?.backupPreferences.orEmpty(),
                    syncSettings.appSettings,
                    syncSettings.sourceSettings,
                ),
                remoteSyncData.backup?.backupPreferences,
            )
        }
        // KUN <--

        val mergedSourcePreferencesList = if (!syncSettings.sourceSettings) {
            remoteSyncData.backup?.backupSourcePreferences.orEmpty()
        } else {
            mergeSourcePreferencesLists(
                localSyncData.backup?.backupSourcePreferences,
                remoteSyncData.backup?.backupSourcePreferences,
            )
        }

        // SY -->
        val mergedSavedSearchesList = if (!syncSettings.savedSearchesFeeds) {
            remoteSyncData.backup?.backupSavedSearches.orEmpty()
        } else {
            mergeSavedSearchesLists(
                localSyncData.backup?.backupSavedSearches,
                remoteSyncData.backup?.backupSavedSearches,
            )
        }
        // KUN -->
        val mergedSourceCategoriesList = if (!syncSettings.sourceCategories) {
            remoteSyncData.backup?.backupSourceCategories.orEmpty()
        } else {
            mergeSourceCategoriesLists(
                localSyncData.backup?.backupSourceCategories,
                remoteSyncData.backup?.backupSourceCategories,
            )
        }
        // KUN <--
        // SY <--

        val mergedExtensionStoresList = if (!syncSettings.extensionStores) {
            remoteSyncData.backup?.backupExtensionStores.orEmpty()
        } else {
            mergeExtensionStoresLists(
                localSyncData.backup?.backupExtensionStores,
                remoteSyncData.backup?.backupExtensionStores,
            )
        }

        val mergedFeedsList = if (!syncSettings.savedSearchesFeeds) {
            remoteSyncData.backup?.backupFeeds.orEmpty()
        } else {
            mergeFeedsLists(
                localSyncData.backup?.backupFeeds,
                remoteSyncData.backup?.backupFeeds,
            )
        }

        // Create the merged Backup object
        val mergedBackup = Backup(
            backupManga = mergedMangaList,
            backupCategories = mergedCategoriesList,
            backupSources = mergedSourcesList,
            backupPreferences = mergedPreferencesList,
            backupSourcePreferences = mergedSourcePreferencesList,
            backupExtensionStores = mergedExtensionStoresList,

            // SY -->
            backupSavedSearches = mergedSavedSearchesList,
            // KUN -->
            backupSourceCategories = mergedSourceCategoriesList,
            // KUN <--
            // SY <--
            // KMK -->
            backupFeeds = mergedFeedsList,
            // KMK <--
        )
        // KUN <--

        // Create the merged SData object
        return SyncData(
            deviceId = syncPreferences.uniqueDeviceID(),
            backup = mergedBackup,
        )
    }

    // KUN -->
    /** A fresh destination file in the system temp directory for a staged payload of this run. */
    protected fun newStagedFile(prefix: String): File = File.createTempFile(prefix, ".proto")

    /**
     * The staged payload of [syncData]: its staged file when it carries one, else its in-memory
     * [SyncData.backup] staged into a fresh temp file. Throws when it carries neither. A payload
     * staged here is owned by the caller, which cleans it up when it is no longer needed.
     */
    protected fun stagedPayloadOf(syncData: SyncData): StagedBackup {
        syncData.stagedBackup?.let { return it }
        val backup = syncData.backup ?: throw IllegalStateException("Sync data carries no payload")
        return StagedBackup.stageBackup(backup, newStagedFile("sync-staged"), ProtoBuf)
    }

    /**
     * The streaming-shaped merge for the legacy local-merge services (SyncYomi v1, Google Drive,
     * WebDAV): the same semantics as [mergeSyncData], but the local and remote manga entries are
     * coalesced, indexed on disk and merged one entry at a time, so neither side's library is ever
     * held in memory. The merged payload is staged at [destination]. A settings-only sync (neither
     * library nor read entries) takes the remote list as-is without coalescing or indexing, so it
     * does no full-library disk pass.
     *
     * The metadata lists go through [mergeSyncData] on metadata-only backups, so every metadata
     * decision is the exact list-based one. The manga entries reproduce [mergeMangaLists]: each
     * side is coalesced with [coalesceHitomiBackupMangas] semantics first, duplicate non-Hitomi
     * keys keep the last value at the first occurrence's position (associateBy), and the output
     * order is the local keys in their order followed by the remote-only keys in remote order.
     *
     * When the merge fails, [destination] is deleted — as is every temp file the merge created:
     * the caller only uses a destination on success.
     */
    protected suspend fun mergeStagedSyncData(
        localSyncData: SyncData,
        remoteSyncData: SyncData,
        destination: File,
    ): SyncData {
        // Every file this merge creates is tracked in a nullable var and released in the finally,
        // so a failure at any step — including an OutOfMemoryError — leaks nothing. A tracker
        // stays null for a caller-owned staged input, which the merge does not close.
        var ownedLocalStaged: StagedBackup? = null
        var ownedRemoteStaged: StagedBackup? = null
        var ownedLocalCoalesced: StagedBackup? = null
        var ownedRemoteCoalesced: StagedBackup? = null
        var ownedLocalIndex: EntryIndex? = null
        var ownedRemoteIndex: EntryIndex? = null
        try {
            val local = localSyncData.stagedBackup
                ?: stagedPayloadOf(localSyncData).also { ownedLocalStaged = it }
            val remote = remoteSyncData.stagedBackup
                ?: stagedPayloadOf(remoteSyncData).also { ownedRemoteStaged = it }

            val syncSettings = syncPreferences.getSyncSettings()

            // Metadata: the exact list-based merge, on backups that carry no entries. StagedBackup
            // metadata never carries manga entries, so the merged result's entry list is empty too.
            val mergedMetadata = mergeSyncData(
                SyncData(backup = local.metadata),
                SyncData(backup = remote.metadata),
            ).backup!!

            val parent = destination.absoluteFile.parentFile
                ?: throw IOException("Merge destination has no parent directory: $destination")
            parent.mkdirs()
            val entries: Flow<BackupManga> = if (!syncSettings.libraryEntries && !syncSettings.readEntries) {
                // A settings-only sync manages neither side's entries: the remote list rides through
                // untouched (no coalescing, no dedupe, remote order). Deciding this before the
                // coalesce means neither side is read to disk for entries, so a settings-only sync
                // does no full-library disk pass.
                remote.entries()
            } else {
                val localCoalesced = local.coalesceTo(
                    File.createTempFile("sync-merge-local", ".proto", parent),
                    ProtoBuf,
                    completeChapterList = false,
                )
                ownedLocalCoalesced = localCoalesced
                val remoteCoalesced = remote.coalesceTo(
                    File.createTempFile("sync-merge-remote", ".proto", parent),
                    ProtoBuf,
                    completeChapterList = false,
                )
                ownedRemoteCoalesced = remoteCoalesced
                val localIndex = EntryIndex.build(localCoalesced)
                ownedLocalIndex = localIndex
                val remoteIndex = EntryIndex.build(remoteCoalesced)
                ownedRemoteIndex = remoteIndex
                flow {
                    val lastSyncTime = syncPreferences.lastSyncTimestamp.get().milliseconds.inWholeSeconds
                    val syncingChapters = syncPreferences.getSyncSettings().chapters
                    val localCategoriesMapByOrder = local.metadata.backupCategories.associateBy { it.order }
                    val remoteCategoriesMapByOrder = remote.metadata.backupCategories.associateBy { it.order }
                    val mergedCategoriesMapByName = mergedMetadata.backupCategories.associateBy { it.name }

                    // The list path's key order: local keys in their order, then remote-only keys in
                    // remote order, distinct — the same order a LinkedHashSet union keeps.
                    val keys = LinkedHashSet(localIndex.keys)
                    keys += remoteIndex.keys
                    for (key in keys) {
                        val merged = mergeMangaPair(
                            local = localIndex.read(key),
                            remote = remoteIndex.read(key),
                            lastSyncTime = lastSyncTime,
                            syncingChapters = syncingChapters,
                            localCategoriesMapByOrder = localCategoriesMapByOrder,
                            remoteCategoriesMapByOrder = remoteCategoriesMapByOrder,
                            mergedCategoriesMapByName = mergedCategoriesMapByName,
                        )
                        if (merged != null) emit(merged)
                    }
                }
            }
            val staged = StagedBackup.stageLocal(
                destination = destination,
                protoBuf = ProtoBuf,
                entries = entries,
                since = null,
                coalesceHitomi = false,
                metadataFor = { _, _ -> mergedMetadata },
            )
            return SyncData(
                deviceId = syncPreferences.uniqueDeviceID(),
                stagedBackup = staged,
            )
        } catch (e: Throwable) {
            // The merge failed: whatever the destination holds (the empty file the caller created,
            // or a partially staged payload) belongs to this run — the caller only uses a
            // destination on success. Throwable, not Exception: an OutOfMemoryError must not
            // leave it behind either.
            destination.delete()
            throw e
        } finally {
            ownedLocalIndex?.close()
            ownedRemoteIndex?.close()
            ownedLocalCoalesced?.close()
            ownedRemoteCoalesced?.close()
            // A payload staged here from an in-memory backup is ours to clean up; a staged input
            // belongs to the caller (its tracker stays null).
            ownedLocalStaged?.close()
            ownedRemoteStaged?.close()
        }
    }
    // KUN <--

    /**
     * Merges two lists of BackupManga objects, selecting the most recent manga based on the lastModifiedAt value.
     * If lastModifiedAt is null for a manga, it treats that manga as the oldest possible for comparison purposes.
     * This function is designed to reconcile local and remote manga lists, ensuring the most up-to-date manga is retained.
     *
     * @param localMangaList The list of local BackupManga objects or null.
     * @param remoteMangaList The list of remote BackupManga objects or null.
     * @return A list of BackupManga objects, each representing the most recent version of the manga from either local or remote sources.
     *
     * KUN -->
     * The input lists, entries and child chapters/categories are never mutated: coalescing,
     * chapter merging and category remapping return new entries (see `copyForMutation`).
     * KUN <--
     */
    private fun mergeMangaLists(
        localMangaList: List<BackupManga>?,
        remoteMangaList: List<BackupManga>?,
        localCategories: List<BackupCategory>,
        remoteCategories: List<BackupCategory>,
        mergedCategories: List<BackupCategory>,
    ): List<BackupManga> {
        val logTag = "MergeMangaLists"

        // KUN -->
        // Coalesce duplicate Hitomi entries on each side into new canonical instances before
        // keying, so duplicates cannot drop data and the caller's list elements stay untouched.
        val localMangaListSafe = coalesceHitomiBackupMangas(localMangaList.orEmpty())
        val remoteMangaListSafe = coalesceHitomiBackupMangas(remoteMangaList.orEmpty())
        // KUN <--

        logcat(LogPriority.DEBUG, logTag) {
            "Starting merge. Local list size: ${localMangaListSafe.size}, Remote list size: ${remoteMangaListSafe.size}"
        }

        // KUN -->
        fun mangaCompositeKey(manga: BackupManga): String {
            return "${manga.source}|${manga.url}"
        }
        // KUN <--

        // Create maps using composite keys
        val localMangaMap = localMangaListSafe.associateBy { mangaCompositeKey(it) }
        val remoteMangaMap = remoteMangaListSafe.associateBy { mangaCompositeKey(it) }

        val localCategoriesMapByOrder = localCategories.associateBy { it.order }
        val remoteCategoriesMapByOrder = remoteCategories.associateBy { it.order }
        val mergedCategoriesMapByName = mergedCategories.associateBy { it.name }

        // KUN -->
        fun updatedCategories(
            categories: List<Long>,
            theMap: Map<Long, BackupCategory>,
        ): List<Long> = categories.mapNotNull {
            theMap[it]?.let { category ->
                mergedCategoriesMapByName[category.name]?.order
            }
        }

        fun updateCategories(theManga: BackupManga, theMap: Map<Long, BackupCategory>) {
            theManga.categories = updatedCategories(theManga.categories, theMap)
        }
        // KUN <--

        logcat(LogPriority.DEBUG, logTag) {
            "Starting merge. Local list size: ${localMangaListSafe.size}, Remote list size: ${remoteMangaListSafe.size}"
        }

        // KUN -->
        // Read the merge inputs once for the whole list: neither the last-sync timestamp nor the
        // chapter setting changes mid-merge, and the streaming merge reads them the same way.
        val lastSyncTime = syncPreferences.lastSyncTimestamp.get().milliseconds.inWholeSeconds
        val syncingChapters = syncPreferences.getSyncSettings().chapters
        // KUN <--

        val mergedList = (localMangaMap.keys + remoteMangaMap.keys).distinct().mapNotNull { compositeKey ->
            // KUN -->
            mergeMangaPair(
                local = localMangaMap[compositeKey],
                remote = remoteMangaMap[compositeKey],
                lastSyncTime = lastSyncTime,
                syncingChapters = syncingChapters,
                localCategoriesMapByOrder = localCategoriesMapByOrder,
                remoteCategoriesMapByOrder = remoteCategoriesMapByOrder,
                mergedCategoriesMapByName = mergedCategoriesMapByName,
            )
            // KUN <--
        }

        // Counting favorites and non-favorites
        val (favorites, nonFavorites) = mergedList.partition { it.favorite }

        logcat(LogPriority.DEBUG, logTag) {
            "Merge completed. Total merged manga: ${mergedList.size}, Favorites: ${favorites.size}, " +
                "Non-Favorites: ${nonFavorites.size}"
        }

        return mergedList
    }

    // KUN -->
    /**
     * The per-entry merge [mergeMangaLists] applies to one composite key, shared with the streaming
     * merge ([mergeStagedSyncData]) so both paths keep the exact same semantics: timestamp-gated
     * drops of entries missing from one side, the version-based winner with merged chapters,
     * category remapping onto the merged categories, and the library-state override.
     */
    private fun mergeMangaPair(
        local: BackupManga?,
        remote: BackupManga?,
        lastSyncTime: Long,
        syncingChapters: Boolean,
        localCategoriesMapByOrder: Map<Long, BackupCategory>,
        remoteCategoriesMapByOrder: Map<Long, BackupCategory>,
        mergedCategoriesMapByName: Map<String, BackupCategory>,
    ): BackupManga? {
        val logTag = "MergeMangaLists"

        fun updatedCategories(
            categories: List<Long>,
            theMap: Map<Long, BackupCategory>,
        ): List<Long> = categories.mapNotNull {
            theMap[it]?.let { category ->
                mergedCategoriesMapByName[category.name]?.order
            }
        }

        fun updateCategories(theManga: BackupManga, theMap: Map<Long, BackupCategory>) {
            theManga.categories = updatedCategories(theManga.categories, theMap)
        }

        // New version comparison logic
        return when {
            local != null && remote == null -> {
                // SY -->
                // KUN -->
                if (lastSyncTime == 0L || local.lastModifiedAt == 0L || local.lastModifiedAt > lastSyncTime) {
                    // KUN <--
                    // KUN -->
                    val merged = local.copyForMutation()
                    updateCategories(merged, localCategoriesMapByOrder)
                    merged
                    // KUN <--
                } else {
                    logcat(LogPriority.DEBUG, logTag) { "Dropping local manga deleted on remote: ${local.title}." }
                    null
                }
                // SY <--
            }
            local == null && remote != null -> {
                // SY -->
                // KUN -->
                if (lastSyncTime == 0L || remote.lastModifiedAt == 0L || remote.lastModifiedAt > lastSyncTime) {
                    // KUN <--
                    // KUN -->
                    val merged = remote.copyForMutation()
                    updateCategories(merged, remoteCategoriesMapByOrder)
                    merged
                    // KUN <--
                } else {
                    logcat(LogPriority.DEBUG, logTag) { "Dropping deleted remote manga: ${remote.title}." }
                    null
                }
                // SY <--
            }
            local != null && remote != null -> {
                // Compare versions to decide which manga to keep
                // KUN -->
                /* KMK --> */ val localWins = /* KMK <-- */ local.version >= remote.version
                val merged = (if (localWins) local else remote).copyForMutation()
                merged.chapters = mergeChapters(local.chapters, remote.chapters, lastSyncTime, syncingChapters)
                updateCategories(
                    merged,
                    if (localWins) localCategoriesMapByOrder else remoteCategoriesMapByOrder,
                )
                if (localWins) {
                    logcat(LogPriority.DEBUG, logTag) {
                        "Keeping local version of ${local.title} with merged chapters."
                    }
                } else {
                    logcat(LogPriority.DEBUG, logTag) {
                        "Keeping remote version of ${remote.title} with merged chapters."
                    }
                }
                // KMK -->
                // A library update bumps the version of an entry without touching its library state, so the
                // version alone can undo an add or a removal made later on the other device. Take the
                // library state from the side that changed it last.
                val other = if (localWins) remote else local
                val otherCategoriesMap = if (localWins) remoteCategoriesMapByOrder else localCategoriesMapByOrder
                if ((other.favoriteModifiedAt ?: 0L) > (merged.favoriteModifiedAt ?: 0L)) {
                    logcat(LogPriority.DEBUG, logTag) {
                        "Taking the library state of ${merged.title} from the side that changed it last."
                    }
                    merged.favorite = other.favorite
                    merged.favoriteModifiedAt = other.favoriteModifiedAt
                    merged.dateAdded = other.dateAdded
                    merged.categories = updatedCategories(other.categories, otherCategoriesMap)
                }
                merged
                // KUN <--
                // KMK <--
            }
            else -> null // No manga found for key
        }
    }
    // KUN <--

/**
     * Merges two lists of BackupChapter objects, selecting the most recent chapter based on the lastModifiedAt value.
     * If lastModifiedAt is null for a chapter, it treats that chapter as the oldest possible for comparison purposes.
     * This function is designed to reconcile local and remote chapter lists, ensuring the most up-to-date chapter is retained.
     *
     * @param localChapters The list of local BackupChapter objects.
     * @param remoteChapters The list of remote BackupChapter objects.
     * @return A list of BackupChapter objects, each representing the most recent version of the chapter from either local or remote sources.
     *
     * - This function is used in scenarios where local and remote chapter lists need to be synchronized.
     * - It iterates over the union of the URLs from both local and remote chapters.
     * - For each URL, it compares the corresponding local and remote chapters based on the lastModifiedAt value.
     * - If only one source (local or remote) has the chapter for a URL, that chapter is used.
     * - If both sources have the chapter, the one with the more recent lastModifiedAt value is chosen.
     * - If lastModifiedAt is null or missing, the chapter is considered the oldest for safety, ensuring that any chapter with a valid timestamp is preferred.
     * - The resulting list contains the most recent chapters from the combined set of local and remote chapters.
     */
    private fun mergeChapters(
        localChapters: List<BackupChapter>,
        remoteChapters: List<BackupChapter>,
        lastSyncTime: Long,
        syncingChapters: Boolean,
    ): List<BackupChapter> {
        val logTag = "MergeChapters"

        // SY -->
        if (!syncingChapters) {
            // KUN -->
            // Keep the remote chapters' values but return copies, never aliasing input children.
            return remoteChapters.map { it.copyForMutation() }
            // KUN <--
        }
        // SY <--

        // KUN -->
        fun chapterCompositeKey(chapter: BackupChapter): String {
            return chapter.url
        }
        // KUN <--

        val localChapterMap = localChapters.associateBy { chapterCompositeKey(it) }
        val remoteChapterMap = remoteChapters.associateBy { chapterCompositeKey(it) }

        logcat(LogPriority.DEBUG, logTag) {
            "Starting chapter merge. Local chapters: ${localChapters.size}, Remote chapters: ${remoteChapters.size}"
        }

        // Merge both chapter maps based on version numbers
        val mergedChapters = (localChapterMap.keys + remoteChapterMap.keys).distinct().mapNotNull { compositeKey ->
            val localChapter = localChapterMap[compositeKey]
            val remoteChapter = remoteChapterMap[compositeKey]

            logcat(LogPriority.DEBUG, logTag) {
                "Processing chapter key: $compositeKey. Local chapter: ${localChapter != null}, " +
                    "Remote chapter: ${remoteChapter != null}"
            }

            when {
                localChapter != null && remoteChapter == null -> {
                    // SY -->
                    // KUN -->
                    if (lastSyncTime == 0L || localChapter.lastModifiedAt == 0L || localChapter.lastModifiedAt > lastSyncTime) {
                        // KUN <--
                        logcat(LogPriority.DEBUG, logTag) { "Keeping local chapter: ${localChapter.name}." }
                        // KUN -->
                        localChapter.copyForMutation()
                        // KUN <--
                    } else {
                        logcat(LogPriority.DEBUG, logTag) { "Dropping local chapter deleted on remote: ${localChapter.name}." }
                        null
                    }
                    // SY <--
                }
                localChapter == null && remoteChapter != null -> {
                    // SY -->
                    // KUN -->
                    if (lastSyncTime == 0L || remoteChapter.lastModifiedAt == 0L || remoteChapter.lastModifiedAt > lastSyncTime) {
                        // KUN <--
                        logcat(LogPriority.DEBUG, logTag) { "Taking remote chapter: ${remoteChapter.name}." }
                        // KUN -->
                        remoteChapter.copyForMutation()
                        // KUN <--
                    } else {
                        logcat(LogPriority.DEBUG, logTag) { "Dropping deleted remote chapter: ${remoteChapter.name}." }
                        null
                    }
                    // SY <--
                }
                localChapter != null && remoteChapter != null -> {
                    // Use version number to decide which chapter to keep
                    // KUN -->
                    val localWins = localChapter.version >= remoteChapter.version
                    val chosenChapter = (if (localWins) localChapter else remoteChapter).copyForMutation()
                    if (localWins && localChapters.size < remoteChapters.size) {
                        // If there are more chapters on remote, copy the remote sourceOrder so the
                        // input chapter stays untouched.
                        chosenChapter.sourceOrder = remoteChapter.sourceOrder
                    }
                    logcat(LogPriority.DEBUG, logTag) {
                        "Merging chapter: ${chosenChapter.name}. Chosen version from: ${
                            if (localWins) "Local" else "Remote"
                        }, Local version: ${localChapter.version}, Remote version: ${remoteChapter.version}."
                    }
                    chosenChapter
                    // KUN <--
                }
                else -> {
                    logcat(LogPriority.DEBUG, logTag) {
                        "No chapter found for composite key: $compositeKey. Skipping."
                    }
                    null
                }
            }
        }

        logcat(LogPriority.DEBUG, logTag) { "Chapter merge completed. Total merged chapters: ${mergedChapters.size}" }

        return mergedChapters
    }

    /**
     * Merges two lists of SyncCategory objects, prioritizing the category with the most recent order value.
     *
     * @param localCategoriesList The list of local SyncCategory objects.
     * @param remoteCategoriesList The list of remote SyncCategory objects.
     * @return The merged list of SyncCategory objects.
     */
    private fun mergeCategoriesLists(
        localCategoriesList: List<BackupCategory>?,
        remoteCategoriesList: List<BackupCategory>?,
    ): List<BackupCategory> {
        val logTag = "MergeCategories"
        if (localCategoriesList == null) return remoteCategoriesList ?: emptyList()
        if (remoteCategoriesList == null) return localCategoriesList

        val result = mutableListOf<BackupCategory>()
        val processedLocals = mutableSetOf<BackupCategory>()

        val localMapByUid = localCategoriesList.filter { it.uid != 0L }.associateBy { it.uid }
        // KNS --> same names are allowed under different parents
        val localMapByName = localCategoriesList.associateBy { it.siblingNameKey() }
        // KNS <--

        val lastSyncTime = syncPreferences.lastSyncTimestamp.get()

        remoteCategoriesList.forEach { remote ->
            var localMatch: BackupCategory? = null

            // 1. Try match by UID
            if (remote.uid != 0L) {
                localMatch = localMapByUid[remote.uid]
            }

            // 2. Try match by Name (fallback)
            if (localMatch == null) {
                // KNS -->
                localMatch = localMapByName[remote.siblingNameKey()]
                // KNS <--
            }

            if (localMatch != null) {
                processedLocals.add(localMatch)
                // Conflict resolution
                if (localMatch.version >= remote.version) {
                    logcat(LogPriority.DEBUG, logTag) { "Keeping local category: ${localMatch.name} (UID: ${localMatch.uid})" }
                    result.add(localMatch)
                } else {
                    logcat(LogPriority.DEBUG, logTag) { "Keeping remote category: ${remote.name} (UID: ${remote.uid})" }
                    // KUN -->
                    // Preserve Local UID if Remote was 0 without mutating the input category.
                    result.add(
                        if (remote.uid == 0L) {
                            remote.copyForMutation().apply { uid = localMatch.uid }
                        } else {
                            remote
                        },
                    )
                    // KUN <--
                }
            } else {
                val remoteModifiedTimeMillis = remote.lastModifiedAt.seconds.inWholeMilliseconds
                if (lastSyncTime == 0L || remoteModifiedTimeMillis > lastSyncTime) {
                    logcat(LogPriority.DEBUG, logTag) { "Adding new remote category: ${remote.name} (UID: ${remote.uid})" }
                    result.add(remote)
                } else {
                    logcat(LogPriority.DEBUG, logTag) {
                        "Dropping deleted remote category: ${remote.name} (UID: ${remote.uid})"
                    }
                }
            }
        }

        // Add remaining Local Categories
        localCategoriesList.forEach { local ->
            if (local !in processedLocals) {
                val localModifiedTimeMillis = local.lastModifiedAt.seconds.inWholeMilliseconds
                if (lastSyncTime == 0L || localModifiedTimeMillis > lastSyncTime) {
                    logcat(LogPriority.DEBUG, logTag) { "Keeping local only category: ${local.name} (UID: ${local.uid})" }
                    result.add(local)
                } else {
                    logcat(LogPriority.DEBUG, logTag) {
                        "Dropping local category deleted on remote: ${local.name} (UID: ${local.uid})"
                    }
                }
            }
        }

        return result.sortedBy { it.order }
    }

    // KUN -->
    /**
     * Merges two lists of [BackupSourceCategory] objects, matching by uid (name fallback) and
     * resolving conflicts by version (local wins on a tie). New and remote-deleted entries are gated
     * on [SyncPreferences.lastSyncTimestamp], mirroring [mergeCategoriesLists].
     */
    private fun mergeSourceCategoriesLists(
        localCategoriesList: List<BackupSourceCategory>?,
        remoteCategoriesList: List<BackupSourceCategory>?,
    ): List<BackupSourceCategory> {
        val logTag = "MergeSourceCategories"
        if (localCategoriesList == null) return remoteCategoriesList ?: emptyList()
        if (remoteCategoriesList == null) return localCategoriesList

        val result = mutableListOf<BackupSourceCategory>()
        val processedLocals = mutableSetOf<BackupSourceCategory>()

        val localMapByUid = localCategoriesList.filter { it.uid != 0L }.associateBy { it.uid }
        val localMapByName = localCategoriesList.associateBy { it.name }

        val lastSyncTime = syncPreferences.lastSyncTimestamp.get()

        remoteCategoriesList.forEach { remote ->
            var localMatch: BackupSourceCategory? = null

            // 1. Try match by UID
            if (remote.uid != 0L) {
                localMatch = localMapByUid[remote.uid]
            }

            // 2. Try match by Name (fallback)
            if (localMatch == null) {
                localMatch = localMapByName[remote.name]
            }

            if (localMatch != null) {
                processedLocals.add(localMatch)
                // Conflict resolution
                if (localMatch.version >= remote.version) {
                    logcat(LogPriority.DEBUG, logTag) {
                        "Keeping local source category: ${localMatch.name} (UID: ${localMatch.uid})"
                    }
                    result.add(localMatch)
                } else {
                    logcat(LogPriority.DEBUG, logTag) {
                        "Keeping remote source category: ${remote.name} (UID: ${remote.uid})"
                    }
                    // Preserve Local UID if Remote was 0
                    if (remote.uid == 0L) {
                        remote.uid = localMatch.uid
                    }
                    result.add(remote)
                }
            } else {
                val remoteModifiedTimeMillis = remote.lastModifiedAt.seconds.inWholeMilliseconds
                if (lastSyncTime == 0L || remoteModifiedTimeMillis > lastSyncTime) {
                    logcat(LogPriority.DEBUG, logTag) {
                        "Adding new remote source category: ${remote.name} (UID: ${remote.uid})"
                    }
                    result.add(remote)
                } else {
                    logcat(LogPriority.DEBUG, logTag) {
                        "Dropping deleted remote source category: ${remote.name} (UID: ${remote.uid})"
                    }
                }
            }
        }

        // Add remaining Local Categories
        localCategoriesList.forEach { local ->
            if (local !in processedLocals) {
                val localModifiedTimeMillis = local.lastModifiedAt.seconds.inWholeMilliseconds
                if (lastSyncTime == 0L || localModifiedTimeMillis > lastSyncTime) {
                    logcat(LogPriority.DEBUG, logTag) {
                        "Keeping local only source category: ${local.name} (UID: ${local.uid})"
                    }
                    result.add(local)
                } else {
                    logcat(LogPriority.DEBUG, logTag) {
                        "Dropping local source category deleted on remote: ${local.name} (UID: ${local.uid})"
                    }
                }
            }
        }

        return result.sortedBy { it.order }
    }
    // KUN <--

    private fun mergeSourcesLists(
        localSources: List<BackupSource>?,
        remoteSources: List<BackupSource>?,
    ): List<BackupSource> {
        val logTag = "MergeSources"

        // Create maps using sourceId as key
        val localSourceMap = localSources?.associateBy { it.sourceId } ?: emptyMap()
        val remoteSourceMap = remoteSources?.associateBy { it.sourceId } ?: emptyMap()

        logcat(LogPriority.DEBUG, logTag) {
            "Starting source merge. Local sources: ${localSources?.size}, Remote sources: ${remoteSources?.size}"
        }

        // Merge both source maps
        val mergedSources = (localSourceMap.keys + remoteSourceMap.keys).distinct().mapNotNull { sourceId ->
            val localSource = localSourceMap[sourceId]
            val remoteSource = remoteSourceMap[sourceId]

            logcat(LogPriority.DEBUG, logTag) {
                "Processing source ID: $sourceId. Local source: ${localSource != null}, " +
                    "Remote source: ${remoteSource != null}"
            }

            when {
                localSource != null && remoteSource == null -> {
                    logcat(LogPriority.DEBUG, logTag) { "Using local source: ${localSource.name}." }
                    localSource
                }
                remoteSource != null && localSource == null -> {
                    logcat(LogPriority.DEBUG, logTag) { "Using remote source: ${remoteSource.name}." }
                    remoteSource
                }
                else -> {
                    logcat(LogPriority.DEBUG, logTag) { "Remote and local have the same source ID: $sourceId. Keeping local." }
                    localSource
                }
            }
        }

        logcat(LogPriority.DEBUG, logTag) { "Source merge completed. Total merged sources: ${mergedSources.size}" }

        return mergedSources
    }

    // KUN -->
    // Visible to tests, hence internal instead of upstream's private.
    internal fun mergePreferencesLists(
        localPreferences: List<BackupPreference>?,
        remotePreferences: List<BackupPreference>?,
    ): List<BackupPreference> {
        // KUN <--
        val logTag = "MergePreferences"

        // Create maps using key as the unique identifier
        val localPreferencesMap = localPreferences?.associateBy { it.key } ?: emptyMap()
        val remotePreferencesMap = remotePreferences?.associateBy { it.key } ?: emptyMap()

        logcat(LogPriority.DEBUG, logTag) {
            "Starting preferences merge. Local preferences: ${localPreferences?.size}, " +
                "Remote preferences: ${remotePreferences?.size}"
        }

        // Merge both preferences maps
        val mergedPreferences = (localPreferencesMap.keys + remotePreferencesMap.keys).distinct().mapNotNull { key ->
            val localPreference = localPreferencesMap[key]
            val remotePreference = remotePreferencesMap[key]

            logcat(LogPriority.DEBUG, logTag) {
                "Processing preference key: $key. Local preference: ${localPreference != null}, " +
                    "Remote preference: ${remotePreference != null}"
            }

            when {
                localPreference != null && remotePreference == null -> {
                    logcat(LogPriority.DEBUG, logTag) { "Using local preference: ${localPreference.key}." }
                    localPreference
                }
                remotePreference != null && localPreference == null -> {
                    logcat(LogPriority.DEBUG, logTag) { "Using remote preference: ${remotePreference.key}." }
                    remotePreference
                }
                else -> {
                    // KUN -->
                    logcat(LogPriority.DEBUG, logTag) {
                        "Both remote and local have the same preference key: $key. Keeping remote."
                    }
                    remotePreference
                    // KUN <--
                }
            }
        }

        logcat(LogPriority.DEBUG, logTag) {
            "Preferences merge completed. Total merged preferences: ${mergedPreferences.size}"
        }

        return mergedPreferences
    }

    private fun mergeSourcePreferencesLists(
        localPreferences: List<BackupSourcePreferences>?,
        remotePreferences: List<BackupSourcePreferences>?,
    ): List<BackupSourcePreferences> {
        val logTag = "MergeSourcePreferences"

        // Create maps using sourceKey as the unique identifier
        val localPreferencesMap = localPreferences?.associateBy { it.sourceKey } ?: emptyMap()
        val remotePreferencesMap = remotePreferences?.associateBy { it.sourceKey } ?: emptyMap()

        logcat(LogPriority.DEBUG, logTag) {
            "Starting source preferences merge. Local source preferences: ${localPreferences?.size}, " +
                "Remote source preferences: ${remotePreferences?.size}"
        }

        // Merge both source preferences maps
        val mergedSourcePreferences = (localPreferencesMap.keys + remotePreferencesMap.keys).distinct()
            .mapNotNull { sourceKey ->
                val localSourcePreference = localPreferencesMap[sourceKey]
                val remoteSourcePreference = remotePreferencesMap[sourceKey]

                logcat(LogPriority.DEBUG, logTag) {
                    "Processing source preference key: $sourceKey. " +
                        "Local source preference: ${localSourcePreference != null}, " +
                        "Remote source preference: ${remoteSourcePreference != null}"
                }

                when {
                    localSourcePreference != null && remoteSourcePreference == null -> {
                        logcat(LogPriority.DEBUG, logTag) {
                            "Using local source preference: ${localSourcePreference.sourceKey}."
                        }
                        localSourcePreference
                    }
                    remoteSourcePreference != null && localSourcePreference == null -> {
                        logcat(LogPriority.DEBUG, logTag) {
                            "Using remote source preference: ${remoteSourcePreference.sourceKey}."
                        }
                        remoteSourcePreference
                    }
                    localSourcePreference != null && remoteSourcePreference != null -> {
                        // Merge the individual preferences within the source preferences
                        val mergedPrefs =
                            mergeIndividualPreferences(localSourcePreference.prefs, remoteSourcePreference.prefs)
                        BackupSourcePreferences(sourceKey, mergedPrefs)
                    }
                    else -> null
                }
            }

        logcat(LogPriority.DEBUG, logTag) {
            "Source preferences merge completed. Total merged source preferences: ${mergedSourcePreferences.size}"
        }

        return mergedSourcePreferences
    }

    private fun mergeIndividualPreferences(
        localPrefs: List<BackupPreference>,
        remotePrefs: List<BackupPreference>,
    ): List<BackupPreference> {
        val mergedPrefsMap = (localPrefs + remotePrefs).associateBy { it.key }
        return mergedPrefsMap.values.toList()
    }

    // SY -->
    private fun mergeSavedSearchesLists(
        localSearches: List<BackupSavedSearch>?,
        remoteSearches: List<BackupSavedSearch>?,
    ): List<BackupSavedSearch> {
        val logTag = "MergeSavedSearches"

        // Define a function to create a composite key from a BackupSavedSearch
        fun searchCompositeKey(search: BackupSavedSearch): String {
            return "${search.name}|${search.source}"
        }

        // Create maps using the composite key
        val localSearchMap = localSearches?.associateBy { searchCompositeKey(it) } ?: emptyMap()
        val remoteSearchMap = remoteSearches?.associateBy { searchCompositeKey(it) } ?: emptyMap()

        logcat(LogPriority.DEBUG, logTag) {
            "Starting saved searches merge. Local saved searches: ${localSearches?.size}, " +
                "Remote saved searches: ${remoteSearches?.size}"
        }

        // Merge both saved searches maps
        val mergedSearches = (localSearchMap.keys + remoteSearchMap.keys).distinct().mapNotNull { compositeKey ->
            val localSearch = localSearchMap[compositeKey]
            val remoteSearch = remoteSearchMap[compositeKey]

            logcat(LogPriority.DEBUG, logTag) {
                "Processing saved search key: $compositeKey. Local search: ${localSearch != null}, " +
                    "Remote search: ${remoteSearch != null}"
            }

            when {
                localSearch != null && remoteSearch == null -> {
                    logcat(LogPriority.DEBUG, logTag) { "Using local saved search: ${localSearch.name}." }
                    localSearch
                }
                remoteSearch != null && localSearch == null -> {
                    logcat(LogPriority.DEBUG, logTag) { "Using remote saved search: ${remoteSearch.name}." }
                    remoteSearch
                }

                else -> {
                    logcat(LogPriority.DEBUG, logTag) {
                        "Both remote and local have the same saved search key: $compositeKey. Keeping local."
                    }
                    localSearch
                }
            }
        }

        logcat(LogPriority.DEBUG, logTag) {
            "Saved searches merge completed. Total merged saved searches: ${mergedSearches.size}"
        }

        return mergedSearches
    }
    // SY <--

    // KUN -->
    private fun mergeExtensionStoresLists(
        localStores: List<BackupExtensionStore>?,
        remoteStores: List<BackupExtensionStore>?,
    ): List<BackupExtensionStore> {
        val localStoreMap = localStores?.associateBy { it.indexUrl } ?: emptyMap()
        val remoteStoreMap = remoteStores?.associateBy { it.indexUrl } ?: emptyMap()

        return (localStoreMap.keys + remoteStoreMap.keys).distinct().mapNotNull { indexUrl ->
            val localStore = localStoreMap[indexUrl]
            val remoteStore = remoteStoreMap[indexUrl]
            when {
                localStore != null && remoteStore == null -> localStore
                remoteStore != null && localStore == null -> remoteStore
                localStore != null && remoteStore != null -> {
                    BackupExtensionStore(
                        indexUrl = indexUrl,
                        name = localStore.name.ifBlank { remoteStore.name },
                        badgeLabel = localStore.badgeLabel ?: remoteStore.badgeLabel,
                        signingKey = localStore.signingKey.ifBlank { remoteStore.signingKey },
                        contactWebsite = localStore.contactWebsite.ifBlank { remoteStore.contactWebsite },
                        contactDiscord = localStore.contactDiscord ?: remoteStore.contactDiscord,
                        isLegacy = localStore.isLegacy ?: remoteStore.isLegacy,
                        extensionListUrl = localStore.extensionListUrl ?: remoteStore.extensionListUrl,
                    )
                }
                else -> null
            }
        }
    }

    private fun mergeFeedsLists(
        localFeeds: List<BackupFeed>?,
        remoteFeeds: List<BackupFeed>?,
    ): List<BackupFeed> {
        fun feedKey(feed: BackupFeed): String = "${feed.source}|${feed.global}|${feed.savedSearch?.name.orEmpty()}"

        val localFeedMap = localFeeds?.associateBy { feedKey(it) } ?: emptyMap()
        val remoteFeedMap = remoteFeeds?.associateBy { feedKey(it) } ?: emptyMap()

        return (localFeedMap.keys + remoteFeedMap.keys).distinct().mapNotNull { key ->
            val localFeed = localFeedMap[key]
            val remoteFeed = remoteFeedMap[key]
            when {
                localFeed != null && remoteFeed == null -> localFeed
                remoteFeed != null && localFeed == null -> remoteFeed
                localFeed != null && remoteFeed != null -> {
                    if (localFeed.savedSearch != null) localFeed else remoteFeed
                }
                else -> null
            }
        }
    }
    // KUN <--
}

// KUN -->
/**
 * A disk-backed index of one side's manga entries for [SyncService.mergeStagedSyncData]: the
 * entries are rewritten in order into a temp data file and only a key -> (offset, length) map is
 * kept in memory, so a single entry is decoded on demand instead of the whole side being retained.
 * Duplicate keys follow [associateBy]: the last value wins, at the first occurrence's position.
 */
private class EntryIndex : Closeable {
    private val dataFile = File.createTempFile("sync-merge-index", ".data")
    private val file = RandomAccessFile(dataFile, "rw")
    private val locations = LinkedHashMap<String, LongArray>()

    companion object {
        /** Rewrites [staged]'s entries, in order, into the index data file. */
        fun build(staged: StagedBackup): EntryIndex {
            val index = EntryIndex()
            try {
                staged.readEntries { entry ->
                    val key = "${entry.source}|${entry.url}"
                    val bytes = ProtoBuf.encodeToByteArray(BackupManga.serializer(), entry)
                    val offset = index.dataFile.length()
                    index.file.seek(offset)
                    index.file.write(bytes)
                    // associateBy: a duplicate key keeps its first position but the last value.
                    index.locations[key] = longArrayOf(offset, bytes.size.toLong())
                }
            } catch (e: Throwable) {
                // A failed build leaves the index data file behind: release it.
                index.close()
                throw e
            }
            return index
        }
    }

    fun read(key: String): BackupManga? {
        val location = locations[key] ?: return null
        val (offset, length) = location
        file.seek(offset)
        val bytes = ByteArray(length.toInt())
        file.readFully(bytes)
        return ProtoBuf.decodeFromByteArray(BackupManga.serializer(), bytes)
    }

    val keys: Set<String> get() = locations.keys

    override fun close() {
        runCatching { file.close() }
        dataFile.delete()
    }
}
// KUN <--
