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
import kotlinx.coroutines.flow.combine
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
        val aliasSourceIds = aliasSourceIdsFor(sourceId)
        // Indexed exact lookup first (UNIQUE(source_id, remote_url)) for the target source and its
        // alias ids: a requested-source canonical favourite row wins the whole ranking outright, so
        // the common canonical restore lookup reads one index row instead of mapping every row of
        // the source. An alias-source (old-id) favourite is ranked below the requested-source row,
        // so it cannot early-return across a coexisting target row.
        val exact = database.mangaQueries
            .getMangaByUrlAndSourceIds(aliasSourceIds, canonicalUrl, MangaMapper::mapManga)
            .awaitAsList()
        exact.filter { it.source == sourceId && it.favorite }.minByOrNull { it.id }?.let { return it }
        // A same-source legacy alias row can still win (a favourite alias outranks an exact
        // non-favourite row), so query only the aliases' non-canonical rows through the partial
        // index narrowed by gallery id, then apply the exact identity check and the source >
        // favorite > canonical > id ranking. A query with no parseable gallery id can only match
        // its unique exact rows, already known.
        val galleryId = HitomiUrl.hlIdFromUrl(canonicalUrl)
            ?: return exact.selectLegacyHitomiRow(canonicalUrl, sourceId)
        val candidates = legacyHitomiCandidates(aliasSourceIds, galleryId)
        return (exact + candidates).selectLegacyHitomiRow(canonicalUrl, sourceId)
    }

    override fun getMangaByUrlAndSourceIdAsFlow(url: String, sourceId: Long): Flow<Manga?> {
        val canonicalUrl = HitomiUrl.canonicalizeUrlForSource(sourceId, url)
        if (!HitomiIdentity.isHitomiSourceId(sourceId)) {
            return database.mangaQueries
                .getMangaByUrlAndSource(sourceId, canonicalUrl, MangaMapper::mapManga)
                .subscribeToOneOrNull()
        }
        val aliasSourceIds = aliasSourceIdsFor(sourceId)
        // Combine the indexed exact rows with the partial-index legacy aliases narrowed by gallery
        // id, so both stay reactive without loading every legacy row of the source.
        val exactFlow = database.mangaQueries
            .getMangaByUrlAndSourceIds(aliasSourceIds, canonicalUrl, MangaMapper::mapManga)
            .subscribeToList()
        val galleryId = HitomiUrl.hlIdFromUrl(canonicalUrl)
        if (galleryId == null) {
            return exactFlow
                .map { rows -> rows.selectLegacyHitomiRow(canonicalUrl, sourceId) }
                .distinctUntilChanged()
        }
        val legacyFlow = legacyHitomiCandidatesAsFlow(aliasSourceIds, galleryId)
        return combine(exactFlow, legacyFlow) { exact, legacy ->
            (exact + legacy).selectLegacyHitomiRow(canonicalUrl, sourceId)
        }.distinctUntilChanged()
    }

    private fun List<Manga>.selectLegacyHitomiRow(
        canonicalUrl: String,
        preferredSourceId: Long? = null,
    ): Manga? =
        filter { HitomiUrl.canonicalUrl(it.url) == canonicalUrl }
            .sortedWith(
                compareBy<Manga> {
                    if (preferredSourceId != null && it.source != preferredSourceId) 1 else 0
                }
                    .thenBy { if (it.favorite) 0 else 1 }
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
        // match cannot see: combine the indexed exact row with the partial-index legacy aliases
        // scoped to these sources and rank them by identity in Kotlin.
        val exact = database.mangaQueries
            .getMembershipByUrlAndSourceIds(
                remoteUrl = lookupUrl,
                sourceIds = sourceIds,
                preferredSourceId = preferredSourceId,
                mapper = MangaMapper::mapManga,
            )
            .awaitAsOneOrNull()
        val galleryId = HitomiUrl.hlIdFromUrl(lookupUrl) ?: return exact
        val legacy = legacyHitomiCandidates(sourceIds, galleryId)
        return (listOfNotNull(exact) + legacy).selectMembershipManga(lookupUrl, sourceIds, preferredSourceId)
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
        // Reactive mirror of the suspend lookup: combine the indexed exact row flow with the
        // partial-index legacy alias flow, both bounded to these source ids.
        val exactFlow = database.mangaQueries
            .getMembershipByUrlAndSourceIds(
                remoteUrl = lookupUrl,
                sourceIds = sourceIds,
                preferredSourceId = preferredSourceId,
                mapper = MangaMapper::mapManga,
            )
            .subscribeToOneOrNull()
        val galleryId = HitomiUrl.hlIdFromUrl(lookupUrl) ?: return exactFlow.distinctUntilChanged()
        val legacyFlow = legacyHitomiCandidatesAsFlow(sourceIds, galleryId)
        return combine(exactFlow, legacyFlow) { exact, legacy ->
            (listOfNotNull(exact) + legacy).selectMembershipManga(lookupUrl, sourceIds, preferredSourceId)
        }.distinctUntilChanged()
    }

    private suspend fun legacyHitomiCandidates(sourceIds: List<Long>, galleryId: String): List<Manga> =
        database.mangaQueries
            .getHitomiLegacyCandidatesBySourceIds(
                sourceIds = sourceIds,
                galleryId = galleryId,
                mapper = MangaMapper::mapManga,
            )
            .awaitAsList()

    private fun legacyHitomiCandidatesAsFlow(sourceIds: List<Long>, galleryId: String): Flow<List<Manga>> =
        database.mangaQueries
            .getHitomiLegacyCandidatesBySourceIds(
                sourceIds = sourceIds,
                galleryId = galleryId,
                mapper = MangaMapper::mapManga,
            )
            .subscribeToList()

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

    /**
     * Sources whose alias rows one normalized Hitomi source owns: every source owns its own rows,
     * and the first delegated source also owns residual pre-delegation rows (`6910`). Lookups under
     * `OLD_SOURCE_ID` itself stay scoped to old-id rows; normalization maps it to the first
     * delegated source before it reaches here from insert/restore.
     */
    private fun aliasSourceIdsFor(sourceId: Long): List<Long> =
        if (sourceId == HitomiIdentity.delegatedSourceId(HitomiIdentity.OLD_SOURCE_ID)) {
            listOf(sourceId, HitomiIdentity.OLD_SOURCE_ID)
        } else {
            listOf(sourceId)
        }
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
            .getDuplicateCandidateKeys(id) { mangaId, remoteTitle, userTitle, remoteAuthor, userAuthor, altTitles, userAltTitles ->
                DuplicateKey(
                    id = mangaId,
                    titles = listOfNotNull(userTitle, remoteTitle),
                    authors = listOfNotNull(userAuthor, remoteAuthor),
                    altTitles = userAltTitles ?: altTitles,
                )
            }
            .awaitAsList()
    }

    override suspend fun getTrackDuplicateMangaIds(id: Long): List<Long> {
        return database.mangaQueries.getTrackDuplicateMangaIds(id).awaitAsList()
    }

    override suspend fun getSourceTrackerDuplicateMangaIds(id: Long): List<Long> {
        return database.mangaQueries.getSourceTrackerDuplicateMangaIds(id).awaitAsList()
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

    override suspend fun getIncludedLanguages(mangaId: Long): Set<String> {
        return database.included_languageQueries
            .getIncludedLanguagesByMangaId(mangaId)
            .awaitAsList()
            .toSet()
    }

    override suspend fun getIncludedLanguagesByMangaIds(mangaIds: List<Long>): Map<Long, List<String>> {
        return database.included_languageQueries
            .getIncludedLanguagesByMangaIds(mangaIds)
            .awaitAsList()
            .groupBy({ it.manga_id }, { it.language })
    }

    override fun getIncludedLanguagesAsFlow(mangaId: Long): Flow<Set<String>> {
        return database.included_languageQueries
            .getIncludedLanguagesByMangaId(mangaId)
            .subscribeToList()
            .map { it.toSet() }
    }

    override suspend fun setIncludedLanguages(mangaId: Long, includedLanguages: Set<String>) {
        database.transaction {
            val current = database.included_languageQueries
                .getIncludedLanguagesByMangaId(mangaId)
                .awaitAsList()
                .toSet()
            includedLanguages.minus(current).forEach { language ->
                database.included_languageQueries.insert(mangaId, language)
            }
            val toRemove = current.minus(includedLanguages)
            if (toRemove.isNotEmpty()) {
                database.included_languageQueries.remove(mangaId, toRemove)
            }
            // KNS --> kept in a child table like the excluded scanlators, so sync only sees a bumped manga
            if (current != includedLanguages) {
                database.mangaQueries.bumpSyncVersion(mangaId)
            }
            // KNS <--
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
            // KUN -->
            if (manga.isEmpty()) return@transactionWithResult emptyList()
            // Normalize both the source id (legacy 6910 maps to the first delegated id) and the
            // gallery URL so the stored row and the returned model match lookup/merge/restore.
            val normalized = manga.map { it to HitomiIdentity.normalizeIdentity(it.source, it.url) }
            val hitomiEntries = normalized.filter { (_, key) ->
                HitomiIdentity.isHitomiSourceId(key.first)
            }

            // Batch-check exact existence for each target source and its alias ids (the first
            // delegated source also owns residual old-id rows) through UNIQUE(source_id,
            // remote_url) instead of dumping a whole source for every entry. The query returns the
            // matching rows rather than only URLs, so a canonical residual old-id row, which the
            // partial legacy index excludes because its URL is already canonical, is promoted just
            // like a non-canonical alias row. When no exact canonical row exists under the target
            // source, promote the deterministic alias in place (keeping its id, chapters and
            // library state) so the normal conflict update below applies the fresh details to that
            // same row. Other Hitomi languages only resolve their own id.
            val existingExact = mutableSetOf<Pair<Long, String>>()
            val exactRowsBySource = mutableMapOf<Long, MutableList<Manga>>()
            // KUN -->
            // Existing exact rows by normalized identity, so an updateInfo=false insert can
            // return the stored row without running an upsert that would write nothing.
            val exactExistingByKey = mutableMapOf<Pair<Long, String>, Manga>()
            // KUN <--
            hitomiEntries
                .groupBy({ it.second.first }, { it.second.second })
                .forEach { (sourceId, urls) ->
                    val aliasSourceIds = aliasSourceIdsFor(sourceId)
                    urls.distinct().chunked(MAX_BOUND_IDS).forEach { chunk ->
                        val rows = database.mangaQueries
                            .getMangaBySourceIdsAndUrls(aliasSourceIds, chunk, MangaMapper::mapManga)
                            .awaitAsList()
                        rows.groupByTo(exactRowsBySource) { it.source }
                        // KUN -->
                        rows.forEach { row -> exactExistingByKey[row.source to row.url] = row }
                        // KUN <--
                        val exactUrls = rows
                            .filter { it.source == sourceId }
                            .mapTo(mutableSetOf()) { it.url }
                        chunk.filterTo(mutableSetOf()) { it in exactUrls }
                            .forEach { url -> existingExact += sourceId to url }
                    }
                }
            val missingKeys = hitomiEntries
                .map { (_, key) -> key }
                .filter { key -> key !in existingExact }
                .distinct()
            val legacyByKey = if (missingKeys.isEmpty()) {
                emptyMap()
            } else {
                missingKeys.mapNotNull { key ->
                    val (sourceId, remoteUrl) = key
                    val aliasSourceIds = aliasSourceIdsFor(sourceId)
                    val galleryId = HitomiUrl.hlIdFromUrl(remoteUrl)
                    val legacyRows = if (galleryId == null) {
                        emptyList()
                    } else {
                        legacyHitomiCandidates(aliasSourceIds, galleryId)
                    }
                    val exactAliasRows = aliasSourceIds.flatMap { exactRowsBySource[it].orEmpty() }
                    (legacyRows + exactAliasRows)
                        .selectLegacyHitomiRow(remoteUrl, sourceId)
                        ?.let { legacy -> key to legacy }
                }.toMap()
            }
            // KUN -->
            // Non-Hitomi rows have no legacy promotion, so an updateInfo=false insert only needs
            // their exact existing rows: batch them by source the same way and skip the upsert.
            if (!updateInfo) {
                normalized
                    .map { (_, key) -> key }
                    .filterNot { key -> HitomiIdentity.isHitomiSourceId(key.first) }
                    .groupBy({ it.first }, { it.second })
                    .forEach { (sourceId, urls) ->
                        urls.distinct().chunked(MAX_BOUND_IDS).forEach { chunk ->
                            database.mangaQueries
                                .getMangaBySourceIdsAndUrls(listOf(sourceId), chunk, MangaMapper::mapManga)
                                .awaitAsList()
                                .forEach { row ->
                                    exactExistingByKey[row.source to row.url] = row
                                }
                        }
                    }
            }
            // KUN <--
            val promoted = mutableSetOf<Triple<Long, Long, String>>()
            // KUN <--

            manga.map {
                // KUN -->
                val (sourceId, remoteUrl) = HitomiIdentity.normalizeIdentity(it.source, it.url)
                // The conflict path for updateInfo=false returns the existing row untouched, so
                // returning it here avoids even attempting the upsert (and its notifications).
                if (!updateInfo) {
                    exactExistingByKey[sourceId to remoteUrl]?.let { existing -> return@map existing }
                }
                if (HitomiIdentity.isHitomiSourceId(it.source)) {
                    legacyByKey[sourceId to remoteUrl]?.let { legacy ->
                        if (promoted.add(Triple(legacy.id, sourceId, remoteUrl))) {
                            database.mangaQueries.normalizeHitomiMangaIdentity(
                                sourceId = sourceId,
                                remoteUrl = remoteUrl,
                                mangaId = legacy.id,
                            )
                        }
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
                    remoteAltTitles = it.ogAltTitles,
                    remoteBanner = it.banner,
                    remoteLanguage = it.language,
                    remoteContentRating = it.contentRating,
                    remoteRating = it.ogRating,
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
                    // KUN -->
                    .also { row ->
                        // A duplicate key later in this batch now has an exact row to return.
                        if (!updateInfo) {
                            exactExistingByKey[sourceId to remoteUrl] = row
                        }
                    }
                // KUN <--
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
        // KNS -->
        altTitles: List<String>?,
        score: Int?,
        // KNS <--
    ) {
        updateUserInfoAll(
            listOf(
                MangaUserInfoUpdate(
                    mangaId, title, author, artist, thumbnailUrl, description, genre, status,
                    // KNS -->
                    altTitles, score,
                    // KNS <--
                ),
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
                    // KNS -->
                    userAltTitles = update.altTitles,
                    userScore = update.score?.toLong(),
                    // KNS <--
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
