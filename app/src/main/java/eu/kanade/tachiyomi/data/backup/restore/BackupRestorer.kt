package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.net.Uri
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import eu.kanade.domain.connections.service.WebhookEvent
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourceCategory
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionStoreRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.FeedRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.SavedSearchRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.SourceCategoriesRestorer
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.webhook.WebhookNotifier
import eu.kanade.tachiyomi.util.system.createFileInCacheDir
import komikun.hitomi.HitomiIdentity
import komikun.hitomi.HitomiIdentityFingerprint
import komikun.hitomi.canonicalizeHitomiBackupManga
import komikun.hitomi.coalesceHitomiBackupMangas
import komikun.hitomi.hitomiIdentityFingerprint
import komikun.titlefilter.TitleFilterPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.chunked
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.format
import kotlinx.datetime.format.char
import kotlinx.datetime.toLocalDateTime
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import java.io.File
import java.util.BitSet
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

@OptIn(ExperimentalAtomicApi::class)
@AssistedInject
class BackupRestorer(
    @Assisted private val notifier: BackupNotifier,
    @Assisted private val isSync: Boolean,
    // KUN -->
    @Assisted private val removeMissingChaptersBefore: Long?,
    // KUN <--
    private val context: Context,
    private val downloadCache: DownloadCache,
    private val categoriesRestorer: CategoriesRestorer,
    private val preferenceRestorer: PreferenceRestorer,
    private val extensionStoreRestorer: ExtensionStoreRestorer,
    private val mangaRestorer: MangaRestorer,
    private val backupDecoder: BackupDecoder,
    // KMK -->
    private val sourceManager: SourceManager,
    private val stubSourceRepository: StubSourceRepository,
    // SY -->
    private val savedSearchRestorer: SavedSearchRestorer,
    // KNS -->
    private val webhookNotifier: WebhookNotifier,
    // KNS <--
    private val feedRestorer: FeedRestorer,
    private val sourceCategoriesRestorer: SourceCategoriesRestorer,
    // SY <--
) {
    @AssistedFactory
    fun interface Factory {
        fun create(
            notifier: BackupNotifier,
            isSync: Boolean,
            // KUN -->
            removeMissingChaptersBefore: Long?,
            // KUN <--
        ): BackupRestorer
    }

    private var restoreAmount = 0
    private val restoreProgress = AtomicInt(0)
    private val errors = CopyOnWriteArrayList<Pair<Instant, String>>()

    init {
        // SY -->
        mangaRestorer.isSync = isSync
        categoriesRestorer.isSync = isSync
        // KUN -->
        // This fork injects the restorers directly and reconfigures them per run instead of
        // building them from assisted factories, so the source-category restorer follows that shape.
        sourceCategoriesRestorer.isSync = isSync
        // KUN <--
        // SY <--
        // KUN -->
        mangaRestorer.removeMissingChaptersBefore = removeMissingChaptersBefore
        // KUN <--
    }

    /**
     * Mapping of source ID to source name from backup data
     */
    private var sourceMapping: Map<Long, String> = emptyMap()

    // KUN -->
    private var replacesMangaCategories = false
    private var savedSearchOrderComplete = true
    // KUN <--

    suspend fun restore(
        uri: Uri,
        options: RestoreOptions,
        // KUN -->
        replacesMangaCategories: Boolean = false,
        savedSearchOrderComplete: Boolean = true,
        // KUN <--
        // KNS --> a sync passes when it began: uploading and the server's merge are most of its time
        startedAt: Long? = null,
        // KNS <--
    ) {
        // KUN -->
        this.replacesMangaCategories = restoreReplacesMangaCategories(isSync, options, replacesMangaCategories)
        this.savedSearchOrderComplete = savedSearchOrderComplete
        // KUN <--
        val startTime = TimeSource.Monotonic.markNow()

        restoreFromFile(uri, options)

        // Invalidate download cache to ensure UI reflects any restored downloads
        if (options.libraryEntries) {
            try {
                downloadCache.invalidateCache()
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Failed to invalidate download cache after restore" }
            }
        }

        // KNS --> a sync's start was measured by the clock, as it also counts what came before this worker
        val duration = startedAt?.let { (System.currentTimeMillis() - it).coerceAtLeast(0).milliseconds }
            ?: startTime.elapsedNow()
        // KNS <--

        val logFile = writeErrorLog()

        notifier.showRestoreComplete(
            duration,
            errors.size,
            logFile.parent,
            logFile.name,
            isSync,
        )
        // KNS -->
        if (!isSync) webhookNotifier.notify(WebhookEvent.BACKUP_RESTORED)
        // KNS <--
    }

    private suspend fun restoreFromFile(uri: Uri, options: RestoreOptions) {
        // KUN -->
        // Count Hitomi duplicates in the same pass so the progress denominator is the coalesced
        // entry total from the very first report, not only after the Hitomi chunk has been merged.
        val metadata = backupDecoder.decodeRestoreMetadata(uri)
        val entryCount = metadata.entryCount
        val backup = metadata.backup
        // KUN <--

        // Store source mapping for error messages
        val backupMaps = backup.backupSources
        sourceMapping = backupMaps.associate { it.sourceId to it.name }

        if (options.libraryEntries) {
            restoreSourceNames(backupMaps)
            // KUN -->
            restoreAmount += entryCount - metadata.hitomiDuplicates
            // KUN <--
        }
        if (options.categories) {
            restoreAmount += 1
        }
        // SY -->
        if (options.savedSearchesFeeds) {
            restoreAmount += 1
        }
        if (options.sourceCategories) {
            restoreAmount += 1
        }
        // SY <--
        if (options.appSettings) {
            restoreAmount += 1
        }
        if (options.extensionStores) {
            restoreAmount += backup.backupExtensionStores.size
        }
        if (options.sourceSettings) {
            restoreAmount += 1
        }

        coroutineScope {
            // SY -->
            // Manga restore resolves categories by name, so it must not race the
            // category restore — a delta carrying a new category and a manga in it
            // would silently skip the assignment.
            val categoriesRestoreJob = if (options.categories) {
                launch { restoreCategories(backup.backupCategories) }
            } else {
                null
            }
            // SY <--
            // SY -->
            if (options.savedSearchesFeeds) {
                restoreSavedSearches(
                    backup.backupSavedSearches,
                    // KMK -->
                    backup.backupFeeds,
                    // KMK <--
                )
            }
            if (options.sourceCategories) {
                restoreSourceCategories(backup.backupSourceCategories)
            }
            // SY <--
            if (options.appSettings) {
                restoreAppPreferences(
                    // KUN -->
                    // Per-source title filters are restored by the source settings job below.
                    backup.backupPreferences.filterNot { TitleFilterPreferences.isPerSourcePreferenceKey(it.key) },
                    // KUN <--
                    backup.backupCategories.takeIf { options.categories },
                    categoriesRestoreJob,
                    // KUN -->
                    options,
                    // KUN <--
                )
            }
            if (options.sourceSettings) {
                // KUN -->
                restoreSourcePreferences(backup.backupSourcePreferences, backup.backupPreferences)
                // KUN <--
            }
            if (options.libraryEntries) {
                // SY -->
                // KUN -->
                restoreManga(
                    uri = uri,
                    backupCategories = if (options.categories) backup.backupCategories else emptyList(),
                    restoreCategories = options.categories,
                    restoreTracking = options.tracking,
                    restoreHistory = options.history,
                    restoreCustomInfo = options.customInfo,
                    categoriesRestoreJob = categoriesRestoreJob,
                    duplicateHitomiFingerprints = metadata.hitomiDuplicateFingerprints,
                    // Tests/older decoders that only provide the duplicate count still coalesce by
                    // falling back to buffering every Hitomi entry; the real decoder always names
                    // the duplicate identities so unique entries stream.
                    bufferAllHitomi = metadata.hitomiDuplicates > 0 &&
                        metadata.hitomiDuplicateFingerprints.isEmpty(),
                )
                // KUN <--
                // SY <--
            }
            if (options.extensionStores) {
                restoreExtensionStores(backup.backupExtensionStores)
            }

            // TODO: optionally trigger online library + tracker update
        }
    }

    // Without a stub, a source that isn't installed has no name for the next backup to write
    private suspend fun restoreSourceNames(backupSources: List<BackupSource>) {
        backupSources
            .filter { it.name.isNotBlank() }
            .filter {
                sourceManager.get(it.sourceId) == null && stubSourceRepository.getStubSource(it.sourceId) == null
            }
            .forEach { stubSourceRepository.upsertStubSource(it.sourceId, language = it.language, name = it.name) }
    }

    context(scope: CoroutineScope)
    private /* KMK --> */suspend /* KMK <-- */ fun restoreCategories(backupCategories: List<BackupCategory>) {
        scope.ensureActive()
        categoriesRestorer(backupCategories)

        val progress = restoreProgress.incrementAndFetch()
        with(notifier) {
            showRestoreProgress(
                context.stringResource(MR.strings.categories),
                progress,
                restoreAmount,
                isSync,
            )
                // KMK -->
                .show(Notifications.ID_RESTORE_PROGRESS)
            // KMK <--
        }
    }

    // SY -->
    private fun CoroutineScope.restoreSavedSearches(
        backupSavedSearches: List<BackupSavedSearch>,
        // KMK -->
        backupFeeds: List<BackupFeed>,
        // KMK <--
    ) = launch {
        ensureActive()
        // KUN -->
        savedSearchRestorer.restoreSavedSearches(backupSavedSearches, orderIsComplete = savedSearchOrderComplete)
        // KUN <--
        // KMK -->
        feedRestorer.restoreFeeds(backupFeeds)
        // KMK <--

        val progress = restoreProgress.incrementAndFetch()
        with(notifier) {
            showRestoreProgress(
                context.stringResource(KMR.strings.saved_searches_feeds),
                progress,
                restoreAmount,
                isSync,
            )
                // KMK -->
                .show(Notifications.ID_RESTORE_PROGRESS)
            // KMK <--
        }
    }
    // SY <--

    // SY -->
    private fun CoroutineScope.restoreSourceCategories(backupSourceCategories: List<BackupSourceCategory>) = launch {
        ensureActive()
        sourceCategoriesRestorer(backupSourceCategories)

        val progress = restoreProgress.incrementAndFetch()
        notifier.showRestoreProgress(
            context.stringResource(SYMR.strings.source_categories),
            progress,
            restoreAmount,
            isSync,
        )
    }
    // SY <--

    private fun CoroutineScope.restoreManga(
        uri: Uri,
        backupCategories: List<BackupCategory>,
        // KUN -->
        restoreCategories: Boolean,
        restoreTracking: Boolean,
        restoreHistory: Boolean,
        restoreCustomInfo: Boolean,
        duplicateHitomiFingerprints: Set<HitomiIdentityFingerprint>,
        bufferAllHitomi: Boolean,
        // KUN <--
        // SY -->
        categoriesRestoreJob: Job? = null,
        // SY <--
    ) = launch {
        // SY -->
        categoriesRestoreJob?.join()
        // SY <--

        // New entries go first, and a merged entry goes last because it resolves its references
        // KUN -->
        // against entries that must already be in the database. Only Hitomi entries whose
        // identity actually has duplicates are buffered for cross-chunk coalescing; every other
        // entry (including unique Hitomi entries, canonicalized immediately) streams through the
        // original three-pass order without materializing the whole library in memory. A
        // canonical/legacy Hitomi duplicate split across chunks is merged before chunking, and the
        // complete chapter list flag ensures a stale duplicate cannot resurrect a tombstoned chapter.
        // KUN <--
        val isExisting = mangaRestorer.getExistingMatcher()
        val existingIndices = BitSet()
        val deferredIndices = BitSet()
        // KUN -->
        val completeChapterList = removeMissingChaptersBefore != null
        val duplicateHitomiEntries = mutableListOf<BackupManga>()
        val backupMangas = flow {
            suspend fun emitHitomiOrStream(manga: BackupManga) {
                if (!HitomiIdentity.isHitomiSourceId(manga.source)) {
                    emit(manga)
                    return
                }
                val needsCoalescing = bufferAllHitomi ||
                    hitomiIdentityFingerprint(manga.source, manga.url) in duplicateHitomiFingerprints
                if (needsCoalescing) {
                    duplicateHitomiEntries += manga
                } else {
                    // Unique identity: canonicalize via the singleton fast path and emit now.
                    emit(canonicalizeHitomiBackupManga(manga))
                }
            }
            backupDecoder.decodeEntries(uri).withIndex().collect { (index, manga) ->
                val existing = isExisting(manga)
                val deferred = mangaRestorer.isDeferred(manga)
                when {
                    deferred -> deferredIndices.set(index)
                    existing -> existingIndices.set(index)
                    else -> emitHitomiOrStream(manga)
                }
            }
            backupDecoder.decodeEntries(uri, existingIndices::get).collect { manga ->
                emitHitomiOrStream(manga)
            }
            if (duplicateHitomiEntries.isNotEmpty()) {
                val coalesced = coalesceHitomiBackupMangas(
                    duplicateHitomiEntries,
                    completeChapterList = completeChapterList,
                )
                // The duplicate count was already applied to `restoreAmount` from the metadata
                // pass, so the denominator is correct before this chunk is emitted.
                coalesced.forEach { emit(it) }
                duplicateHitomiEntries.clear()
            }
            backupDecoder.decodeEntries(uri, deferredIndices::get).collect { emit(it) }
        }
        // KUN <--

        backupMangas
            .chunked(100)
            // KUN -->
            .collect { chunk ->
                // KUN <--
                val restoredAsBatch = try {
                    ensureActive()
                    // KUN -->
                    mangaRestorer.restore(
                        chunk,
                        backupCategories,
                        restoreCategories,
                        restoreTracking,
                        restoreHistory,
                        restoreCustomInfo,
                        replacesCategories = replacesMangaCategories,
                    )
                    // KUN <--
                    true
                } catch (e: Exception) {
                    ensureActive()
                    logcat(LogPriority.WARN, e) { "Batch restore failed, retrying entry by entry" }
                    false
                }

                if (restoredAsBatch) {
                    restoreProgress.addAndFetch(chunk.size)
                } else {
                    chunk.forEach {
                        ensureActive()

                        try {
                            // KUN -->
                            mangaRestorer.restore(
                                listOf(it),
                                backupCategories,
                                restoreCategories,
                                restoreTracking,
                                restoreHistory,
                                restoreCustomInfo,
                                replacesCategories = replacesMangaCategories,
                            )
                            // KUN <--
                        } catch (e: Exception) {
                            ensureActive()
                            val sourceName = sourceMapping[it.source] ?: it.source.toString()
                            errors.add(Clock.System.now() to "${it.title} [$sourceName]: ${e.message}")
                        }

                        restoreProgress.incrementAndFetch()
                    }
                }
                with(notifier) {
                    showRestoreProgress(chunk.last().title, restoreProgress.load(), restoreAmount, isSync)
                        // KMK -->
                        .show(Notifications.ID_RESTORE_PROGRESS)
                    // KMK <--
                }
            }
    }

    private fun CoroutineScope.restoreAppPreferences(
        preferences: List<BackupPreference>,
        categories: List<BackupCategory>?,
        categoriesRestoreJob: Job?,
        // KUN -->
        options: RestoreOptions,
        // KUN <--
    ) = launch {
        ensureActive()
        categoriesRestoreJob?.join()
        preferenceRestorer.restoreApp(
            preferences,
            categories,
            // KUN -->
            options,
            // KUN <--
        )

        val progress = restoreProgress.incrementAndFetch()
        with(notifier) {
            showRestoreProgress(
                context.stringResource(MR.strings.app_settings),
                progress,
                restoreAmount,
                isSync,
            )
                // KMK -->
                .show(Notifications.ID_RESTORE_PROGRESS)
            // KMK <--
        }
    }

    private fun CoroutineScope.restoreSourcePreferences(
        preferences: List<BackupSourcePreferences>,
        // KUN -->
        appPreferences: List<BackupPreference>,
        // KUN <--
    ) = launch {
        ensureActive()
        preferenceRestorer.restoreSource(preferences)
        // KUN -->
        // Per-source title filters live in the app preference store but belong to this section.
        preferenceRestorer.restoreSourceTitleFilters(
            appPreferences.filter { TitleFilterPreferences.isPerSourcePreferenceKey(it.key) },
        )
        // KUN <--

        val progress = restoreProgress.incrementAndFetch()
        with(notifier) {
            showRestoreProgress(
                context.stringResource(MR.strings.source_settings),
                progress,
                restoreAmount,
                isSync,
            )
                // KMK -->
                .show(Notifications.ID_RESTORE_PROGRESS)
            // KMK <--
        }
    }

    private fun CoroutineScope.restoreExtensionStores(
        backupExtensionStores: List<BackupExtensionStore>,
    ) = launch {
        backupExtensionStores
            .chunked(100)
            .forEach { chunk ->
                chunk.forEach {
                    ensureActive()

                    try {
                        extensionStoreRestorer(it)
                    } catch (e: Exception) {
                        errors.add(Clock.System.now() to "Error adding extension store: ${it.name} : ${e.message}")
                    }

                    restoreProgress.incrementAndFetch()
                }
                with(notifier) {
                    showRestoreProgress(
                        context.stringResource(MR.strings.extensionStores),
                        restoreProgress.load(),
                        restoreAmount,
                        isSync,
                    )
                        // KMK -->
                        .show(Notifications.ID_RESTORE_PROGRESS)
                    // KMK <--
                }
            }
    }

    private fun writeErrorLog(): File {
        try {
            if (errors.isNotEmpty()) {
                val file = context.createFileInCacheDir("komikku_restore_error.txt")
                val timeZone = TimeZoneContext.System.currentTimeZone()

                file.bufferedWriter().use { out ->
                    errors.forEach { (time, message) ->
                        val date = time.toLocalDateTime(timeZone).format(ERROR_DATE_FORMAT)
                        out.write("[$date] $message\n")
                    }
                }
                return file
            }
        } catch (_: Exception) {
            // Empty
        }
        return File("")
    }
}

// KUN -->
internal fun restoreReplacesMangaCategories(isSync: Boolean, options: RestoreOptions, requested: Boolean): Boolean =
    isSync && options.categories && requested
// KUN <--

private val ERROR_DATE_FORMAT = LocalDateTime.Format {
    date(LocalDate.Formats.ISO)
    char(' ')
    hour()
    char(':')
    minute()
    char(':')
    second()
    char('.')
    secondFraction(3)
}
