package tachiyomi.domain.manga.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.DuplicateKey
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MangaUserInfoUpdate
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.model.RemovedManga

interface MangaRepository {

    suspend fun getMangaById(id: Long): Manga

    // KUN -->
    /** [getMangaById] for a row that may already be gone: null instead of throwing. */
    suspend fun getMangaByIdOrNull(id: Long): Manga?

    /** The rows [getMangaById] would return for [ids], in one query; ids with no row are absent. */
    suspend fun getMangaByIds(ids: List<Long>): List<Manga>
    // KUN <--

    fun getMangaByIdAsFlow(id: Long): Flow<Manga>

    suspend fun getMangaByUrlAndSourceId(url: String, sourceId: Long): Manga?

    fun getMangaByUrlAndSourceIdAsFlow(url: String, sourceId: Long): Flow<Manga?>

    // KUN -->
    /**
     * Membership lookup among [sourceIds] whose stored URL matches [url]: first the user's
     * favourite (preferring [preferredSourceId], then the lowest id), otherwise the exact row under
     * [preferredSourceId] even when it is not a favourite, otherwise null. Hitomi source ids
     * canonicalise [url] before the lookup; any non-Hitomi call stays an exact string match.
     * Returns null when [sourceIds] is empty.
     */
    suspend fun getMembershipMangaByUrlAndSourceIds(
        url: String,
        sourceIds: List<Long>,
        preferredSourceId: Long,
    ): Manga?

    /**
     * Reactive form of [getMembershipMangaByUrlAndSourceIds]: removing the last favourite emits the
     * exact preferred-source row when one exists, or null when nothing matches.
     */
    fun getMembershipMangaByUrlAndSourceIdsAsFlow(
        url: String,
        sourceIds: List<Long>,
        preferredSourceId: Long,
    ): Flow<Manga?>
    // KUN <--

    suspend fun getFavorites(): List<Manga>

    suspend fun getReadMangaNotInLibrary(): List<Manga>

    suspend fun getLibraryManga(): List<LibraryManga>

    fun getLibraryMangaAsFlow(): Flow<List<LibraryManga>>

    fun getFavoritesBySourceId(sourceId: Long): Flow<List<Manga>>

    // KNS -->
    suspend fun getDuplicateCandidateKeys(id: Long): List<DuplicateKey>

    suspend fun getTrackDuplicateMangaIds(id: Long): List<Long>

    /** Library entries whose source names the same tracker entry as [id]'s source, apart from added tracks. */
    suspend fun getSourceTrackerDuplicateMangaIds(id: Long): List<Long>

    suspend fun getLibraryMangaWithChapterCount(ids: Collection<Long>): List<MangaWithChapterCount>
    // KNS <--

    suspend fun getUpcomingManga(
        statuses: Set<MangaStatus>,
        excludedCategories: List<Long>,
        includedCategories: List<Long>,
    ): Flow<List<Manga>>

    suspend fun resetViewerFlags(): Boolean

    // KUN -->
    /** Makes the next sync upload, as the newer copy, every manga that holds one of these parts. */
    suspend fun raiseVersions(categorized: Boolean, tracked: Boolean, customized: Boolean)
    // KUN <--

    suspend fun deleteNonLibraryManga(sourceIds: List<Long>, keepReadManga: Boolean)

    // KUN -->
    /**
     * Deletes the rows [deleteNonLibraryManga] would remove for the same arguments and returns them
     * in one statement, so the tombstones cannot disagree with what the delete actually removed.
     * Each carries the row's own `lastModifiedAt`, which the tombstone it queues is as new as.
     */
    suspend fun deleteNonLibraryMangaReturningKeys(
        sourceIds: List<Long>,
        keepReadManga: Boolean,
    ): List<RemovedManga>
    // KUN <--

    suspend fun setMangaCategories(mangaId: Long, categoryIds: List<Long>)

    suspend fun getExcludedScanlators(mangaId: Long): Set<String>

    suspend fun getExcludedScanlatorsByMangaIds(mangaIds: List<Long>): Map<Long, List<String>>

    fun getExcludedScanlatorsAsFlow(mangaId: Long): Flow<Set<String>>

    suspend fun setExcludedScanlators(mangaId: Long, excludedScanlators: Set<String>)

    suspend fun getIncludedLanguages(mangaId: Long): Set<String>

    suspend fun getIncludedLanguagesByMangaIds(mangaIds: List<Long>): Map<Long, List<String>>

    fun getIncludedLanguagesAsFlow(mangaId: Long): Flow<Set<String>>

    suspend fun setIncludedLanguages(mangaId: Long, includedLanguages: Set<String>)

    suspend fun update(update: MangaUpdate): Boolean

    suspend fun updateRemote(update: MangaRemoteUpdate): Boolean

    // KUN -->
    /**
     * Updates only the source-owned cover URL of [mangaId], leaving every other field untouched.
     * The write only succeeds while the entry still points at [staleUrl], the new URL differs, and
     * no sync is applying (`is_syncing = 0`); otherwise it fails so the recovery can be retried
     * after sync. It bumps `version` explicitly, since routine cover-only changes no longer do; the
     * SyncYomi triggers still stamp `last_modified_at`, so the new URL is uploaded.
     *
     * Syncing is best-effort: the recovered cover only wins when its version is strictly higher
     * than a peer's. Equal or higher peer versions keep the peer row. A cover-specific version or
     * reconciler is a follow-up.
     */
    suspend fun updateCover(mangaId: Long, staleUrl: String, thumbnailUrl: String): Boolean

    /**
     * Whether a sync is currently applying to [mangaId]. Used to avoid racing a recovery write.
     */
    suspend fun isSyncing(mangaId: Long): Boolean

    /**
     * Bumps `version` and `last_modified_at` of [mangaId] so the next sync delta uploads the manga.
     * Used by user actions that change data stored outside the manga row (history, custom info), which
     * the sync triggers cannot see. It is a no-op while a sync is applying (`is_syncing != 0`).
     */
    suspend fun bumpSyncVersion(mangaId: Long)
    // KUN <--

    suspend fun updateAll(mangaUpdates: List<MangaUpdate>): Boolean

    suspend fun insertNetworkManga(
        manga: List<Manga>,
        // KMK -->
        updateInfo: Boolean = true,
        // KMK <--
    ): List<Manga>

    // SY -->
    suspend fun getMangaBySourceId(sourceId: Long): List<Manga>

    suspend fun getAll(): List<Manga>

    suspend fun deleteManga(mangaId: Long)

    suspend fun getReadMangaNotInLibraryView(): List<LibraryManga>

    // KUN -->

    // Replaces *every* override: a null argument clears that field, it does not keep the

    // stored value. Callers must go through SyncStateBumper afterwards or the edit never moves

    // `version` and loses the server's merge (see SyncStateBumper.bumpForCustomInfoEdit).

    // KUN <--

    suspend fun updateUserInfo(
        mangaId: Long,
        title: String?,
        author: String?,
        artist: String?,
        thumbnailUrl: String?,
        description: String?,
        genre: List<String>?,
        status: Long?,
        // KNS -->
        altTitles: List<String>?,
        score: Int?,
        // KNS <--
    )

    suspend fun updateUserInfoAll(updates: List<MangaUserInfoUpdate>)

    suspend fun getExhFavoriteMangaWithMetadata(): List<Manga>
    // SY <--
}
