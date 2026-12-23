package tachiyomi.domain.chapter.repository

import komikun.sync.LiveChapterTombstoneRow
import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterRemoteUpdate
import tachiyomi.domain.chapter.model.ChapterSummary
import tachiyomi.domain.chapter.model.ChapterUpdate

interface ChapterRepository {

    suspend fun addAll(chapters: List<Chapter>): List<Chapter>

    suspend fun update(chapterUpdate: ChapterUpdate)

    suspend fun updateAll(chapterUpdates: List<ChapterUpdate>)

    suspend fun updateAllRemote(chapterUpdates: List<ChapterRemoteUpdate>)

    suspend fun updateFromRemote(
        removedIds: List<Long>,
        added: List<Chapter>,
        updated: List<ChapterRemoteUpdate>,
    ): List<Chapter>

    suspend fun removeChaptersWithIds(chapterIds: List<Long>)

    suspend fun getChapterByMangaId(mangaId: Long, applyFilter: Boolean = false): List<Chapter>

    // KNS -->
    /** How many chapters are stored for [mangaId], without loading them. */
    suspend fun countChaptersByMangaId(mangaId: Long): Long
    // KNS <--

    // KUN -->
    suspend fun getChaptersByMangaIds(mangaIds: List<Long>): List<Chapter>

    /**
     * Live local chapters under [mangaIds] whose URL is in [chapterUrls], selected as identity and
     * modification time only. Used by the sync tombstone sweep so it never loads the whole library.
     */
    suspend fun getChapterTombstoneCandidates(
        mangaIds: Collection<Long>,
        chapterUrls: Collection<String>,
    ): List<LiveChapterTombstoneRow>
    // KUN <--

    suspend fun getLockedUnreadLibraryChapters(): List<Chapter>

    fun getLockedUnreadLibraryChaptersAsFlow(): Flow<List<Chapter>>

    suspend fun getChapterSummaryByMangaId(mangaId: Long): ChapterSummary

    suspend fun getScanlatorsByMangaId(mangaId: Long): List<String>

    fun getScanlatorsByMangaIdAsFlow(mangaId: Long): Flow<List<String>>

    fun getLanguagesByMangaIdAsFlow(mangaId: Long): Flow<List<String>>

    // KNS -->
    /** Bookmark color values of each manga's bookmarked chapters (merged entries include their members'). */
    fun getBookmarkColorsByMangaAsFlow(): Flow<Map<Long, Set<Int>>>
    // KNS <--

    suspend fun getBookmarkedChaptersByMangaId(mangaId: Long): List<Chapter>

    suspend fun getChapterById(id: Long): Chapter?

    suspend fun getChapterByMangaIdAsFlow(mangaId: Long, applyFilter: Boolean = false): Flow<List<Chapter>>

    suspend fun getChapterByUrlAndMangaId(url: String, mangaId: Long): Chapter?

    // SY -->
    suspend fun getChapterByUrl(url: String): List<Chapter>

    suspend fun getDedupedMergedChapters(
        mangaId: Long,
        sortMode: Int,
        applyFilter: Boolean = false,
    ): List<Chapter>

    suspend fun getDedupedMergedChaptersAsFlow(
        mangaId: Long,
        sortMode: Int,
        applyFilter: Boolean = false,
    ): Flow<List<Chapter>>

    suspend fun getScanlatorsByMergeId(mangaId: Long): List<String>

    fun getScanlatorsByMergeIdAsFlow(mangaId: Long): Flow<List<String>>

    // KNS -->
    fun getLanguagesByMergeIdAsFlow(mergeId: Long): Flow<List<String>>
    // KNS <--
    // SY <--
}
