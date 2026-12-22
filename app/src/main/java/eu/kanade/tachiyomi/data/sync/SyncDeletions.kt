package eu.kanade.tachiyomi.data.sync

import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupDeletedItem
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import komikun.hitomi.HitomiIdentity
import kotlinx.coroutines.flow.first
import logcat.LogPriority
import logcat.logcat
import tachiyomi.domain.category.interactor.PruneCategoryReferences
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.SourceCategory
import tachiyomi.domain.source.repository.SavedSearchRepository
import tachiyomi.domain.source.repository.SourceCategoryRepository
import tachiyomi.domain.sync.repository.SyncRepository

/**
 * Applies the explicit tombstone list a SyncYomi v2 delta carries in `Backup.deletions` (field
 * `11000`). Keys are the server's merge keys, so they must stay byte for byte compatible with
 * [mangaTombstoneKey] and [chapterTombstoneKey] above.
 *
 * Ported from TachiyomiSY (jobobby04/TachiyomiSY#1685).
 */

private const val LOG_TAG = "SyncDeletions"
// KUN -->
// Shared with the key builders and the pending-manga-deletion codec in SyncDelta.kt.
internal const val MANGA_KEY_SEPARATOR = '|'
// KUN <--
private const val SAVED_SEARCH_KEY_SEPARATOR = '|'
private const val CHAPTER_KEY_SEPARATOR = '\u001f'
private const val CATEGORY_UID_PREFIX = "uid:"
private const val CATEGORY_NAME_PREFIX = "name:"

/** Sync item kinds this client deletes locally. */
internal const val TOMBSTONE_MANGA = "manga"
internal const val TOMBSTONE_CHAPTER = "chapter"
internal const val TOMBSTONE_HISTORY = "history"
internal const val TOMBSTONE_CATEGORY = "category"
internal const val TOMBSTONE_SAVED_SEARCH = "saved_search"

/**
 * Kinds a delta may tombstone that this client never applies: every one of them names a settings
 * section, and dropping a local setting because the server tombstoned a section key would invent
 * settings-deletion behaviour. They are reported instead of applied.
 *
 * `saved_search` is not in this set: its key names one saved search, which is a row this client
 * owns and can delete.
 */
internal val unappliedTombstoneKinds = setOf(
    "source",
    "app_pref",
    "source_pref",
    "ext_store",
    "extra",
)

/**
 * A manga tombstone: the server's `<sourceId>|<mangaUrl>` key, read back into its parts, plus the
 * action time in Unix seconds when the server sent one.
 *
 * A tombstone without a time cannot outrank a local row: the row may have been re-added after a
 * removal that happened at an unknown moment, so it is only ever deleted when it is provably older.
 */
internal data class MangaTombstone(
    val sourceId: Long,
    val url: String,
    val atSeconds: Long? = null,
)

/** A chapter or history tombstone: `<sourceId>|<mangaUrl>\u001f<chapterUrl>`. */
internal data class ChapterTombstone(
    val sourceId: Long,
    val mangaUrl: String,
    val chapterUrl: String,
    // KUN -->
    /** The action time in Unix seconds when the server sent one; null when absent. */
    val atSeconds: Long? = null,
    // KUN <--
)

/**
 * A history tombstone: the chapter it names, plus [atSeconds] — when the deletion happened, in Unix
 * seconds, or 0 when the server recorded no time (a tombstone written before the field existed).
 */
internal data class HistoryDeletion(
    val chapter: ChapterTombstone,
    val atSeconds: Long = 0,
)

/** A category tombstone: `uid:<uid>` or `name:<name>`, whichever identity the deleting device knew. */
internal data class CategoryTombstone(
    val uid: Long? = null,
    val name: String? = null,
)

/** A saved-search tombstone: `<name>|<source id>`, the server's stored key for the section. */
internal data class SavedSearchTombstone(
    val name: String,
    val sourceId: Long,
)

/** The local deletions [deletionPlan] derived from a delta, one entry per row the server tombstoned. */
internal class DeletionPlan(
    val manga: List<MangaTombstone>,
    val chapters: List<ChapterTombstone>,
    val history: List<HistoryDeletion>,
    val categories: List<CategoryTombstone>,
    val savedSearches: List<SavedSearchTombstone>,
    // KUN -->
    val sourceCategories: List<Long>,
    // KUN <--
    val skippedKinds: Set<String>,
)

/** `sourceId|mangaUrl`, or null when the key is not one this client understands. */
internal fun mangaKeyOf(key: String): Pair<Long, String>? {
    val separator = key.indexOf(MANGA_KEY_SEPARATOR)
    if (separator <= 0 || separator == key.lastIndex) return null
    val sourceId = key.substring(0, separator).toLongOrNull() ?: return null
    // KUN -->
    // Keys are opaque: return the raw parts untouched. Hitomi legacy aliases are never matched
    // against canonical rows; a local deletion queues its explicit canonical alias separately.
    return sourceId to key.substring(separator + 1)
    // KUN <--
}

/** `<sourceId>|<mangaUrl>\u001f<chapterUrl>`, or null when the key is not one this client understands. */
internal fun chapterKeyOf(key: String): ChapterTombstone? {
    val separator = key.indexOf(CHAPTER_KEY_SEPARATOR)
    if (separator < 0 || separator == key.lastIndex) return null
    val (sourceId, mangaUrl) = mangaKeyOf(key.substring(0, separator)) ?: return null
    return ChapterTombstone(sourceId, mangaUrl, key.substring(separator + 1))
}

/** `uid:<uid>` or `name:<name>`, or null when the key is not one this client understands. */
internal fun categoryKeyOf(key: String): CategoryTombstone? = when {
    key.startsWith(CATEGORY_UID_PREFIX) ->
        key.removePrefix(CATEGORY_UID_PREFIX).toLongOrNull()?.let { CategoryTombstone(uid = it) }

    key.startsWith(CATEGORY_NAME_PREFIX) ->
        key.removePrefix(CATEGORY_NAME_PREFIX).takeIf { it.isNotEmpty() }?.let { CategoryTombstone(name = it) }

    else -> null
}

/**
 * `<name>|<source id>`, or null when the key is not one this client understands. A name may contain
 * the separator itself, so only the last one splits; an ambiguous key simply matches no local row.
 */
internal fun savedSearchKeyOf(key: String): SavedSearchTombstone? {
    val separator = key.lastIndexOf(SAVED_SEARCH_KEY_SEPARATOR)
    if (separator <= 0 || separator == key.lastIndex) return null
    val sourceId = key.substring(separator + 1).toLongOrNull() ?: return null
    return SavedSearchTombstone(name = key.substring(0, separator), sourceId = sourceId)
}

/**
 * Splits a delta's tombstones into the deletions this client can apply. A key of a known kind that
 * cannot be read is dropped with a warning; a kind this client does not apply is reported in
 * [DeletionPlan.skippedKinds].
 */
internal fun deletionPlan(deletions: List<BackupDeletedItem>): DeletionPlan {
    val manga = mutableListOf<MangaTombstone>()
    val chapters = mutableListOf<ChapterTombstone>()
    val history = mutableListOf<HistoryDeletion>()
    val categories = mutableListOf<CategoryTombstone>()
    val savedSearches = mutableListOf<SavedSearchTombstone>()
    // KUN -->
    val sourceCategories = mutableListOf<Long>()
    // KUN <--
    val skipped = mutableSetOf<String>()

    deletions.forEach { item ->
        when (item.kind) {
            TOMBSTONE_MANGA ->
                mangaKeyOf(item.key)
                    ?.let { (sourceId, url) -> manga += MangaTombstone(sourceId, url, item.at.takeIf { at -> at > 0 }) }
                    ?: unreadableKey(item)

            // KUN -->
            TOMBSTONE_CHAPTER ->
                chapterKeyOf(item.key)
                    ?.let { chapters += it.copy(atSeconds = item.at.takeIf { at -> at > 0 }) }
                    ?: unreadableKey(item)
            TOMBSTONE_HISTORY ->
                chapterKeyOf(item.key)?.let {
                    history += HistoryDeletion(it, item.at.takeIf { at -> at > 0 } ?: 0)
                } ?: unreadableKey(item)
            // KUN <--

            TOMBSTONE_CATEGORY -> categoryKeyOf(item.key)?.let { categories += it } ?: unreadableKey(item)
            TOMBSTONE_SAVED_SEARCH -> savedSearchKeyOf(item.key)?.let { savedSearches += it } ?: unreadableKey(item)
            // KUN -->
            ITEM_KIND_SOURCE_CATEGORY -> parseSourceCategoryItemKey(item.key)?.let { sourceCategories += it }
                ?: unreadableKey(item)
            // KUN <--
            else -> {
                skipped += item.kind
                if (item.kind !in unappliedTombstoneKinds) {
                    logcat(LOG_TAG, LogPriority.WARN) { "Unknown tombstone kind: ${item.kind}" }
                }
            }
        }
    }

    return DeletionPlan(manga, chapters, history, categories, savedSearches, sourceCategories, skipped)
}

/**
 * Whether this row is at least as new as the action that would remove it. An action without a time
 * cannot be compared, so it never outranks the row.
 */
private fun Long.isNotOlderThan(actionTimeSeconds: Long): Boolean = this >= actionTimeSeconds

private fun unreadableKey(item: BackupDeletedItem) {
    logcat(LOG_TAG, LogPriority.WARN) { "Ignoring ${item.kind} tombstone with an unreadable key: ${item.key}" }
}

/**
 * Deletes the local rows [plan] names: a manga takes its chapters, history and category links with
 * it (the foreign keys cascade), a chapter is a single row, a history entry is the row keyed by its
 * chapter, and a category is matched by uid or name. A key with no local row is a no-op, so a
 * tombstone of something this device never had is free.
 *
 * A history tombstone goes through [HistoryRepository.resetHistory]: the row keeps its id but loses
 * its read date, which is what the History tab shows as gone. It is a plain reset, not the queueing
 * removal `RemoveHistory` performs: the removal is already applied on the server, so queueing it
 * here would echo a peer's tombstone straight back as one of ours.
 *
 * A tombstone that carries the action time (`at`) only removes a read that lands in that second or
 * earlier, so a read made in a later second survives the sync. A row already removed
 * (`read_at = NULL`, and usually queued as our own tombstone) is left alone: there is no read to
 * compare, its pending marker stays, and the server acknowledges the duplicate tombstone without
 * applying it.
 *
 * [librarySyncEnabled], [historySyncEnabled], [chaptersEnabled] and [categoriesEnabled] honour the
 * same user settings the snapshot fallback honours: a section the user disabled is not deleted on
 * the server's word. [savedSearchesEnabled] is the same for `saved_search` tombstones.
 *
 * A chapter row is the parent of `history.chapter_id` (`ON DELETE CASCADE`), so when history sync
 * is off a tombstoned chapter that still carries a local history entry is kept: deleting it would
 * wipe history the user never asked to sync.
 *
 * [deleteManga] owns the local removal of a manga row, so the caller can drop the downloads and
 * queued chapters of it before the row (and with it every handle on them) is gone. Returns the
 * kinds that were not applied.
 */
internal suspend fun applyDeletions(
    plan: DeletionPlan,
    syncRepository: SyncRepository,
    chapterRepository: ChapterRepository,
    historyRepository: HistoryRepository,
    categoryRepository: CategoryRepository,
    pruneCategoryReferences: PruneCategoryReferences,
    savedSearchRepository: SavedSearchRepository,
    // KUN -->
    sourceCategoryRepository: SourceCategoryRepository,
    // KUN <--
    deleteManga: suspend (Manga) -> Unit = { syncRepository.deleteManga(it.id) },
    librarySyncEnabled: Boolean = true,
    historySyncEnabled: Boolean = true,
    chaptersEnabled: Boolean = true,
    categoriesEnabled: Boolean = true,
    // KUN -->
    sourceCategoriesEnabled: Boolean = true,
    // KUN <--
    savedSearchesEnabled: Boolean = true,
): Set<String> {
    val skipped = plan.skippedKinds.toMutableSet()

    // One library read serves every manga-keyed tombstone; nothing else below touches these rows.
    val needsLocalManga = plan.manga.isNotEmpty() || plan.chapters.isNotEmpty() || plan.history.isNotEmpty()
    val localMangaByKey = if (needsLocalManga) {
        // KUN -->
        // Index by the raw identity: a tombstone matches only the exact `(source, url)` row it names.
        syncRepository.getAllManga().associateBy { it.source to it.url }
        // KUN <--
    } else {
        emptyMap()
    }

    if (librarySyncEnabled) {
        plan.manga.forEach { tombstone ->
            // KUN -->
            val manga = localMangaByKey[tombstone.sourceId to tombstone.url]
                ?: return@forEach
            val isHitomi = HitomiIdentity.isHitomiSourceId(tombstone.sourceId)
            // A tombstone without a usable time cannot outrank a row; for the Hitomi family it is
            // always a no-op, since a legacy alias can never be compared on identity alone.
            val at = tombstone.atSeconds
            if (at == null || at <= 0) {
                if (isHitomi) {
                    logcat(LOG_TAG, LogPriority.DEBUG) {
                        "Ignoring untimed Hitomi manga tombstone for ${tombstone.url}"
                    }
                }
                return@forEach
            }
            // A row modified at or after the removal is not the row the peer deleted: it was
            // touched again here (re-added, edited) since. Both keep the row.
            if (manga.lastModifiedAt.isNotOlderThan(at)) {
                logcat(LOG_TAG, LogPriority.DEBUG) {
                    "Keeping ${manga.url}: it is not older than the tombstone at $at"
                }
                return@forEach
            }
            logcat(LOG_TAG, LogPriority.DEBUG) { "Deleting ${manga.url}: the delta tombstoned it" }
            deleteManga(manga)
            // KUN <--
        }
    } else if (plan.manga.isNotEmpty()) {
        skipped += TOMBSTONE_MANGA
    }

    // Chapter and history tombstones both name a chapter, so one chapter read serves both.
    val chapterRowByKey = resolveChapterRows(
        keys = plan.chapters + plan.history.map { it.chapter },
        localMangaByKey = localMangaByKey,
        chapterRepository = chapterRepository,
    )
    // KUN -->
    val chapterRows = plan.chapters.distinct().mapNotNull { tombstone ->
        val chapter = chapterRowByKey[tombstone] ?: return@mapNotNull null
        if (HitomiIdentity.isHitomiSourceId(tombstone.sourceId)) {
            // A Hitomi chapter tombstone only applies when it carries a time newer than the local
            // chapter row; an untimed one is a no-op. Non-Hitomi chapter tombstones keep their
            // existing untimed delete-on-exact-match behaviour.
            val at = tombstone.atSeconds
            if (at == null || at <= 0) {
                logcat(LOG_TAG, LogPriority.DEBUG) {
                    "Ignoring untimed Hitomi chapter tombstone for ${tombstone.mangaUrl}"
                }
                return@mapNotNull null
            }
            if (chapter.lastModifiedAt.isNotOlderThan(at)) {
                logcat(LOG_TAG, LogPriority.DEBUG) {
                    "Keeping chapter ${chapter.url}: it is not older than the tombstone at $at"
                }
                return@mapNotNull null
            }
        }
        chapter
    }
    // KUN <--

    // One history read serves the reset below and the chapter gate: `history.chapter_id` cascades
    // with its chapter row, so a chapter that has one cannot be deleted while history sync is off.
    //
    // Only a *live* entry counts. A row the user removed keeps `read_at = NULL` — and since "clear
    // all history" went soft, that is every chapter they ever read — so treating those rows as
    // history would refuse every remote chapter tombstone on a history-disabled device. A reset row
    // is nothing deleting the chapter could destroy.
    val historyByChapterId = if (
        chapterRowByKey.isNotEmpty() && (historySyncEnabled || plan.chapters.isNotEmpty())
    ) {
        historyRepository.getHistoryByMangaIds(chapterRowByKey.values.map { it.mangaId }.distinct())
            .values
            .flatten()
            .filter { it.readAt != null }
            .associateBy { it.chapterId }
    } else {
        emptyMap()
    }

    if (chaptersEnabled) {
        val (deletable, keptForHistory) = chapterRows.partition {
            historySyncEnabled || it.id !in historyByChapterId
        }
        if (deletable.isNotEmpty()) {
            logcat(LOG_TAG, LogPriority.DEBUG) { "Deleting ${deletable.size} chapters the delta tombstoned" }
            chapterRepository.removeChaptersWithIds(deletable.map { it.id }.distinct())
        }
        if (keptForHistory.isNotEmpty()) {
            logcat(LOG_TAG, LogPriority.DEBUG) {
                "Keeping ${keptForHistory.size} tombstoned chapters: they still carry local history"
            }
            skipped += TOMBSTONE_CHAPTER
        }
    } else if (plan.chapters.isNotEmpty()) {
        skipped += TOMBSTONE_CHAPTER
    }

    if (historySyncEnabled) {
        val historyIds = plan.history.mapNotNull { tombstone ->
            val chapter = chapterRowByKey[tombstone.chapter] ?: return@mapNotNull null
            // A row without a read date is not in this map: either already removed (probably queued
            // as our own tombstone, whose marker stays for the server to acknowledge) or not live at
            // all, so there is no read to protect and nothing to reset.
            val history = historyByChapterId[chapter.id] ?: return@mapNotNull null
            val readAt = history.readAt ?: return@mapNotNull null
            // `at` is Unix seconds, and so is the `modified_at` the server compares: it truncates the
            // uploaded `read_at` to whole seconds and drops the row when `modified_at <= at`. A read
            // therefore only outlives the tombstone in a later second.
            // KUN -->
            val readAtSeconds = readAt.toEpochMilliseconds() / 1000
            if (HitomiIdentity.isHitomiSourceId(tombstone.chapter.sourceId)) {
                val at = tombstone.atSeconds
                if (at <= 0) {
                    logcat(LOG_TAG, LogPriority.DEBUG) {
                        "Ignoring untimed Hitomi history tombstone for ${tombstone.chapter.mangaUrl}"
                    }
                    return@mapNotNull null
                }
                if (readAtSeconds <= at) history.id else null
            } else {
                val kept = tombstone.atSeconds > 0 && readAtSeconds > tombstone.atSeconds
                if (kept) null else history.id
            }
            // KUN <--
        }.distinct()
        if (historyIds.isNotEmpty()) {
            logcat(LOG_TAG, LogPriority.DEBUG) {
                "Deleting ${historyIds.size} history entries the delta tombstoned"
            }
            historyRepository.resetHistory(historyIds)
        }
    } else if (plan.history.isNotEmpty()) {
        skipped += TOMBSTONE_HISTORY
    }

    if (categoriesEnabled && plan.categories.isNotEmpty()) {
        // one read for the whole list; local ids and uids only agree by accident, so match on both identities
        val localCategories = categoryRepository.getAll().filterNot { it.id == 0L }
        val categoryIds = plan.categories.mapNotNull { tombstone ->
            localCategories.firstOrNull { category ->
                when {
                    tombstone.uid != null -> category.uid == tombstone.uid
                    tombstone.name != null -> category.name == tombstone.name
                    else -> false
                }
            }
        }.map { it.id }.distinct()
        if (categoryIds.isNotEmpty()) {
            logcat(LOG_TAG, LogPriority.DEBUG) { "Deleting ${categoryIds.size} categories the delta tombstoned" }
            categoryRepository.delete(categoryIds)
            // These rows were deleted without going through DeleteCategory, so the stale ids have to
            // leave every category-id preference (library, download, Discord incognito and the
            // History/Updates/Upcoming filters), or a filter keeps matching a category that no
            // longer exists.
            pruneCategoryReferences.prune(categoryIds)
        }
    } else if (plan.categories.isNotEmpty()) {
        skipped += TOMBSTONE_CATEGORY
    }

    // KUN -->
    // A source category tombstone names the category by uid, the only identity both devices agree on.
    if (sourceCategoriesEnabled && plan.sourceCategories.isNotEmpty()) {
        val wanted = plan.sourceCategories.toSet()
        val categoryIds = sourceCategoryRepository.getCategoriesAsFlow().first()
            .filter { it.uid in wanted }
            .map { it.id }
        if (categoryIds.isNotEmpty()) {
            logcat(LOG_TAG, LogPriority.DEBUG) {
                "Deleting ${categoryIds.size} source categories the delta tombstoned"
            }
            sourceCategoryRepository.deleteAll(categoryIds)
        }
    } else if (plan.sourceCategories.isNotEmpty()) {
        skipped += ITEM_KIND_SOURCE_CATEGORY
    }
    // KUN <--

    // A saved search is one row of this device's own, keyed by name and source: the key names it
    // unambiguously, so a tombstone of one is a deletion the client can apply. Duplicate identities
    // cannot exist on the server either (it stores one item per key), so every local row the key
    // matches is removed.
    if (savedSearchesEnabled && plan.savedSearches.isNotEmpty()) {
        val savedSearchIds = savedSearchRepository.getAll()
            .filter { savedSearch ->
                plan.savedSearches.any { it.name == savedSearch.name && it.sourceId == savedSearch.source }
            }
            .map { it.id }
            .distinct()
        if (savedSearchIds.isNotEmpty()) {
            logcat(LOG_TAG, LogPriority.DEBUG) {
                "Deleting ${savedSearchIds.size} saved searches the delta tombstoned"
            }
            savedSearchIds.forEach { savedSearchRepository.delete(it) }
        }
    } else if (plan.savedSearches.isNotEmpty()) {
        skipped += TOMBSTONE_SAVED_SEARCH
    }

    return skipped
}

/**
 * The local chapter rows [keys] name, resolved in one pass: every manga the keys touch is read with
 * a single chapter query and matched on `remote_url`, instead of one lookup per tombstone. A key
 * whose manga or chapter this device never had is absent from the result, as is a key whose manga
 * a tombstone above already deleted.
 */
private suspend fun resolveChapterRows(
    keys: List<ChapterTombstone>,
    localMangaByKey: Map<Pair<Long, String>, Manga>,
    chapterRepository: ChapterRepository,
): Map<ChapterTombstone, Chapter> {
    if (keys.isEmpty()) return emptyMap()
    // KUN -->
    val localMangaIdByKey = keys.distinct()
        .associateWith { localMangaByKey[it.sourceId to it.mangaUrl]?.id }
    // KUN <--
    val mangaIds = localMangaIdByKey.values.filterNotNull().distinct()
    if (mangaIds.isEmpty()) return emptyMap()
    val chapterByMangaAndUrl = chapterRepository.getChaptersByMangaIds(mangaIds)
        .associateBy { it.mangaId to it.url }
    return localMangaIdByKey.mapNotNull { (key, mangaId) ->
        mangaId?.let { chapterByMangaAndUrl[it to key.chapterUrl] }?.let { key to it }
    }.toMap()
}

/**
 * Drops from the local side of a category merge the categories a tombstone removed. The merge is
 * built from the upload snapshot taken before the deletions ran, so without this it hands the
 * just-deleted rows to the restore, which re-inserts them in the same run.
 */
internal fun withoutTombstonedCategories(
    local: List<BackupCategory>,
    tombstones: List<CategoryTombstone>,
): List<BackupCategory> {
    if (tombstones.isEmpty()) return local
    return local.filterNot { category ->
        tombstones.any { tombstone ->
            when {
                tombstone.uid != null -> category.uid == tombstone.uid
                tombstone.name != null -> category.name == tombstone.name
                else -> false
            }
        }
    }
}

/**
 * Drops from the restore payload the saved searches a tombstone removed.
 *
 * The tombstone deletes the local row before the restore runs, so a payload that still names it
 * would have `SavedSearchRestorer` insert it again in the same run.
 */
internal fun withoutTombstonedSavedSearches(
    local: List<BackupSavedSearch>,
    tombstones: List<SavedSearchTombstone>,
): List<BackupSavedSearch> {
    if (tombstones.isEmpty()) return local
    return local.filterNot { savedSearch ->
        tombstones.any { it.name == savedSearch.name && it.sourceId == savedSearch.source }
    }
}

/**
 * Drops the feeds that carry a saved search a tombstone removed, for the same reason as
 * [withoutTombstonedSavedSearches]. The server keeps feeds in the opaque `extra` blob, which a
 * `saved_search` tombstone does not rewrite, so the payload can still name one; `FeedRestorer`
 * creates the saved search a feed references when it is missing, which would undo the deletion.
 */
internal fun withoutFeedsOfTombstonedSavedSearches(
    local: List<BackupFeed>,
    tombstones: List<SavedSearchTombstone>,
): List<BackupFeed> {
    if (tombstones.isEmpty()) return local
    return local.filterNot { feed ->
        // the restorer stores a feed's saved search under the feed's own source
        val savedSearch = feed.savedSearch ?: return@filterNot false
        tombstones.any { it.name == savedSearch.name && it.sourceId == feed.source }
    }
}

/**
 * Deletes the local categories a category list no longer names (see [categoriesMissingFromSnapshot])
 * and returns them, so the caller can remember the uids as tombstones.
 *
 * The rows are deleted without going through `DeleteCategory`, so the stale ids leave every
 * category-id preference (library, download, Discord incognito and the History/Updates/Upcoming
 * filters) through `PruneCategoryReferences`, or a filter keeps matching a category that no longer
 * exists.
 */
internal suspend fun pruneCategoriesMissingFromSnapshot(
    localCategories: List<Category>,
    snapshot: List<BackupCategory>,
    uploaded: List<BackupCategory>,
    requireUploaded: Boolean,
    categoryRepository: CategoryRepository,
    pruneCategoryReferences: PruneCategoryReferences,
): List<Category> {
    // the seeded system category is never a deletion target
    val deleted = categoriesMissingFromSnapshot(
        local = localCategories.filterNot { it.id == 0L },
        snapshot = snapshot,
        uploaded = uploaded,
        requireUploaded = requireUploaded,
    )
    if (deleted.isEmpty()) return emptyList()
    logcat(LOG_TAG, LogPriority.DEBUG) { "Deleting ${deleted.size} categories absent from the server's list" }
    val ids = deleted.map { it.id }
    categoryRepository.delete(ids)
    pruneCategoryReferences.prune(ids)
    return deleted
}

// KUN -->
/** What a snapshot answer deletes in the source categories, and whether that may be queued as a tombstone. */
internal data class SourceCategorySnapshotPrune(
    val deleted: List<SourceCategory>,
    val queueTombstones: Boolean,
)

private val nothingPruned = SourceCategorySnapshotPrune(deleted = emptyList(), queueTombstones = false)

/**
 * Deletes the local source categories a legacy answer no longer names (see
 * [sourceCategoriesDeletedRemotely]) and reports whether the deletion may be queued as a tombstone.
 *
 * A full snapshot lists every live category, so absence there means a peer deleted it — but a
 * SyncYomi v2 *delta* only carries the categories that changed. Pruning a delta would delete every
 * local category it does not mention and queue tombstones that push that loss to the server and every
 * other device, so the prune is gated exactly like the library-category one: only a full answer
 * (`full || !protocolV2`) with a non-empty list may delete, and an empty list fails closed.
 *
 * A tombstone is only meaningful to a v2 server, and only a full v2 answer proves the server deleted
 * the category: a v1 server has no tombstone channel, and a delta proves nothing, so `queueTombstones`
 * stays false for those.
 */
internal suspend fun pruneSourceCategoriesMissingFromSnapshot(
    full: Boolean,
    protocolV2: Boolean,
    enabled: Boolean,
    listed: List<BackupSourceCategory>,
    sourceCategoryRepository: SourceCategoryRepository,
): SourceCategorySnapshotPrune {
    if (!enabled || (!full && protocolV2) || listed.isEmpty()) return nothingPruned
    val deleted = sourceCategoriesDeletedRemotely(
        local = sourceCategoryRepository.getCategoriesAsFlow().first(),
        listed = listed,
    )
    if (deleted.isEmpty()) return nothingPruned
    logcat(LOG_TAG, LogPriority.DEBUG) { "Deleting ${deleted.size} source categories absent from the server's list" }
    sourceCategoryRepository.deleteAll(deleted.map { it.id })
    // Reaching here with `protocolV2` means the answer was a full v2 snapshot.
    return SourceCategorySnapshotPrune(deleted = deleted, queueTombstones = protocolV2)
}
// KUN <--

/**
 * Whether a response carries nothing this client has to apply: the server echoed our own backup, or
 * a v2 delta reports no change and lists no tombstone. A delta whose only change is a deletion
 * reports `changed = false` and would otherwise be skipped, leaving the tombstone unapplied.
 */
internal fun skipRemoteResponse(
    ownBackup: Boolean,
    protocolV2: Boolean,
    changed: Boolean,
    deletions: List<BackupDeletedItem>,
): Boolean = ownBackup || (protocolV2 && !changed && deletions.isEmpty())
