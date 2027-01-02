package eu.kanade.tachiyomi.data.backup.restore.restorers

import dev.zacsweers.metro.Inject
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.sync.chapterKeyOf
import eu.kanade.tachiyomi.data.sync.chapterTombstoneKey
import eu.kanade.tachiyomi.data.sync.mangaKeyOf
import eu.kanade.tachiyomi.data.sync.mangaTombstoneKey
import exh.EXHMigrations
import exh.source.MERGED_SOURCE_ID
import komikun.hitomi.HitomiIdentity
import komikun.hitomi.HitomiUrl
import komikun.hitomi.coalesceHitomiBackupMangas
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime
import tachiyomi.domain.backup.model.RestoredHistory
import tachiyomi.domain.backup.model.RestoredManga
import tachiyomi.domain.backup.model.RestoredMergeSettings
import tachiyomi.domain.backup.model.RestoredMergedEntry
import tachiyomi.domain.backup.repository.RestoreRepository
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.service.CategoryTree
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import kotlin.time.Clock

@Inject
class MangaRestorer(
    private val restoreRepository: RestoreRepository,
    private val getCategories: GetCategories,
    private val fetchInterval: FetchInterval,
    private val sourceManager: SourceManager,
    // KUN -->
    private val syncPreferences: SyncPreferences,
    // KUN <--
) {
    var isSync: Boolean = false
    // KUN -->
    /** Epoch seconds of the upload snapshot; local chapters older than it absent from the response are pruned. */
    var removeMissingChaptersBefore: Long? = null
    // KUN <--
    private val timeZone = TimeZoneContext.System.currentTimeZone()
    private val now = Clock.System.now().toLocalDateTime(timeZone)
    private val currentFetchWindow = fetchInterval.getWindow(now.date)

    /**
     * Returns whether an entry was already in the database at the time of this call.
     */
    suspend fun getExistingMatcher(): (BackupManga) -> Boolean {
        // KUN -->
        // Normalize both sides exactly like the restore lookup: the old in-app source id maps only to
        // the first delegated Hitomi source, and URLs canonicalize per local row source. An English
        // backup must not match a legacy 6910 local row merely because both are Hitomi ids.
        val urlsByNormalizedSource = mutableMapOf<Long, MutableSet<String>>()
        restoreRepository.getMangaUrlsBySourceId().forEach { (sourceId, urls) ->
            val normalizedSource = HitomiIdentity.normalizeSourceId(sourceId)
            val canonicalUrls = urlsByNormalizedSource.getOrPut(normalizedSource) { HashSet() }
            urls.mapTo(canonicalUrls) { HitomiUrl.canonicalizeUrlForSource(sourceId, it) }
        }

        return { manga ->
            val normalizedSource = HitomiIdentity.normalizeSourceId(manga.source)
            val canonicalUrl = HitomiUrl.canonicalizeUrlForSource(manga.source, manga.url)
            canonicalUrl in urlsByNormalizedSource[normalizedSource].orEmpty()
        }
        // KUN <--
    }

    /**
     * Whether an entry has to be restored after the others. A merged entry resolves its references
     * against entries that must already be in the database, so it cannot go first.
     */
    fun isDeferred(backupManga: BackupManga): Boolean = backupManga.source == MERGED_SOURCE_ID

    /**
     * Restores [backupMangas] all together, so either every one of them is restored or none is.
     */
    suspend fun restore(
        backupMangas: List<BackupManga>,
        backupCategories: List<BackupCategory>,
        // KUN -->
        restoreCategories: Boolean = true,
        restoreTracking: Boolean = true,
        restoreHistory: Boolean = true,
        restoreCustomInfo: Boolean = true,
        replacesCategories: Boolean = false,
        // KUN <--
    ) {
        // KUN -->
        val coalescedBackupMangas = coalesceHitomiBackupMangas(
            backupMangas,
            completeChapterList = removeMissingChaptersBefore != null,
        )
        val dbCategories = getCategories.await()
        val dbCategoriesByName = dbCategories.associateBy { it.name.trim().lowercase() }
        val dbCategoriesByUid = dbCategories.filter { it.uid != 0L }.associateBy { it.uid }
        val dbCategoriesByOrder = dbCategories.associateBy { it.order }
        val dbCategoriesById = dbCategories.associateBy { it.id }
        // KUN <--
        // KNS -->
        // A backup category resolves by its effective uid (stored, or derived from its parent and
        // name like CategoriesRestorer does), then by its full name path. A bare name would match a
        // same-named category under another parent.
        val backupHierarchy = BackupCategoryHierarchy(backupCategories)
        val dbCategoriesByPath = dbCategories.filterNot { it.isSystemCategory }.associateBy { category ->
            CategoryTree.path(category, dbCategoriesById).joinToString("\u0000") { CategoryTree.normalizeName(it) }
        }
        // KNS <--
        val backupCategoriesByOrder = backupCategories.associateBy { it.order }
        // KUN -->
        val backupCategoriesList = backupCategories.sortedBy { it.order }
        // KUN <--

        // KUN -->
        val entries = coalescedBackupMangas.map { backupManga ->
            // KUN <--
            val manga = EXHMigrations.migrateBackupEntry(backupManga.getMangaImpl())
            val language = (manga.language ?: sourceManager.getOrStub(manga.source).language).lowercase()
            RestoredManga(
                // SY -->
                manga = manga.copy(language = language),
                // KUN -->
                // A legacy 601 section is carried, not folded, so the repository can keep the local
                // metadata winning over it for an entry that already exists.
                legacyFlatMetadata = backupManga.flatMetadata?.toMemoMetadata(),
                // KUN <--
                // SY <--
                chapters = backupManga.chapters.map { backupChapter ->
                    val chapter = backupChapter.toChapterImpl()
                    chapter.copy(language = chapter.language?.lowercase() ?: language)
                },
                // KUN -->
                categoryIds = if (restoreCategories) {
                    val resolved = backupManga.categories.mapNotNull { backupCategoryOrder ->
                        val backupCat = backupCategoriesByOrder[backupCategoryOrder]
                            ?: backupCategoriesList.getOrNull(backupCategoryOrder.toInt())
                        if (backupCat != null) {
                            // KNS -->
                            val node = backupHierarchy.nodeByOrder(backupCat.order)
                            (node?.let { dbCategoriesByUid[it.uid]?.id })
                                ?: node?.let { dbCategoriesByPath[it.pathKey]?.id }
                                ?: dbCategoriesByName[backupCat.name.trim().lowercase()]
                                    ?.takeIf { node == null || node.depth == 0 }?.id
                                ?: dbCategoriesByOrder[backupCat.order]?.id
                            // KNS <--
                        } else {
                            dbCategoriesByOrder[backupCategoryOrder]?.id
                                ?: dbCategoriesById[backupCategoryOrder]?.id
                        }
                    }
                    if (isSync && backupManga.categories.isNotEmpty() && resolved.isEmpty()) {
                        // Backup had categories, but none could be matched locally (e.g. order shift or UID drift).
                        // Preserve local categories rather than wiping them.
                        null
                    } else {
                        resolved
                    }
                } else {
                    emptyList()
                },
                // KUN <--
                history = backupManga.history.map {
                    val history = it.getHistoryImpl()
                    RestoredHistory(it.url, history.readAt, history.readDuration)
                },
                tracks = backupManga.tracking.map { it.getTrackImpl(timeZone) },
                excludedScanlators = backupManga.excludedScanlators,
                // KNS -->
                includedLanguages = backupManga.includedLanguages.ifEmpty { backupManga.mihonIncludedLanguages },
                // KNS <--
                // SY -->
                mergedEntries = backupManga.mergedEntries
                    // KUN -->
                    // A pre-split payload also lists the merge itself as a `manga_source = 6969`
                    // reference carrying the merge-level settings; it is not a child, and storing it
                    // would make the merge its own entry (61.sqm drops exactly that shape).
                    .filterNot { it.mangaSourceId == MERGED_SOURCE_ID }
                    // KUN <--
                    .map { ref ->
                        val migrated = EXHMigrations.migrateBackupMergedEntry(ref)
                        RestoredMergedEntry(
                            mangaUrl = migrated.mangaUrl,
                            mangaSourceId = migrated.mangaSourceId,
                            fetchChapterUpdates = migrated.fetchChapterUpdates,
                            downloadChapters = migrated.downloadChapters,
                            chapterPriority = migrated.chapterPriority,
                        )
                    },
                mergeSettings = resolveMergeSettings(backupManga),
                // KUN -->
                replacesCategories = answerHasNoCategories(replacesCategories, backupManga),
                mergedMangaReferencesIncluded = backupManga.mergedMangaReferencesIncluded,
                // KUN <--
                // KUN -->
                customInfoIncluded = backupManga.customInfoIncluded,
                // KUN <--
                // SY <--
                // KNS -->
                forkState = backupManga.getForkState(),
                // KNS <--
            )
        }

        // KUN -->
        restoreRepository.restoreManga(
            entries,
            isSync,
            restoreCategories,
            restoreTracking,
            restoreHistory,
            restoreCustomInfo,
            removeMissingChaptersBefore,
        ) { manga ->
            // KUN <--
            val update = fetchInterval.withFetchInterval(manga, now, timeZone, currentFetchWindow)
            // A next update still ahead was worked out with the chapters the backup came from
            val preservedNextUpdate = manga.nextUpdate
                ?.takeIf { it >= currentFetchWindow.start }
            if (preservedNextUpdate != null) update.apply { nextUpdate = preservedNextUpdate } else update
        }
        // KUN -->
        // A restored manga or chapter is live locally again: cancel any queued raw/canonical Hitomi
        // tombstone so the next sync cannot delete what we just restored. A restore is explicit, so
        // it cancels even a tombstone newer than the restored copy (backup timestamps can be older).
        // The pending queues are read and checked under the tombstone lock inside SyncPreferences;
        // keys are built lazily only for a non-empty queue and only for restored rows matching a
        // queued identity, never expanding every chapter key of every chunk.
        syncPreferences.cancelRestoredMangaTombstones { pending ->
            val pendingIdentities = pending.mapNotNullTo(HashSet()) { deletion ->
                val raw = mangaKeyOf(deletion.key) ?: return@mapNotNullTo null
                HitomiIdentity.normalizeIdentity(raw.first, raw.second)
            }
            if (pendingIdentities.isEmpty()) return@cancelRestoredMangaTombstones emptyList()
            entries.mapNotNull { entry ->
                val (source, url) = HitomiIdentity.normalizeIdentity(entry.manga.source, entry.manga.url)
                if ((source to url) in pendingIdentities) mangaTombstoneKey(source, url) else null
            }
        }
        syncPreferences.cancelRestoredChapterTombstones { pending ->
            val pendingUrlsByIdentity = HashMap<Pair<Long, String>, MutableSet<String>>()
            pending.forEach { deletion ->
                val raw = chapterKeyOf(deletion.key) ?: return@forEach
                val identity = HitomiIdentity.normalizeIdentity(raw.sourceId, raw.mangaUrl)
                pendingUrlsByIdentity.getOrPut(identity) { mutableSetOf() } += raw.chapterUrl
            }
            if (pendingUrlsByIdentity.isEmpty()) return@cancelRestoredChapterTombstones emptyList()
            val restoredChapterKeys = ArrayList<String>()
            entries.forEach { entry ->
                val identity = HitomiIdentity.normalizeIdentity(entry.manga.source, entry.manga.url)
                val pendingUrls = pendingUrlsByIdentity[identity] ?: return@forEach
                val (source, url) = identity
                entry.chapters.forEach { chapter ->
                    if (chapter.url in pendingUrls) {
                        restoredChapterKeys += chapterTombstoneKey(source, url, chapter.url)
                    }
                }
            }
            restoredChapterKeys
        }
        // KUN <--
    }
    // KMK/SY -->
    suspend fun updateManga(manga: Manga) {
        restoreRepository.updateManga(manga, isSync)
    }
    // KMK/SY <--

    // SY -->

    /**
     * The merge-level settings for a restored entry. New backups carry them in [BackupManga.mergeSettings]
     */
    private fun resolveMergeSettings(backupManga: BackupManga): RestoredMergeSettings? {
        val settings = backupManga.mergeSettings
        if (settings != null) {
            // KUN -->
            val (infoSourceId, infoUrl) = EXHMigrations.migrateHitomiSourceAndUrl(
                settings.infoMangaSourceId,
                settings.infoMangaUrl,
            )
            // KUN <--
            return RestoredMergeSettings(
                chapterSortMode = settings.chapterSortMode,
                // KUN -->
                infoMangaUrl = infoUrl,
                infoMangaSourceId = infoSourceId,
                // KUN <--
                copyReadState = settings.copyReadState,
            )
        }
        val refs = backupManga.mergedEntries
        if (refs.isEmpty()) return null
        // KUN -->
        // A pre-split payload carries the merge's sort mode only on its self-reference
        // (`manga_source = 6969`), which is appended last; a child row's mode is always 0, so the
        // first row would silently reset the merge to "no dedupe".
        val sortMode = (refs.firstOrNull { it.mangaSourceId == MERGED_SOURCE_ID } ?: refs.firstOrNull())
            ?.chapterSortMode ?: 0
        val infoRef = refs.firstOrNull { it.isInfoManga }
        val (infoSourceId, infoUrl) = EXHMigrations.migrateHitomiSourceAndUrl(
            infoRef?.mangaSourceId ?: 0L,
            infoRef?.mangaUrl.orEmpty(),
        )
        // KUN <--
        return RestoredMergeSettings(
            chapterSortMode = sortMode,
            // KUN -->
            infoMangaUrl = infoUrl,
            infoMangaSourceId = infoSourceId,
            // KUN <--
            copyReadState = false,
        )
    }
    // SY <--
}

// KUN -->
/** Categories the answer lists but this device could not match are not the same as none. */
internal fun answerHasNoCategories(requested: Boolean, backupManga: BackupManga): Boolean =
    requested && backupManga.categories.isEmpty()
// KUN <--
