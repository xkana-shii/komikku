package tachiyomi.data.chapter

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import komikun.sync.LiveChapterTombstoneRow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import logcat.LogPriority
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.chapter.ChapterMapper.mapChapter
import tachiyomi.data.subscribeToList
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterRemoteUpdate
import tachiyomi.domain.chapter.model.ChapterStats
import tachiyomi.domain.chapter.model.ChapterSummary
import tachiyomi.domain.chapter.model.ChapterThumbnail
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.model.ContentAccess
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ChapterRepositoryImpl(
    private val database: Database,
) : ChapterRepository {

    override suspend fun addAll(chapters: List<Chapter>): List<Chapter> {
        return try {
            database.transactionWithResult {
                chapters.mapNotNull { chapter ->
                    // KUN -->
                    // `ON CONFLICT DO NOTHING` returns no row when a concurrent sync already stored the
                    // chapter: skip it instead of letting awaitAsOne throw and abort the whole batch
                    val lastInsertId = database.chapterQueries.insert(
                        mangaId = chapter.mangaId,
                        remoteUrl = chapter.url,
                        remoteName = chapter.name,
                        remoteScanlators = chapter.scanlators,
                        remoteVolume = chapter.volume,
                        remoteNumber = chapter.number,
                        remoteDateUpload = chapter.dateUpload,
                        remoteOrder = chapter.sourceOrder,
                        remoteMemo = chapter.memo,
                        remoteLanguage = chapter.language,
                        remoteContentAccess = chapter.contentAccess.code.toLong(),
                        remoteUnlockAt = (chapter.contentAccess as? ContentAccess.Scheduled)?.unlockAt,
                        remoteNote = chapter.note,
                        remoteThumbnail = chapter.thumbnail,
                        remoteStats = chapter.stats,
                        remoteHasMusic = chapter.hasMusic,
                        userRead = chapter.read,
                        userBookmark = chapter.bookmark,
                        userLastPageRead = chapter.lastPageRead,
                        stateDateFetch = chapter.dateFetch,
                        // SY -->
                        lastModifiedAt = chapter.lastModifiedAt,
                        version = chapter.version,
                        isSyncing = 0L,
                        // SY <--
                        // KNS -->
                        userBookmarkColor = chapter.bookmarkColor.toLong(),
                        // KNS <--
                    ).awaitAsOneOrNull() ?: return@mapNotNull null
                    // KUN <--
                    chapter.copy(id = lastInsertId)
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            emptyList()
        }
    }

    override suspend fun update(chapterUpdate: ChapterUpdate) {
        partialUpdate(chapterUpdate)
    }

    override suspend fun updateAll(chapterUpdates: List<ChapterUpdate>) {
        partialUpdate(*chapterUpdates.toTypedArray())
    }

    override suspend fun updateAllRemote(chapterUpdates: List<ChapterRemoteUpdate>) {
        database.transaction {
            chapterUpdates.forEach { chapterUpdate ->
                database.chapterQueries.updateRemote(
                    name = chapterUpdate.name,
                    remoteScanlators = chapterUpdate.scanlators,
                    remoteVolume = chapterUpdate.volume,
                    remoteNumber = chapterUpdate.number,
                    remoteLanguage = chapterUpdate.language,
                    remoteContentAccess = chapterUpdate.contentAccess.code.toLong(),
                    remoteUnlockAt = (chapterUpdate.contentAccess as? ContentAccess.Scheduled)?.unlockAt,
                    remoteNote = chapterUpdate.note,
                    remoteThumbnail = chapterUpdate.thumbnail,
                    remoteStats = chapterUpdate.stats,
                    remoteHasMusic = chapterUpdate.hasMusic,
                    sourceOrder = chapterUpdate.sourceOrder,
                    dateUpload = chapterUpdate.dateUpload,
                    // KNS -->
                    stateDateFetch = chapterUpdate.dateFetch,
                    // KNS <--
                    chapterId = chapterUpdate.id,
                    memo = chapterUpdate.memo,
                )
            }
        }
    }

    override suspend fun updateFromRemote(
        removedIds: List<Long>,
        added: List<Chapter>,
        updated: List<ChapterRemoteUpdate>,
    ): List<Chapter> {
        return database.transactionWithResult {
            if (removedIds.isNotEmpty()) {
                database.chapterQueries.removeChaptersWithIds(removedIds)
            }

            val existing = added.map { it.mangaId }
                .distinct()
                .flatMap { mangaId ->
                    database.chapterQueries.getChaptersByMangaId(
                        mangaId,
                        false.toLong(),
                        // KMK -->
                        Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                        Manga.CHAPTER_SHOW_BOOKMARKED,
                        // KMK <--
                        ChapterMapper::mapChapter,
                    )
                        .awaitAsList()
                        .map { mangaId to it.url }
                }
                .toMutableSet()

            val stored = added
                .filter { existing.add(it.mangaId to it.url) }
                .mapNotNull { chapter ->
                    // KUN -->
                    // A concurrent sync may have inserted this chapter between the query above and here:
                    // `DO NOTHING` returns no row, so skip it rather than aborting the transaction
                    val lastInsertId = database.chapterQueries.insert(
                        mangaId = chapter.mangaId,
                        remoteUrl = chapter.url,
                        remoteName = chapter.name,
                        remoteScanlators = chapter.scanlators,
                        remoteVolume = chapter.volume,
                        remoteNumber = chapter.number,
                        remoteDateUpload = chapter.dateUpload,
                        remoteOrder = chapter.sourceOrder,
                        remoteMemo = chapter.memo,
                        remoteLanguage = chapter.language,
                        remoteContentAccess = chapter.contentAccess.code.toLong(),
                        remoteUnlockAt = (chapter.contentAccess as? ContentAccess.Scheduled)?.unlockAt,
                        remoteNote = chapter.note,
                        remoteThumbnail = chapter.thumbnail,
                        remoteStats = chapter.stats,
                        remoteHasMusic = chapter.hasMusic,
                        userRead = chapter.read,
                        userBookmark = chapter.bookmark,
                        userLastPageRead = chapter.lastPageRead,
                        stateDateFetch = chapter.dateFetch,
                        // SY -->
                        lastModifiedAt = chapter.lastModifiedAt,
                        version = chapter.version,
                        isSyncing = 0L,
                        // SY <--
                        // KNS -->
                        userBookmarkColor = chapter.bookmarkColor.toLong(),
                        // KNS <--
                    ).awaitAsOneOrNull() ?: return@mapNotNull null
                    // KUN <--
                    chapter.copy(id = lastInsertId)
                }
            updated.forEach { chapterUpdate ->
                database.chapterQueries.updateRemote(
                    name = chapterUpdate.name,
                    remoteScanlators = chapterUpdate.scanlators,
                    remoteVolume = chapterUpdate.volume,
                    remoteNumber = chapterUpdate.number,
                    remoteLanguage = chapterUpdate.language,
                    remoteContentAccess = chapterUpdate.contentAccess.code.toLong(),
                    remoteUnlockAt = (chapterUpdate.contentAccess as? ContentAccess.Scheduled)?.unlockAt,
                    remoteNote = chapterUpdate.note,
                    remoteThumbnail = chapterUpdate.thumbnail,
                    remoteStats = chapterUpdate.stats,
                    remoteHasMusic = chapterUpdate.hasMusic,
                    sourceOrder = chapterUpdate.sourceOrder,
                    dateUpload = chapterUpdate.dateUpload,
                    // KNS -->
                    stateDateFetch = chapterUpdate.dateFetch,
                    // KNS <--
                    chapterId = chapterUpdate.id,
                    memo = chapterUpdate.memo,
                )
            }

            stored
        }
    }

    private suspend fun partialUpdate(vararg chapterUpdates: ChapterUpdate) {
        database.transaction {
            chapterUpdates.forEach { chapterUpdate ->
                database.chapterQueries.update(
                    read = chapterUpdate.read,
                    bookmark = chapterUpdate.bookmark,
                    lastPageRead = chapterUpdate.lastPageRead,
                    dateFetch = chapterUpdate.dateFetch,
                    chapterId = chapterUpdate.id,
                    version = chapterUpdate.version,
                    // SY -->
                    lastModifiedAt = null,
                    isSyncing = null,
                    // SY <--
                    // KNS -->
                    bookmarkColor = chapterUpdate.bookmarkColor?.toLong(),
                    // KNS <--
                )
            }
        }
    }

    override suspend fun removeChaptersWithIds(chapterIds: List<Long>) {
        try {
            database.chapterQueries.removeChaptersWithIds(chapterIds)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }

    // KNS -->
    override suspend fun countChaptersByMangaId(mangaId: Long): Long {
        return database.chapterQueries.countChaptersByMangaId(mangaId).awaitAsOne()
    }
    // KNS <--

    override suspend fun getChapterByMangaId(mangaId: Long, applyFilter: Boolean): List<Chapter> {
        return database.chapterQueries
            .getChaptersByMangaId(
                mangaId,
                applyFilter.toLong(),
                // KMK -->
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                // KMK <--
                ChapterMapper::mapChapter,
            )
            .awaitAsList()
    }

    override suspend fun getLockedUnreadLibraryChapters(): List<Chapter> {
        return database.chapterQueries
            .getLockedUnreadLibraryChapters(::mapChapter)
            .awaitAsList()
    }

    override fun getLockedUnreadLibraryChaptersAsFlow(): Flow<List<Chapter>> {
        return database.chapterQueries
            .getLockedUnreadLibraryChapters(::mapChapter)
            .subscribeToList()
    }

    override suspend fun getChapterSummaryByMangaId(mangaId: Long): ChapterSummary {
        return database.chapterQueries
            .getChapterSummaryByMangaId(mangaId) { total, latestChapterNumber ->
                ChapterSummary(chapterCount = total, latestChapterNumber = latestChapterNumber)
            }
            .awaitAsOne()
    }

    override fun getLanguagesByMangaIdAsFlow(mangaId: Long): Flow<List<String>> {
        return database.chapterQueries
            .getLanguagesByMangaId(mangaId)
            .subscribeToList()
    }

    override suspend fun getScanlatorsByMangaId(mangaId: Long): List<String> {
        return database.chapterQueries
            .getScanlatorsByMangaId(mangaId)
            .awaitAsList()
            .flatMap { it.ifEmpty { listOf("") } }
            .distinct()
    }

    override fun getScanlatorsByMangaIdAsFlow(mangaId: Long): Flow<List<String>> {
        return database.chapterQueries
            .getScanlatorsByMangaId(mangaId)
            .subscribeToList()
            .map { scanlators -> scanlators.flatMap { it.ifEmpty { listOf("") } }.distinct() }
    }

    // KNS -->
    override fun getBookmarkColorsByMangaAsFlow(): Flow<Map<Long, Set<Int>>> {
        return database.chapterQueries
            .getBookmarkColorsByManga { mangaId, color -> mangaId to color.toInt() }
            .subscribeToList()
            .map { rows -> rows.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() } }
    }
    // KNS <--

    override suspend fun getBookmarkedChaptersByMangaId(mangaId: Long): List<Chapter> {
        return database.chapterQueries
            .getBookmarkedChaptersByMangaId(mangaId, ::mapChapter)
            .awaitAsList()
    }

    override suspend fun getChapterById(id: Long): Chapter? {
        return database.chapterQueries
            .getChapterById(id, ::mapChapter)
            .awaitAsOneOrNull()
    }

    override suspend fun getChapterByMangaIdAsFlow(mangaId: Long, applyFilter: Boolean): Flow<List<Chapter>> {
        return database.chapterQueries
            .getChaptersByMangaId(
                mangaId,
                applyFilter.toLong(),
                // KMK -->
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                // KMK <--
                ChapterMapper::mapChapter,
            )
            .subscribeToList()
    }

    override suspend fun getChapterByUrlAndMangaId(url: String, mangaId: Long): Chapter? {
        return database.chapterQueries
            .getChapterByUrlAndMangaId(mangaId, url, ::mapChapter)
            .awaitAsOneOrNull()
    }

    // KUN -->
    override suspend fun getChaptersByMangaIds(mangaIds: List<Long>): List<Chapter> {
        return database.ehQueries
            .getChaptersByMangaIds(mangaIds, ChapterMapper::mapChapter)
            .awaitAsList()
    }

    override suspend fun getChapterTombstoneCandidates(
        mangaIds: Collection<Long>,
        chapterUrls: Collection<String>,
    ): List<LiveChapterTombstoneRow> {
        if (mangaIds.isEmpty() || chapterUrls.isEmpty()) return emptyList()
        val urlSet = chapterUrls.toHashSet()
        val rows = ArrayList<LiveChapterTombstoneRow>()
        val ids = mangaIds.distinct().sorted()
        for (idChunk in ids.chunked(MAX_TOMBSTONE_BOUND_IDS)) {
            var afterMangaId = 0L
            var afterUrl = ""
            while (true) {
                val page = database.chapterQueries.getChapterTombstoneCandidatePage(
                    mangaIds = idChunk,
                    afterMangaId = afterMangaId,
                    afterUrl = afterUrl,
                    limit = MAX_TOMBSTONE_BOUND_IDS.toLong(),
                    mapper = { mangaId, remoteUrl, lastModifiedAt ->
                        LiveChapterTombstoneRow(mangaId, remoteUrl, lastModifiedAt)
                    },
                ).awaitAsList()
                page.forEach { row ->
                    if (row.url in urlSet) rows += row
                }
                if (page.size < MAX_TOMBSTONE_BOUND_IDS) break
                val last = page.last()
                afterMangaId = last.mangaId
                afterUrl = last.url
            }
        }
        return rows
    }
    // KUN <--

    // SY -->
    override suspend fun getChapterByUrl(url: String): List<Chapter> {
        return database.chapterQueries
            .getChapterByUrl(url, ::mapChapter)
            .awaitAsList()
    }

    override suspend fun getDedupedMergedChapters(
        mangaId: Long,
        sortMode: Int,
        applyFilter: Boolean,
    ): List<Chapter> {
        return database.chapterQueries
            .getDedupedMergedChapters(
                mangaId,
                sortMode.toLong(),
                applyFilter.toLong(),
                // KMK -->
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                // KMK <--
                ChapterMapper::mapChapter,
            )
            .awaitAsList()
    }

    override suspend fun getDedupedMergedChaptersAsFlow(
        mangaId: Long,
        sortMode: Int,
        applyFilter: Boolean,
    ): Flow<List<Chapter>> {
        return database.chapterQueries
            .getDedupedMergedChapters(
                mangaId,
                sortMode.toLong(),
                applyFilter.toLong(),
                // KMK -->
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                // KMK <--
                ChapterMapper::mapChapter,
            )
            .subscribeToList()
    }

    // KNS -->
    override fun getLanguagesByMergeIdAsFlow(mergeId: Long): Flow<List<String>> {
        return database.chapterQueries
            .getLanguagesByMergeId(mergeId)
            .subscribeToList()
    }
    // KNS <--

    override suspend fun getScanlatorsByMergeId(mangaId: Long): List<String> {
        return database.chapterQueries
            .getScanlatorsByMergeId(mangaId)
            .awaitAsList()
            .flatMap { it.ifEmpty { listOf("") } }
            .distinct()
    }

    override fun getScanlatorsByMergeIdAsFlow(mangaId: Long): Flow<List<String>> {
        return database.chapterQueries
            .getScanlatorsByMergeId(mangaId)
            .subscribeToList()
            .map { scanlators -> scanlators.flatMap { it.ifEmpty { listOf("") } }.distinct() }
    }
    // SY <--

    // KUN -->
    internal companion object {
        /** Bind ids per statement: SQLite allows 999 variables before Android 11. */
        const val MAX_TOMBSTONE_BOUND_IDS = 400
    }
    // KUN <--
}
