// KNS -->
package eu.kanade.tachiyomi.data.sync.drive

import android.content.Context
import android.os.Build
import dev.zacsweers.metro.Inject
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.create.creators.ExtensionStoresBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.FeedBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.SavedSearchBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupDeletedItem
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.sync.PendingTombstones
import eu.kanade.tachiyomi.data.sync.SyncNotifier
import eu.kanade.tachiyomi.data.sync.SyncStage
import eu.kanade.tachiyomi.data.sync.mangaTombstoneKey
import eu.kanade.tachiyomi.util.storage.DiskUtil
import komikun.sync.StagedBackup
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import mihon.domain.extension.repository.ExtensionStoreRepository
import tachiyomi.domain.category.interactor.PruneCategoryReferences
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.source.repository.FeedSavedSearchRepository
import tachiyomi.domain.source.repository.SavedSearchRepository
import tachiyomi.domain.source.repository.SourceCategoryRepository
import tachiyomi.domain.sync.repository.SyncRepository
import tachiyomi.domain.track.repository.TrackRepository
import java.io.File

/** What a Google Drive sync does to this device's library beyond what the restore covers. */
@Inject
class DriveLibrary(
    private val context: Context,
    private val syncPreferences: SyncPreferences,
    private val syncRepository: SyncRepository,
    private val categoryRepository: CategoryRepository,
    private val pruneCategoryReferences: PruneCategoryReferences,
    private val sourceCategoryRepository: SourceCategoryRepository,
    private val savedSearchRepository: SavedSearchRepository,
    private val feedRepository: FeedSavedSearchRepository,
    private val extensionStoreRepository: ExtensionStoreRepository,
    private val trackRepository: TrackRepository,
    private val pendingTombstones: PendingTombstones,
    private val coverCache: CoverCache,
    private val savedSearchBackupCreator: SavedSearchBackupCreator,
    private val feedBackupCreator: FeedBackupCreator,
    private val extensionStoresBackupCreator: ExtensionStoresBackupCreator,
) {
    private val protoBuf: ProtoBuf = ProtoBuf
    private val coversDir get() = File(context.filesDir, "drive_restore_covers")

    /** Removes the feeds and extension stores another device removed. */
    suspend fun deleteRows(deletions: List<BackupDeletedItem>, options: SyncSettings) {
        val feeds = deletions.filter { it.kind == TOMBSTONE_FEED }.mapTo(HashSet()) { it.key }
        if (options.savedSearchesFeeds && feeds.isNotEmpty()) {
            feedRepository.getAllWithSavedSearch().forEach { (feed, search) ->
                val key = feedKey(
                    BackupFeed(
                        source = feed.source,
                        global = feed.global,
                        savedSearch = search?.let {
                            BackupSavedSearch(
                                source = feed.source,
                                name = it.name,
                                query = it.query.orEmpty(),
                                filterList = it.filtersJson ?: "[]",
                            )
                        },
                    ),
                )
                if (key in feeds) feedRepository.delete(feed.id)
            }
        }
        if (options.extensionStores) {
            deletions.filter { it.kind == TOMBSTONE_EXTENSION_STORE }.forEach { extensionStoreRepository.remove(it.key) }
        }
    }

    /**
     * Unlinks the trackers another device unlinked. This comes after the restore, as it counts as a change to the
     * entry and would make the restored copy look older than the one here.
     */
    suspend fun unlinkTrackers(deletions: List<BackupDeletedItem>, options: SyncSettings) {
        val unlinked = deletions.filter { it.kind == TOMBSTONE_TRACKING }
        if (!options.tracking || unlinked.isEmpty()) return
        val ids = syncRepository.getAllManga().associate { mangaTombstoneKey(it.source, it.url) to it.id }
        unlinked.forEach { deletion ->
            val mangaId = ids[deletion.key.substringBeforeLast(TRACKER_KEY_SEPARATOR)] ?: return@forEach
            val trackerId = deletion.key.substringAfterLast(TRACKER_KEY_SEPARATOR).toLongOrNull() ?: return@forEach
            trackRepository.delete(mangaId, trackerId)
        }
    }

    /** Notes which saved searches, feeds and extension stores there are, to notice the ones removed until the next sync. */
    suspend fun rememberRows() {
        val rows = Backup(
            backupSavedSearches = savedSearchBackupCreator(),
            backupFeeds = feedBackupCreator(),
            backupExtensionStores = extensionStoresBackupCreator(),
        )
        syncPreferences.driveRows.set(driveRowsOf(rows, protoBuf))
    }

    internal fun device(seq: Long, now: Long) = DriveDevice(syncPreferences.uniqueDeviceID(), deviceName, now, seq)

    /**
     * Empties the parts of the library that [library] replaces, so nothing this device added since stays behind.
     * Downloads are kept, and custom covers are put aside until [putCoversBack].
     */
    internal suspend fun clearFor(library: StagedBackup, options: SyncSettings, notifier: SyncNotifier) {
        if (options.libraryEntries) {
            val replaced = HashSet<String>()
            library.readEntries(EntryKey.serializer()) { replaced += mangaTombstoneKey(it.source, it.url) }
            val synced = syncRepository.getMangasToSync(0).mapTo(HashSet()) { it.id }
            val removed = syncRepository.getAllManga().filter {
                it.favorite || it.id in synced || mangaTombstoneKey(it.source, it.url) in replaced
            }
            removed.forEachIndexed { index, manga ->
                notifier.showStage(SyncStage.REPLACING, index + 1, removed.size)
                val cover = coverCache.getCustomCoverFile(manga.id)
                if (cover.exists()) {
                    coversDir.mkdirs()
                    cover.copyTo(savedCover(manga.source, manga.url), overwrite = true)
                    coverCache.deleteCustomCover(manga.id)
                }
                syncRepository.deleteManga(manga.id)
            }
        }
        if (options.categories) {
            val kept = library.metadata.backupCategories.mapTo(HashSet()) { it.uid }
            val ids = categoryRepository.getAll().filter { it.id > 0 && it.uid !in kept }.map { it.id }
            if (ids.isNotEmpty()) {
                categoryRepository.delete(ids)
                pruneCategoryReferences.prune(ids)
            }
        }
        if (options.sourceCategories) {
            val kept = library.metadata.backupSourceCategories.mapTo(HashSet()) { it.uid }
            val ids = sourceCategoryRepository.getCategoriesAsFlow().first().filter { it.uid !in kept }.map { it.id }
            if (ids.isNotEmpty()) sourceCategoryRepository.deleteAll(ids)
        }
        if (options.savedSearchesFeeds) {
            feedRepository.getAllWithSavedSearch().forEach { (feed, _) -> feedRepository.delete(feed.id) }
            savedSearchRepository.deleteAll()
        }
        pendingTombstones.dropAll()
    }

    suspend fun putCoversBack() {
        if (!coversDir.exists()) return
        syncRepository.getAllManga().forEach { manga ->
            val cover = savedCover(manga.source, manga.url)
            if (cover.exists()) cover.inputStream().use { coverCache.setCustomCoverToCache(manga, it) }
        }
        coversDir.deleteRecursively()
    }

    private fun savedCover(source: Long, url: String) =
        File(coversDir, DiskUtil.hashKeyForDisk(mangaTombstoneKey(source, url)))

    @Serializable
    private class EntryKey(
        @ProtoNumber(1) val source: Long = 0,
        @ProtoNumber(2) val url: String = "",
    )

    companion object {
        val deviceName: String get() = Build.MODEL.orEmpty()
    }
}
// KNS <--
