package tachiyomi.data.manga

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import exh.metadata.metadata.syMetadata
import exh.source.EH_SOURCE_ID
import exh.source.EXH_SOURCE_ID
import komikun.hitomi.HitomiIdentity
import komikun.hitomi.HitomiUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import logcat.LogPriority
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.data.subscribeToList
import tachiyomi.data.subscribeToOne
import tachiyomi.data.subscribeToOneOrNull
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.DuplicateKey
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaRemoteUpdate
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.model.MangaUserInfoUpdate
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.model.RemovedManga
import tachiyomi.domain.manga.repository.MangaRepository
import kotlin.time.Clock

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class MangaRepositoryImpl(
    private val database: Database,
) : MangaRepository {

    override suspend fun getMangaById(id: Long): Manga {
        return database.mangaQueries
            .getMangaById(id, MangaMapper::mapManga)
            .awaitAsOne()
    }

    // KUN -->
    override suspend fun getMangaByIdOrNull(id: Long): Manga? {
        return database.mangaQueries
            .getMangaById(id, MangaMapper::mapManga)
            .awaitAsOneOrNull()
    }

    override suspend fun getMangaByIds(ids: List<Long>): List<Manga> {
        if (ids.isEmpty()) return emptyList()
        // one bind variable per id, so a large selection needs chunking to fit SQLite's limit
        return ids.chunked(MAX_BOUND_IDS).flatMap { chunk ->
            database.mangaQueries
                .getMangaByIds(chunk, MangaMapper::mapManga)
                .awaitAsList()
        }
    }

    override suspend fun isSyncing(mangaId: Long): Boolean {
        return database.mangaQueries
            .getMangaIsSyncing(mangaId)
            .awaitAsOneOrNull()
            ?.let { it != 0L }
            ?: false
    }
    override suspend fun bumpSyncVersion(mangaId: Long) {
        database.mangaQueries.bumpSyncVersion(mangaId)
    }
    // KUN <--

    override fun getMangaByIdAsFlow(id: Long): Flow<Manga> {
        return database.mangaQueries
            .getMangaById(id, MangaMapper::mapManga)
            .subscribeToOne()
    }

    // KUN -->
    override suspend fun getMangaByUrlAndSourceId(url: String, sourceId: Long): Manga? {
        val canonicalUrl = HitomiUrl.canonicalizeUrlForSource(sourceId, url)
        if (!HitomiIdentity.isHitomiSourceId(sourceId)) {
            return database.mangaQueries
                .getMangaByUrlAndSource(sourceId, canonicalUrl, MangaMapper::mapManga)
                .awaitAsOneOrNull()
        }
        // Indexed exact lookup first (UNIQUE(source_id, remote_url)): a canonical favourite row wins
        // the favorite > canonical-url > id ranking outright, so the common canonical restore
        // lookup reads one index row instead of mapping every row of the source.
        val exact = database.mangaQueries
            .getMangaByUrlAndSource(sourceId, canonicalUrl, MangaMapper::mapManga)
            .awaitAsOneOrNull()
        if (exact != null && exact.favorite) return exact
        // A legacy alias row can still win (a favourite alias outranks an exact non-favourite row),
        // so narrow the remaining candidates in SQL by the gallery id rather than loading the whole
        // source; selectLegacyHitomiRow applies the exact identity check and the favorite > canonical
        // > id ranking. A query with no parseable gallery id can only match its unique exact row,
        // which is already known, so there is no fallback to run.
        val galleryId = HitomiUrl.hlIdFromUrl(canonicalUrl) ?: return exact
        val candidates = database.mangaQueries
            .getHitomiLegacyCandidates(
                sourceId = sourceId,
                slashPattern = "%/$galleryId.html%",
                dashPattern = "%-$galleryId.html%",
                mapper = MangaMapper::mapManga,
            )
            .awaitAsList()
        return candidates.selectLegacyHitomiRow(canonicalUrl)
    }

    override fun getMangaByUrlAndSourceIdAsFlow(url: String, sourceId: Long): Flow<Manga?> {
        val canonicalUrl = HitomiUrl.canonicalizeUrlForSource(sourceId, url)
        if (!HitomiIdentity.isHitomiSourceId(sourceId)) {
            return database.mangaQueries
                .getMangaByUrlAndSource(sourceId, canonicalUrl, MangaMapper::mapManga)
                .subscribeToOneOrNull()
        }
        // Mirror the suspend lookup reactively: react to any row under this source so legacy
        // non-canonical rows match by gallery identity in id order too.
        return database.mangaQueries
            .getBySource(sourceId, MangaMapper::mapManga)
            .subscribeToList()
            .map { rows -> rows.selectLegacyHitomiRow(canonicalUrl) }
            .distinctUntilChanged()
    }

    private fun List<Manga>.selectLegacyHitomiRow(canonicalUrl: String): Manga? =
        filter { HitomiUrl.canonicalUrl(it.url) == canonicalUrl }
            .sortedWith(
                compareBy<Manga> { if (it.favorite) 0 else 1 }
                    .thenBy { if (it.url == canonicalUrl) 0 else 1 }
                    .thenBy { it.id },
            )
            .firstOrNull()

    override suspend fun getMembershipMangaByUrlAndSourceIds(
        url: String,
        sourceIds: List<Long>,
        preferredSourceId: Long,
    ): Manga? {
        if (sourceIds.isEmpty()) return null
        val lookupUrl = canonicalMembershipLookupUrl(url, sourceIds, preferredSourceId)
        if (!isHitomiMembershipLookup(sourceIds, preferredSourceId)) {
            return database.mangaQueries
                .getMembershipByUrlAndSourceIds(
                    remoteUrl = lookupUrl,
                    sourceIds = sourceIds,
                    preferredSourceId = preferredSourceId,
                    mapper = MangaMapper::mapManga,
                )
                .awaitAsOneOrNull()
        }
        // Rows written before URL canonicalisation keep a legacy Hitomi URL, which the exact SQL
        // match cannot see, so load the sources' rows and rank them by identity in Kotlin.
        return database.mangaQueries
            .getBySourceIds(sourceIds, MangaMapper::mapManga)
            .awaitAsList()
            .selectMembershipManga(lookupUrl, sourceIds, preferredSourceId)
    }

    override fun getMembershipMangaByUrlAndSourceIdsAsFlow(
        url: String,
        sourceIds: List<Long>,
        preferredSourceId: Long,
    ): Flow<Manga?> {
        if (sourceIds.isEmpty()) return flowOf(null)
        val lookupUrl = canonicalMembershipLookupUrl(url, sourceIds, preferredSourceId)
        if (!isHitomiMembershipLookup(sourceIds, preferredSourceId)) {
            return database.mangaQueries
                .getMembershipByUrlAndSourceIds(
                    remoteUrl = lookupUrl,
                    sourceIds = sourceIds,
                    preferredSourceId = preferredSourceId,
                    mapper = MangaMapper::mapManga,
                )
                .subscribeToOneOrNull()
        }
        // Reactive mirror of the suspend lookup, reacting to every row under these Hitomi sources.
        return database.mangaQueries
            .getBySourceIds(sourceIds, MangaMapper::mapManga)
            .subscribeToList()
            .map { rows -> rows.selectMembershipManga(lookupUrl, sourceIds, preferredSourceId) }
            .distinctUntilChanged()
    }

    private fun isHitomiMembershipLookup(sourceIds: List<Long>, preferredSourceId: Long): Boolean =
        sourceIds.any { HitomiIdentity.isHitomiSourceId(it) } ||
            HitomiIdentity.isHitomiSourceId(preferredSourceId)

    private fun List<Manga>.selectMembershipManga(
        canonicalUrl: String,
        sourceIds: List<Long>,
        preferredSourceId: Long,
    ): Manga? {
        val allowedSourceIds = sourceIds.toSet()
        return asSequence()
            .filter { it.source in allowedSourceIds }
            // Each row is matched on its own source's identity so non-Hitomi rows stay exact.
            .filter { HitomiUrl.canonicalizeUrlForSource(it.source, it.url) == canonicalUrl }
            // Foreign non-favourites are never returned; the preferred source's non-favourite is.
            .filter { it.favorite || it.source == preferredSourceId }
            .sortedWith(
                compareBy<Manga> { if (it.favorite) 0 else 1 }
                    .thenBy { if (it.source == preferredSourceId) 0 else 1 }
                    .thenBy { it.id },
            )
            .firstOrNull()
    }

    private fun canonicalMembershipLookupUrl(
        url: String,
        sourceIds: List<Long>,
        preferredSourceId: Long,
    ): String = HitomiUrl.canonicalizeUrlForSources(sourceIds + preferredSourceId, url)
    // KUN <--

    override suspend fun getFavorites(): List<Manga> {
        return database.mangaQueries
            .getFavorites(MangaMapper::mapManga)
            .awaitAsList()
    }

    override suspend fun getReadMangaNotInLibrary(): List<Manga> {
        return database.mangaQueries
            .getReadMangaNotInLibrary(MangaMapper::mapManga)
            .awaitAsList()
    }

    override suspend fun getLibraryManga(): List<LibraryManga> {
        return database.libraryViewQueries
            .library(MangaMapper::mapLibraryManga)
            .awaitAsList()
    }

    override fun getLibraryMangaAsFlow(): Flow<List<LibraryManga>> {
        return database.libraryViewQueries
            .library(MangaMapper::mapLibraryManga)
            .subscribeToList()
    }

    override fun getFavoritesBySourceId(sourceId: Long): Flow<List<Manga>> {
        return database.mangaQueries
            .getFavoriteBySourceId(sourceId, MangaMapper::mapManga)
            .subscribeToList()
    }

    // KNS -->
    override suspend fun getDuplicateCandidateKeys(id: Long): List<DuplicateKey> {
        return database.mangaQueries
            .getDuplicateCandidateKeys(id) { mangaId, remoteTitle, userTitle, remoteAuthor, userAuthor ->
                DuplicateKey(
                    id = mangaId,
                    titles = listOfNotNull(userTitle, remoteTitle),
                    authors = listOfNotNull(userAuthor, remoteAuthor),
                )
            }
            .awaitAsList()
    }

    override suspend fun getTrackDuplicateMangaIds(id: Long): List<Long> {
        return database.mangaQueries.getTrackDuplicateMangaIds(id).awaitAsList()
    }

    override suspend fun getLibraryMangaWithChapterCount(ids: Collection<Long>): List<MangaWithChapterCount> {
        if (ids.isEmpty()) return emptyList()
        return database.mangaQueries
            .getLibraryMangaWithChapterCountByIds(ids, MangaMapper::mapMangaWithChapterCount)
            .awaitAsList()
    }
    // KNS <--

    override suspend fun getUpcomingManga(
        statuses: Set<MangaStatus>,
        excludedCategories: List<Long>,
        includedCategories: List<Long>,
    ): Flow<List<Manga>> {
        val timeZone = TimeZone.currentSystemDefault()
        val startOfDay = Clock.System.now().toLocalDateTime(timeZone).date.atStartOfDayIn(timeZone)
        return database.mangaQueries
            .getUpcomingManga(
                startOfDay = startOfDay,
                statuses = statuses,
                includedEmpty = includedCategories.isEmpty(),
                includedCategories = includedCategories,
                excludedEmpty = excludedCategories.isEmpty(),
                excludedCategories = excludedCategories,
                mapper = MangaMapper::mapManga,
            )
            .subscribeToList()
    }

    override suspend fun resetViewerFlags(): Boolean {
        return try {
            database.mangaQueries.resetViewerFlags()
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    // KUN -->
    override suspend fun raiseVersions(categorized: Boolean, tracked: Boolean, customized: Boolean) {
        database.transaction {
            if (categorized) database.mangaQueries.raiseVersionOfCategorized()
            if (tracked) database.mangaQueries.raiseVersionOfTracked()
            if (customized) database.mangaQueries.raiseVersionOfCustomized()
        }
    }
    // KUN <--

    override suspend fun deleteNonLibraryManga(sourceIds: List<Long>, keepReadManga: Boolean) {
        database.mangaQueries.deleteNonLibraryManga(sourceIds, keepReadManga.toLong())
    }

    // KUN -->
    override suspend fun deleteNonLibraryMangaReturningKeys(
        sourceIds: List<Long>,
        keepReadManga: Boolean,
    ): List<RemovedManga> {
        return database.mangaQueries
            .deleteNonLibraryMangaReturningKeys(sourceIds, keepReadManga.toLong())
            .awaitAsList()
            .map { RemovedManga(it.source_id, it.remote_url, it.last_modified_at) }
    }
    // KUN <--

    override suspend fun setMangaCategories(mangaId: Long, categoryIds: List<Long>) {
        database.transaction {
            database.manga_categoryQueries.deleteMangaCategoryByMangaId(mangaId)
            categoryIds.forEach { categoryId ->
                database.manga_categoryQueries.insert(mangaId, categoryId)
            }
        }
    }

    override suspend fun getExcludedScanlators(mangaId: Long): Set<String> {
        return database.excluded_scanlatorQueries
            .getExcludedScanlatorsByMangaId(mangaId)
            .awaitAsList()
            .toSet()
    }

    override suspend fun getExcludedScanlatorsByMangaIds(mangaIds: List<Long>): Map<Long, List<String>> {
        return database.excluded_scanlatorQueries
            .getExcludedScanlatorsByMangaIds(mangaIds)
            .awaitAsList()
            .groupBy({ it.manga_id }, { it.scanlator })
    }

    override fun getExcludedScanlatorsAsFlow(mangaId: Long): Flow<Set<String>> {
        return database.excluded_scanlatorQueries
            .getExcludedScanlatorsByMangaId(mangaId)
            .subscribeToList()
            .map { it.toSet() }
    }

    override suspend fun setExcludedScanlators(mangaId: Long, excludedScanlators: Set<String>) {
        database.transaction {
            val currentExcluded = database.excluded_scanlatorQueries
                .getExcludedScanlatorsByMangaId(mangaId)
                .awaitAsList()
                .toSet()
            val toAdd = excludedScanlators.minus(currentExcluded)
            for (scanlator in toAdd) {
                database.excluded_scanlatorQueries.insert(mangaId, scanlator)
            }
            val toRemove = currentExcluded.minus(excludedScanlators)
            database.excluded_scanlatorQueries.remove(mangaId, toRemove)
            // KUN -->
            // The filter is stored in a child table, so the manga row (and its version/timestamp)
            // would not change and delta sync would never upload the edit. Bump both explicitly;
            // restore writes the child rows directly and deliberately does not call this path.
            if (toAdd.isNotEmpty() || toRemove.isNotEmpty()) {
                database.mangaQueries.bumpSyncVersion(mangaId)
            }
            // KUN <--
        }
    }

    override suspend fun update(update: MangaUpdate): Boolean {
        return try {
            partialUpdate(update)
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    override suspend fun updateAll(mangaUpdates: List<MangaUpdate>): Boolean {
        return try {
            partialUpdate(*mangaUpdates.toTypedArray())
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    override suspend fun updateRemote(update: MangaRemoteUpdate): Boolean {
        return try {
            database.mangaQueries.updateRemote(
                artist = update.artist,
                author = update.author,
                description = update.description,
                genre = update.genre,
                title = update.title,
                status = update.status,
                thumbnailUrl = update.thumbnailUrl,
                initialized = update.initialized,
                coverLastModified = update.coverLastModified,
                updateStrategy = update.updateStrategy,
                memo = update.memo,
                remoteAltTitles = update.altTitles,
                remoteBanner = update.banner,
                remoteLanguage = update.language,
                remoteContentRating = update.contentRating,
                remoteRating = update.rating,
                remoteReadingMode = update.preferredReadingMode?.code?.toLong(),
                remoteOriginalLanguage = update.originalLanguage,
                remoteExternalLinks = update.externalLinks,
                remoteExtraInfo = update.extraInfo,
                remoteTrackers = update.trackers,
                remoteStats = update.stats,
                mangaId = update.id,
            )
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }

    // KUN -->
    override suspend fun updateCover(mangaId: Long, staleUrl: String, thumbnailUrl: String): Boolean {
        return try {
            database.mangaQueries.updateCover(
                thumbnailUrl = thumbnailUrl,
                mangaId = mangaId,
                staleUrl = staleUrl,
            ).awaitAsOneOrNull() != null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            false
        }
    }
    // KUN <--

    override suspend fun insertNetworkManga(
        manga: List<Manga>,
        // KMK -->
        updateInfo: Boolean,
        // KMK <--
    ): List<Manga> {
        return database.transactionWithResult {
            manga.map {
                // KUN -->
                // Normalize both the source id (legacy 6910 maps to the first delegated id) and the
                // gallery URL so the stored row and the returned model match lookup/merge/restore.
                val (sourceId, remoteUrl) = HitomiIdentity.normalizeIdentity(it.source, it.url)
                // A legacy alias row still carrying a non-canonical URL would otherwise miss the
                // unique (source_id, remote_url) conflict and gain a canonical shadow row. When no
                // exact canonical row exists, promote the deterministic alias in place (keeping its
                // id, chapters and library state) so the normal conflict update below applies the
                // fresh details to that same row. The first delegated source also owns residual
                // old-id rows; other Hitomi languages only resolve their own id.
                if (HitomiIdentity.isHitomiSourceId(it.source) &&
                    database.mangaQueries
                        .getMangaByUrlAndSource(sourceId, remoteUrl, MangaMapper::mapManga)
                        .awaitAsOneOrNull() == null
                ) {
                    val aliasSourceIds = if (sourceId == HitomiIdentity.delegatedSourceId(HitomiIdentity.OLD_SOURCE_ID)) {
                        listOf(sourceId, HitomiIdentity.OLD_SOURCE_ID)
                    } else {
                        listOf(sourceId)
                    }
                    val legacy = database.mangaQueries
                        .getBySourceIds(aliasSourceIds, MangaMapper::mapManga)
                        .awaitAsList()
                        .selectLegacyHitomiRow(remoteUrl)
                    if (legacy != null) {
                        database.mangaQueries.normalizeHitomiMangaIdentity(
                            sourceId = sourceId,
                            remoteUrl = remoteUrl,
                            mangaId = legacy.id,
                        )
                    }
                }
                // KUN <--
                database.mangaQueries.insertNetworkManga(
                    sourceId = sourceId,
                    remoteUrl = remoteUrl,
                    // SY -->
                    remoteTitle = it.ogTitle,
                    remoteArtist = it.ogArtist,
                    remoteAuthor = it.ogAuthor,
                    remoteCover = it.ogThumbnailUrl,
                    remoteDescription = it.ogDescription,
                    remoteGenre = it.ogGenre,
                    remoteStatus = MangaStatus.fromCode(it.ogStatus.toInt()),
                    // SY <--
                    userFavoriteAt = if (it.favorite) it.dateAdded else null,
                    stateChapterLastUpdate = it.lastUpdate,
                    stateChapterNextUpdate = it.nextUpdate,
                    stateChapterFetchInterval = it.fetchInterval.toLong(),
                    stateInitialized = it.initialized,
                    userReaderFlags = it.viewerFlags,
                    userChapterFlags = it.chapterFlags,
                    stateCoverLastModified = it.coverLastModified,
                    remoteUpdateStrategy = it.updateStrategy,
                    remoteMemo = it.memo,
                    remoteAltTitles = it.altTitles,
                    remoteBanner = it.banner,
                    remoteLanguage = it.language,
                    remoteContentRating = it.contentRating,
                    remoteRating = it.rating,
                    remoteReadingMode = it.preferredReadingMode?.code?.toLong(),
                    remoteOriginalLanguage = it.originalLanguage,
                    remoteExternalLinks = it.externalLinks,
                    remoteExtraInfo = it.extraInfo,
                    remoteTrackers = it.trackers,
                    remoteStats = it.stats,
                    // SY -->
                    updateTitle = it.ogTitle.isNotBlank(),
                    updateCover = !it.ogThumbnailUrl.isNullOrBlank(),
                    // SY <--
                    updateDetails = it.initialized,
                    // KMK -->
                    updateInfo = updateInfo,
                    // KMK <--
                    mapper = MangaMapper::mapManga,
                )
                    .awaitAsOne()
            }
        }
    }

    private suspend fun partialUpdate(vararg mangaUpdates: MangaUpdate) {
        database.transaction {
            mangaUpdates.forEach { value ->
                with(value) {
                    // KUN -->
                    val sourceValue = source
                    val urlValue = url
                    var writeSource = sourceValue
                    var writeUrl = urlValue
                    if (sourceValue != null || urlValue != null) {
                        val existing = database.mangaQueries
                            .getMangaById(id, MangaMapper::mapManga)
                            .awaitAsOneOrNull()
                        val effectiveSource = sourceValue ?: existing?.source
                        if (urlValue != null && effectiveSource != null) {
                            writeUrl = HitomiUrl.canonicalizeUrlForSource(effectiveSource, urlValue)
                        }
                        if (sourceValue != null) {
                            writeSource = HitomiIdentity.normalizeSourceId(sourceValue)
                            if (urlValue == null && effectiveSource != null) {
                                existing?.url?.let { existingUrl ->
                                    val canonical = HitomiUrl.canonicalizeUrlForSource(effectiveSource, existingUrl)
                                    if (canonical != existingUrl) writeUrl = canonical
                                }
                            }
                        }
                    }
                    // KUN <--
                    database.mangaQueries.update(
                        source = writeSource,
                        url = writeUrl,
                        userFavoriteAtSet = favorite != null,
                        userFavoriteAt = if (favorite == true) dateAdded else null,
                        lastUpdate = lastUpdate,
                        nextUpdate = nextUpdate,
                        calculateInterval = fetchInterval?.toLong(),
                        viewer = viewerFlags,
                        chapterFlags = chapterFlags,
                        coverLastModified = coverLastModified,
                        mangaId = id,
                        version = version,
                        // SY -->
                        lastModifiedAt = null,
                        isSyncing = null,
                        remoteMemo = memo,
                        // SY <--
                        notes = notes,
                        // KNS -->
                        blacklistedChapters = blacklistedChapters,
                        scanlatorPriority = scanlatorPriority,
                        scanlatorRangeRules = scanlatorRangeRules,
                        smartMergeOverrideSet = isSet(MangaUpdate::smartMergeOverride),
                        smartMergeOverride = smartMergeOverride,
                        // KNS <--
                    )
                }
            }
        }
    }

    // SY -->
    override suspend fun getMangaBySourceId(sourceId: Long): List<Manga> {
        return database.mangaQueries
            .getBySource(sourceId, MangaMapper::mapManga)
            .awaitAsList()
    }

    override suspend fun getAll(): List<Manga> {
        return database.mangaQueries
            .getAll(MangaMapper::mapManga)
            .awaitAsList()
    }

    override suspend fun deleteManga(mangaId: Long) {
        database.mangaQueries.deleteById(mangaId)
    }

    override suspend fun getReadMangaNotInLibraryView(): List<LibraryManga> {
        return database.libraryViewQueries
            .readMangaNonLibrary(MangaMapper::mapLibraryManga)
            .awaitAsList()
    }

    override suspend fun updateUserInfo(
        mangaId: Long,
        title: String?,
        author: String?,
        artist: String?,
        thumbnailUrl: String?,
        description: String?,
        genre: List<String>?,
        status: Long?,
    ) {
        updateUserInfoAll(
            listOf(
                MangaUserInfoUpdate(mangaId, title, author, artist, thumbnailUrl, description, genre, status),
            ),
        )
    }

    override suspend fun updateUserInfoAll(updates: List<MangaUserInfoUpdate>) {
        database.transaction {
            updates.forEach { update ->
                database.mangaQueries.updateUserInfo(
                    userTitle = update.title,
                    userAuthor = update.author,
                    userArtist = update.artist,
                    userThumbnailUrl = update.thumbnailUrl,
                    userDescription = update.description,
                    userGenre = update.genre,
                    userStatus = update.status,
                    id = update.id,
                )
            }
        }
    }

    override suspend fun getExhFavoriteMangaWithMetadata(): List<Manga> {
        // KUN -->
        // SY joins `search_metadata` in SQL; the port folds it into the memo, so this filters the
        // same two favorite queries on `memo.syMetadata()` instead.
        return (
            database.mangaQueries.getFavoriteBySourceId(EH_SOURCE_ID, MangaMapper::mapManga).awaitAsList() +
                database.mangaQueries.getFavoriteBySourceId(EXH_SOURCE_ID, MangaMapper::mapManga).awaitAsList()
            )
            .filter { it.memo.syMetadata() != null }
        // KUN <--
    }
    // SY <--
}

// KUN -->
/** Bind ids per statement: SQLite allows 999 variables before Android 11, 32766 after. */
private const val MAX_BOUND_IDS = 900
// KUN <--
