package eu.kanade.tachiyomi.data.library

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.zacsweers.metro.Inject
import eu.kanade.domain.chapter.interactor.GetLibraryUnreadCounts
import eu.kanade.domain.connections.service.WebhookEvent
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.track.model.toDbTrack
import eu.kanade.domain.track.model.toDomainTrack
import eu.kanade.tachiyomi.data.LibraryUpdateStatus
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.job.BackupLibraryUpdateGate
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.data.track.TrackStatus
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.webhook.WebhookNotifier
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import eu.kanade.tachiyomi.util.system.isConnectedToWifi
import eu.kanade.tachiyomi.util.system.isRunning
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import exh.log.xLogE
import exh.md.utils.FollowStatus
import exh.md.utils.MdUtil
import exh.metadata.metadata.syMetadata
import exh.metadata.metadata.withSyMetadata
import exh.source.LIBRARY_UPDATE_EXCLUDED_SOURCES
import exh.source.MERGED_SOURCE_ID
import exh.source.mangaDexSourceIds
import exh.util.WorkerUtil
import exh.util.nullIfBlank
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.app.di.appGraph
import mihon.core.metro.metroGraph
import mihon.domain.chapter.interactor.FilterChaptersForDownload
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.category.service.CategoryUpdateSchedule
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.model.GroupLibraryMode
import tachiyomi.domain.library.model.LibraryGroup
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_CHARGING
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_NETWORK_NOT_METERED
import tachiyomi.domain.library.service.LibraryPreferences.Companion.DEVICE_ONLY_ON_WIFI
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_HAS_UNREAD
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_COMPLETED
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_READ
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_OUTSIDE_RELEASE_PERIOD
import tachiyomi.domain.libraryUpdateError.interactor.DeleteLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.interactor.InsertLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateError
import tachiyomi.domain.libraryUpdateErrorMessage.interactor.InsertLibraryUpdateErrorMessages
import tachiyomi.domain.libraryUpdateErrorMessage.model.LibraryUpdateErrorMessage
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.GetMergedMangaForDownloading
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaStatus
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.model.SourceNotInstalledException
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.UpsertTrack
import tachiyomi.i18n.MR
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.time.Clock
import kotlin.time.Instant

@OptIn(ExperimentalAtomicApi::class)
class LibraryUpdateWorker(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject private lateinit var sourceManager: SourceManager

    @Inject private lateinit var libraryPreferences: LibraryPreferences

    @Inject private lateinit var downloadManager: DownloadManager

    @Inject private lateinit var getLibraryUnreadCounts: GetLibraryUnreadCounts

    @Inject private lateinit var getLibraryManga: GetLibraryManga

    @Inject private lateinit var getManga: GetManga

    @Inject private lateinit var fetchInterval: FetchInterval

    @Inject private lateinit var filterChaptersForDownload: FilterChaptersForDownload

    @Inject private lateinit var updateMangaFromRemote: UpdateMangaFromRemote

    @Inject private lateinit var notifier: LibraryUpdateNotifier

    // SY -->
    @Inject private lateinit var updateManga: UpdateManga

    @Inject private lateinit var getFavorites: GetFavorites

    @Inject private lateinit var mangaRepository: MangaRepository

    @Inject private lateinit var networkToLocalManga: NetworkToLocalManga

    @Inject private lateinit var getMergedMangaForDownloading: GetMergedMangaForDownloading

    @Inject private lateinit var getTracks: GetTracks

    @Inject private lateinit var upsertTrack: UpsertTrack

    @Inject private lateinit var trackerManager: TrackerManager
    private val mdList get() = trackerManager.mdList

    @Inject private lateinit var sourcePreferences: SourcePreferences
    // SY <--

    // KMK -->
    @Inject private lateinit var libraryUpdateStatus: LibraryUpdateStatus

    @Inject private lateinit var deleteLibraryUpdateErrors: DeleteLibraryUpdateErrors

    @Inject private lateinit var insertLibraryUpdateErrors: InsertLibraryUpdateErrors

    @Inject private lateinit var insertLibraryUpdateErrorMessages: InsertLibraryUpdateErrorMessages

    @Inject private lateinit var chapterRepository: ChapterRepository
    // KMK <--

    private var mangaToUpdate: List<LibraryManga> = mutableListOf()

    // KNS -->
    @Inject private lateinit var getCategories: GetCategories

    @Inject private lateinit var webhookNotifier: WebhookNotifier

    @Inject private lateinit var syncPreferences: SyncPreferences

    /** Interval categories this scheduled run updates; their last-run time is saved once it completes. */
    private var dueIntervalCategories: Set<Long> = emptySet()
    // KNS <--

    // KNS -->
    // Never alongside a backup creation: wait for it to finish
    override suspend fun doWork(): Result = BackupLibraryUpdateGate.withExclusiveAccess { updateLibrary() }
    // KNS <--

    private suspend fun updateLibrary(): Result {
        graph.inject(this)

        if (tags.contains(WORK_NAME_AUTO)) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                val restrictions = libraryPreferences.autoUpdateDeviceRestrictions.get()
                if ((DEVICE_ONLY_ON_WIFI in restrictions) && !context.isConnectedToWifi()) {
                    return Result.retry()
                }
            }

            // Find a running manual worker. If exists, try again later
            if (context.workManager.isRunning(WORK_NAME_MANUAL)) {
                return Result.retry()
            }
        }

        // KMK -->
        libraryUpdateStatus.start()
        // KNS --> Adapt upstream's preflight cleanup to category scheduling and webhook work.
        return try {
            deleteLibraryUpdateErrors.cleanUnrelevantMangaErrors()
            try {
                setForegroundSafely()
            } catch (e: Exception) {
                // KUN -->
                // Only cancelling the worker propagates; a CancellationException thrown while the worker
                // is still active is logged and skipped like any other foreground failure.
                currentCoroutineContext().ensureActive()
                // KUN <--
                logcat(LogPriority.ERROR, e) { "Library update could not switch to foreground; continuing in background" }
            }

            val target = inputData.getString(KEY_TARGET)?.let { Target.valueOf(it) } ?: Target.CHAPTERS
            if (target == Target.CHAPTERS) {
                libraryPreferences.lastUpdatedTimestamp.set(Clock.System.now().toEpochMilliseconds())
            }

            val categoryId = inputData.getLong(KEY_CATEGORY, -1L)
            // SY -->
            val group = inputData.getInt(KEY_GROUP, LibraryGroup.BY_DEFAULT)
            val groupExtra = inputData.getString(KEY_GROUP_EXTRA)
            // SY <--
            addMangaToQueue(categoryId, group, groupExtra)

            withContext(Dispatchers.IO) {
                try {
                    when (target) {
                        Target.CHAPTERS -> {
                            // KNS --> Saving these for every entry rewrites the whole settings file each time
                            syncPreferences.deferLibraryUpdateWrites(libraryPreferences.newUpdatesCount) {
                                updateChapterList()
                            }
                            // KNS <--
                            recordCategoryRuns()
                            webhookNotifier.notify(WebhookEvent.LIBRARY_UPDATE)
                        }
                        // SY -->
                        Target.SYNC_FOLLOWS -> syncFollows()
                        Target.PUSH_FAVORITES -> pushFavorites()
                        // SY <--
                    }
                    Result.success()
                } catch (e: CancellationException) {
                    // Keep the existing processing-phase cancellation result.
                    Result.success()
                } catch (e: Exception) {
                    // KUN -->
                    // Assume success only when this worker was actually cancelled; a CancellationException
                    // an extension throws while active fails the run like any other error.
                    if (isLibraryUpdateCancellation(e, currentCoroutineContext().isActive)) {
                        Result.success()
                    } else {
                        logcat(LogPriority.ERROR, e)
                        Result.failure()
                    }
                    // KUN <--
                }
            }
        } catch (e: CancellationException) {
            // Cancellation before the queue exists must remain a cancelled work item.
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            Result.failure()
        } finally {
            notifier.cancelProgressNotification()
            libraryUpdateStatus.stop()
        }
        // KNS <--
        // KMK <--
    }

    // KNS -->
    /** Saves the run time of the interval categories this completed scheduled run updated. */
    private fun recordCategoryRuns() {
        if (dueIntervalCategories.isEmpty()) return
        val now = Clock.System.now()
        val pref = libraryPreferences.categoryUpdateLastRun
        val lastRun = CategoryUpdateSchedule.decodeLastRun(pref.get()) + dueIntervalCategories.associateWith { now }
        pref.set(CategoryUpdateSchedule.encodeLastRun(lastRun))
    }
    // KNS <--

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_LIBRARY_PROGRESS,
            notifier.progressNotificationBuilder.build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    /**
     * Adds list of manga to be updated.
     *
     * @param categoryId the ID of the category to update, or -1 if no category specified.
     */
    private suspend fun addMangaToQueue(categoryId: Long, group: Int, groupExtra: String?) {
        val libraryManga = getLibraryManga.await()
        // SY -->
        val groupLibraryUpdateType = libraryPreferences.groupLibraryUpdateType.get()
        // SY <--
        // KNS -->
        val unreadCounts = getLibraryUnreadCounts.await(libraryManga)
        // KNS <--

        // KMK -->
        // Check if specific manga IDs are provided for targeted update
        val targetMangaIds = inputData.getLongArray(KEY_MANGA_IDS)?.toSet()
        if (targetMangaIds != null) {
            // Filter to only the specified manga IDs
            mangaToUpdate = libraryManga
                .filter {
                    it.manga.id in targetMangaIds &&
                        when {
                            // Apply update restrictions even for targeted updates
                            it.manga.updateStrategy == UpdateStrategy.ONLY_FETCH_ONCE && it.totalChapters > 0L -> false
                            // Skip other restrictions for targeted updates to allow forced refresh
                            else -> true
                        }
                }

            notifier.showQueueSizeWarningNotificationIfNeeded(mangaToUpdate)
            return
        }
        // KMK <--

        // KNS -->
        val categories = getCategories.await()
        val categoriesById = categories.associateBy(Category::id)
        // KNS <--
        val listToUpdate = if (categoryId != -1L) {
            // KNS --> a category refresh covers its subcategories too
            val scope = CategoryUpdateSchedule.refreshScope(categoryId, categories)
            libraryManga.filter { manga -> manga.categories.any { it in scope } }
            // KNS <--
            // SY -->
        } else if (
            group == LibraryGroup.BY_DEFAULT ||
            groupLibraryUpdateType == GroupLibraryMode.GLOBAL ||
            (groupLibraryUpdateType == GroupLibraryMode.ALL_BUT_UNGROUPED && group == LibraryGroup.UNGROUPED)
        ) {
            // SY <--
            val includedCategories = libraryPreferences.updateCategories.get().map { it.toLong() }.toSet()
            val excludedCategories = libraryPreferences.updateCategoriesExclude.get().map { it.toLong() }.toSet()

            libraryManga.filter {
                val included = includedCategories.isEmpty() || it.categories.intersect(includedCategories).isNotEmpty()
                val excluded = it.categories.intersect(excludedCategories).isNotEmpty()
                included && !excluded
            }
            // SY -->
        } else {
            when (group) {
                LibraryGroup.BY_TRACK_STATUS -> {
                    val trackingExtra = groupExtra?.toIntOrNull() ?: -1
                    val tracks = getTracks.await().groupBy { it.mangaId }

                    libraryManga.filter { (manga) ->
                        val status = tracks[manga.id]?.firstNotNullOfOrNull { track ->
                            TrackStatus.parseTrackerStatus(trackerManager, track.trackerId, track.status)
                        } ?: TrackStatus.OTHER
                        status.int == trackingExtra
                    }
                }

                LibraryGroup.BY_SOURCE -> {
                    val sourceExtra = groupExtra?.nullIfBlank()?.toIntOrNull()
                    val source = libraryManga.map { it.manga.source }
                        .distinct()
                        .sorted()
                        .getOrNull(sourceExtra ?: -1)

                    if (source != null) libraryManga.filter { it.manga.source == source } else emptyList()
                }

                LibraryGroup.BY_STATUS -> {
                    val statusExtra = groupExtra?.toLongOrNull() ?: -1
                    libraryManga.filter {
                        it.manga.status.code.toLong() == statusExtra
                    }
                }

                LibraryGroup.UNGROUPED -> libraryManga
                else -> libraryManga
            }
            // SY <--
        }

        val restrictions = libraryPreferences.autoUpdateMangaRestrictions.get()
        val skippedUpdates = mutableListOf<Pair<Manga, String?>>()
        val timeZone = TimeZone.currentSystemDefault()
        val fetchWindowUpperBound = fetchInterval.getWindow(
            Clock.System.now().toLocalDateTime(timeZone).date,
            timeZone,
        ).endInclusive

        // KNS --> scheduled runs follow category update intervals; manual refreshes do not
        val isScheduledRun = tags.contains(WORK_NAME_AUTO)
        val now = Clock.System.now()
        val due = if (isScheduledRun) {
            CategoryUpdateSchedule.dueIntervalCategories(
                categories,
                CategoryUpdateSchedule.decodeLastRun(libraryPreferences.categoryUpdateLastRun.get()),
                now,
            )
        } else {
            emptySet()
        }
        dueIntervalCategories = due

        // Sources the user excluded from library updates, by name (the previous personal fork's setting)
        val excludedSourceIds = LibraryUpdateSourceExclusion.excludedIds(
            listToUpdate.mapTo(mutableSetOf()) { it.manga.source },
            libraryPreferences.updateSourcesExclude.get(),
        ) { sourceManager.getOrStub(it).name }
        // KNS <--

        mangaToUpdate = listToUpdate
            // SY -->
            .distinctBy { it.manga.id }
            // SY <--
            // KNS -->
            .filter { !isScheduledRun || CategoryUpdateSchedule.isMangaDue(it.categories, categoriesById, due) }
            .filter { it.manga.source !in excludedSourceIds }
            // KNS <--
            .filter {
                when {
                    it.manga.updateStrategy == UpdateStrategy.ONLY_FETCH_ONCE && it.totalChapters > 0L -> {
                        skippedUpdates.add(
                            it.manga to
                                context.stringResource(MR.strings.skipped_reason_not_always_update),
                        )
                        false
                    }

                    MANGA_NON_COMPLETED in restrictions && it.manga.status == MangaStatus.Completed -> {
                        skippedUpdates.add(it.manga to context.stringResource(MR.strings.skipped_reason_completed))
                        false
                    }

                    MANGA_HAS_UNREAD in restrictions && unreadCounts.getValue(it.id) != 0L -> {
                        skippedUpdates.add(it.manga to context.stringResource(MR.strings.skipped_reason_not_caught_up))
                        false
                    }

                    MANGA_NON_READ in restrictions && it.totalChapters > 0L && !it.hasStarted -> {
                        skippedUpdates.add(it.manga to context.stringResource(MR.strings.skipped_reason_not_started))
                        false
                    }

                    MANGA_OUTSIDE_RELEASE_PERIOD in restrictions &&
                        it.manga.nextUpdate.let { next -> next != null && next > fetchWindowUpperBound } -> {
                        skippedUpdates.add(
                            it.manga to
                                context.stringResource(MR.strings.skipped_reason_not_in_release_period),
                        )
                        false
                    }

                    else -> true
                }
            }
            .sortedWith(
                compareByDescending<LibraryManga> {
                    // Prefer manga updating today
                    it.manga.nextUpdate.let { next -> next != null && next <= fetchWindowUpperBound }
                }.thenByDescending {
                    // Prefer manga the user has started
                    it.lastRead != null
                }.thenByDescending {
                    // Prefer manga that the user has most recently read
                    it.lastRead
                }.thenByDescending {
                    // Default sorting
                    it.manga.title
                },
            )

        notifier.showQueueSizeWarningNotificationIfNeeded(mangaToUpdate)

        if (skippedUpdates.isNotEmpty()) {
            // TODO: surface skipped reasons to user?
            logcat {
                skippedUpdates
                    .groupBy { it.second }
                    .map { (reason, entries) ->
                        "$reason: [${entries.map { it.first.title }.sorted().joinToString()}]"
                    }
                    .joinToString()
            }
        }
    }

    /**
     * Method that updates manga in [mangaToUpdate]. It's called in a background thread, so it's safe
     * to do heavy operations or network calls here.
     * For each manga it calls [updateManga] and updates the notification showing the current
     * progress.
     *
     * @return an observable delivering the progress of each update.
     */
    private suspend fun updateChapterList() {
        // KNS -->
        val semaphore = Semaphore(
            libraryPreferences.libraryUpdateParallelSlots.get().coerceIn(1, LibraryPreferences.MAX_PARALLEL_SLOTS),
        )
        // KNS <--
        val progressCount = AtomicInt(0)
        val currentlyUpdatingManga = CopyOnWriteArrayList<Manga>()
        val newUpdates = CopyOnWriteArrayList<Pair<Manga, Array<Chapter>>>()
        val failedUpdates = CopyOnWriteArrayList<Pair<Manga, String?>>()
        val hasDownloads = AtomicBoolean(false)
        // SY -->
        val mdlistLogged = mdList.isLoggedIn
        // SY <--

        val timeZone = TimeZone.currentSystemDefault()
        val fetchWindow = fetchInterval.getWindow(Clock.System.now().toLocalDateTime(timeZone).date, timeZone)
        val updateDetails = libraryPreferences.autoUpdateMetadata.get()

        coroutineScope {
            mangaToUpdate.groupBy { it.manga.source }
                // SY -->
                .filterNot { it.key in LIBRARY_UPDATE_EXCLUDED_SOURCES }
                // SY <--
                .values
                .sortedByDescending { it.size }
                .map { mangaInSource ->
                    async {
                        semaphore.withPermit {
                            if (
                                mdlistLogged &&
                                mangaInSource.firstOrNull()
                                    ?.let { it.manga.source in mangaDexSourceIds } == true
                            ) {
                                launch {
                                    mangaInSource.forEach { (manga) ->
                                        try {
                                            val tracks = getTracks.await(manga.id)
                                            if (tracks.isEmpty() ||
                                                tracks.none { it.trackerId == TrackerManager.MDLIST }
                                            ) {
                                                val track = mdList.createInitialTracker(manga)
                                                upsertTrack.await(mdList.refresh(track).toDomainTrack(false)!!)
                                            }
                                        } catch (e: Exception) {
                                            // KUN -->
                                            // Only this coroutine's own cancellation stops the loop; a
                                            // CancellationException the tracker/extension throws while the
                                            // coroutine is still active is logged like any other failure.
                                            currentCoroutineContext().ensureActive()
                                            // KUN <--
                                            xLogE("Error adding initial track for ${manga.title}", e)
                                        }
                                    }
                                }
                            }
                            mangaInSource.forEach { libraryManga ->
                                val manga = libraryManga.manga
                                ensureActive()

                                // Don't continue to update if manga is not in library
                                if (getManga.await(manga.id)?.favorite != true) {
                                    return@forEach
                                }

                                withUpdateNotification(
                                    currentlyUpdatingManga,
                                    progressCount,
                                    manga,
                                ) {
                                    try {
                                        val newChapters = updateManga(manga, updateDetails, fetchWindow)
                                            .sortedByDescending { it.sourceOrder }

                                        if (newChapters.isNotEmpty()) {
                                            val chaptersToDownload = filterChaptersForDownload.await(manga, newChapters)

                                            if (chaptersToDownload.isNotEmpty()) {
                                                downloadChapters(manga, chaptersToDownload)
                                                hasDownloads.store(true)
                                            }

                                            val now = Clock.System.now()
                                            val readableChapters = newChapters
                                                .filterNot { it.contentAccess.isLockedAt(now) }

                                            // Sources update concurrently, and getAndSet is a separate read and write
                                            synchronized(libraryPreferences.newUpdatesCount) {
                                                libraryPreferences.newUpdatesCount.getAndSet {
                                                    it +
                                                        readableChapters.size
                                                }
                                            }

                                            if (readableChapters.isNotEmpty()) {
                                                newUpdates.add(manga to readableChapters.toTypedArray())
                                            }
                                        }
                                        clearErrorFromDB(mangaId = manga.id)
                                    } catch (e: Throwable) {
                                        // KUN -->
                                        // Genuine cancellation propagates; an extension's CancellationException
                                        // while active is recorded as this title's failure like any other error.
                                        currentCoroutineContext().ensureActive()
                                        // KUN <--
                                        val errorMessage = when (e) {
                                            is NoChaptersException ->
                                                context.stringResource(MR.strings.no_chapters_error)
                                            // failedUpdates will already have the source,
                                            // don't need to copy it into the message
                                            is SourceNotInstalledException -> context.stringResource(
                                                MR.strings.loader_not_implemented_error,
                                            )

                                            else -> e.message
                                        }
                                        writeErrorToDB(manga to errorMessage)
                                        failedUpdates.add(manga to errorMessage)
                                    }
                                }
                            }
                        }
                    }
                }
                .awaitAll()
        }

        notifier.cancelProgressNotification()

        if (newUpdates.isNotEmpty()) {
            notifier.showUpdateNotifications(newUpdates)
            if (hasDownloads.load()) {
                downloadManager.startDownloads()
            }
        }

        if (failedUpdates.isNotEmpty()) {
            notifier.showUpdateErrorNotification(
                failedUpdates.size,
            )
        }
    }

    private suspend fun downloadChapters(manga: Manga, chapters: List<Chapter>) {
        // We don't want to start downloading while the library is updating, because websites
        // may don't like it and they could ban the user.
        // SY -->
        if (manga.source == MERGED_SOURCE_ID) {
            val downloadingManga = getMergedMangaForDownloading.await(manga.id)
                .associateBy { it.id }
            chapters.groupBy { it.mangaId }
                .forEach {
                    downloadManager.downloadChapters(
                        downloadingManga[it.key] ?: return@forEach,
                        it.value,
                        false,
                    )
                }

            return
        }
        // SY <--
        downloadManager.downloadChapters(manga, chapters, false)
    }

    /**
     * Updates the chapters for the given manga and adds them to the database.
     *
     * @param manga the manga to update.
     * @return a pair of the inserted and removed chapters.
     */
    private suspend fun updateManga(
        manga: Manga,
        updateDetails: Boolean,
        fetchWindow: ClosedRange<Instant>,
    ): List<Chapter> {
        val source = sourceManager.getOrStub(manga.source)

        val update = updateMangaFromRemote(
            source = source,
            manga = manga,
            updateDetails = updateDetails,
            updateChapters = true,
            fetchWindow = fetchWindow,
        )
            .getOrThrow()

        return if (update.manga.favorite) update.newChapters else emptyList()
    }

    // SY -->
    /**
     * filter all follows from Mangadex and only add reading or rereading manga to library
     */
    private suspend fun syncFollows() = coroutineScope {
        val preferences = sourcePreferences
        var count = 0
        val mangaDex = MdUtil.getEnabledMangaDex(preferences, sourceManager = sourceManager)
            ?: return@coroutineScope
        val syncFollowStatusInts = preferences.mangadexSyncToLibraryIndexes.get().map { it.toInt() }

        val size: Int
        mangaDex.fetchAllFollows()
            .filter { (_, metadata) ->
                syncFollowStatusInts.contains(metadata.followStatus)
            }
            .also { size = it.size }
            .forEach { (networkManga, metadata) ->
                ensureActive()

                count++
                notifier.showProgressNotification(
                    listOf(Manga.create().copy(ogTitle = networkManga.title)),
                    count,
                    size,
                )

                var dbManga = getManga.await(networkManga.url, mangaDex.id)

                // KMK -->
                // The follows list already carries each entry's cover. UpdateMangaFromRemote doesn't fetch
                // details here, so it only writes back the local manga: the cover has to be put on it first.
                val remoteThumbnailUrl = networkManga.thumbnail_url?.takeIf { it.isNotEmpty() }

                // Only new entries and entries whose cover URL changes get their cover refreshed (cached cover
                // dropped + coverLastModified bumped). Otherwise every sync would re-download every cover.
                var refreshCover = false
                // KMK <--

                if (dbManga == null) {
                    dbManga = networkToLocalManga(
                        Manga.create().copy(
                            url = networkManga.url,
                            ogTitle = networkManga.title,
                            // KMK -->
                            ogThumbnailUrl = remoteThumbnailUrl,
                            // KMK <--
                            source = mangaDex.id,
                            favorite = true,
                            dateAdded = Clock.System.now(),
                        ),
                    )
                    // KMK -->
                    refreshCover = true
                    // KMK <--
                } else if (!dbManga.favorite) {
                    updateManga.awaitUpdateFavorite(dbManga.id, true)
                }

                // KMK -->
                // Only fill a missing cover. An existing one comes from the details parser, which applies the
                // cover-quality and first-volume-cover preferences that the follows list doesn't.
                if (remoteThumbnailUrl != null && dbManga.ogThumbnailUrl.isNullOrBlank()) {
                    val shownThumbnailUrl = dbManga.thumbnailUrl
                    dbManga = dbManga.copy(ogThumbnailUrl = remoteThumbnailUrl)
                    // A custom thumbnail URL still wins over the filled one: its cached cover stays valid.
                    if (dbManga.thumbnailUrl != shownThumbnailUrl) refreshCover = true
                }
                // KMK <--

                updateMangaFromRemote(
                    manga = dbManga,
                    // KMK -->
                    // manualFetch makes UpdateMangaFromRemote refresh the cover even when its URL is unchanged,
                    // and makes SyncChaptersWithSource recalculate the fetch interval (only if it has chapters).
                    manualFetch = refreshCover,
                )
                    .onSuccess {
                        // Without manualFetch, still recalculate the fetch interval as manualFetch would.
                        if (!refreshCover) {
                            // Like UpdateMangaFromRemote, don't let one entry's failure stop the rest of the sync.
                            try {
                                // Not for an entry with no chapters (new follows, follows never updated): the
                                // interval would be a guess, and its nextUpdate could make the "outside release
                                // period" restriction skip it in the next library update, which fetches its
                                // chapters. Checked right before recalculating, with a query that throws on failure
                                // instead of returning an empty list.
                                if (chapterRepository.getChapterByMangaId(dbManga.id).isNotEmpty()) {
                                    updateManga.awaitUpdateFetchInterval(dbManga)
                                }
                            } catch (e: Exception) {
                                // KUN -->
                                currentCoroutineContext().ensureActive()
                                // KUN <--
                                logcat(LogPriority.ERROR, e)
                            }
                        }
                    }
                // KMK <--

                // KUN -->
                // Only the follow status is folded in: the details update above already stored the parsed
                // tags, titles and ids. Writing an unchanged memo would stamp last_modified_at and make
                // SyncYomi re-upload every followed entry on every follows sync.
                val storedMemo = getManga.await(dbManga.id)?.memo ?: dbManga.memo
                val memoWithFollowStatus = storedMemo.withFollowStatus(metadata.followStatus)
                if (memoWithFollowStatus != storedMemo) {
                    mangaRepository.update(
                        MangaUpdate(dbManga.id) {
                            memo = memoWithFollowStatus
                        },
                    )
                }
                // KUN <--
            }

        notifier.cancelProgressNotification()
    }

    /**
     * Method that updates the all mangas which are not tracked as "reading" on mangadex
     */
    private suspend fun pushFavorites() = coroutineScope {
        var count = 0
        val listManga = getFavorites.await().filter { it.source in mangaDexSourceIds }

        // filter all follows from Mangadex and only add reading or rereading manga to library
        if (mdList.isLoggedIn) {
            listManga.forEach { manga ->
                ensureActive()

                count++
                notifier.showProgressNotification(listOf(manga), count, listManga.size)

                // Get this manga's trackers from the database
                val dbTracks = getTracks.await(manga.id)

                // find the mdlist entry if its unfollowed the follow it
                var tracker = dbTracks.firstOrNull { it.trackerId == TrackerManager.MDLIST }
                    ?: mdList.createInitialTracker(manga).toDomainTrack(idRequired = false)

                if (tracker?.status == FollowStatus.UNFOLLOWED.long) {
                    tracker = tracker.copy(
                        status = FollowStatus.READING.long,
                    )
                    val updatedTrack = mdList.update(tracker.toDbTrack())
                    upsertTrack.await(updatedTrack.toDomainTrack(false)!!)
                }
            }
        }

        notifier.cancelProgressNotification()
    }
    // SY <--

    private suspend fun withUpdateNotification(
        updatingManga: CopyOnWriteArrayList<Manga>,
        completed: AtomicInt,
        manga: Manga,
        block: suspend () -> Unit,
    ) = coroutineScope {
        ensureActive()

        updatingManga.add(manga)
        notifier.showProgressNotification(
            updatingManga,
            completed.load(),
            mangaToUpdate.size,
        )

        block()

        ensureActive()

        updatingManga.remove(manga)
        completed.incrementAndFetch()
        notifier.showProgressNotification(
            updatingManga,
            completed.load(),
            mangaToUpdate.size,
        )
    }

    // KMK -->
    private suspend fun clearErrorFromDB(mangaId: Long) {
        deleteLibraryUpdateErrors.deleteMangaError(mangaIds = listOf(mangaId))
    }

    private suspend fun writeErrorToDB(error: Pair<Manga, String?>) {
        val errorMessage = error.second ?: context.stringResource(MR.strings.unknown_error)
        val errorMessageId = insertLibraryUpdateErrorMessages.insert(
            libraryUpdateErrorMessage = LibraryUpdateErrorMessage(-1L, errorMessage),
        )

        insertLibraryUpdateErrors.upsert(
            LibraryUpdateError(id = -1L, mangaId = error.first.id, messageId = errorMessageId),
        )
    }

    private suspend fun writeErrorsToDB(errors: List<Pair<Manga, String?>>) {
        val libraryErrors = errors.groupBy({ it.second }, { it.first })
        val errorMessages = insertLibraryUpdateErrorMessages.insertAll(
            libraryUpdateErrorMessages = libraryErrors.keys.map { errorMessage ->
                LibraryUpdateErrorMessage(-1L, errorMessage.orEmpty())
            },
        )
        val errorList = mutableListOf<LibraryUpdateError>()
        errorMessages.forEach {
            libraryErrors[it.second]?.forEach { manga ->
                errorList.add(LibraryUpdateError(id = -1L, mangaId = manga.id, messageId = it.first))
            }
        }
        insertLibraryUpdateErrors.insertAll(errorList)
    }
    // KMK <--

    /**
     * Defines what should be updated within a service execution.
     */
    enum class Target {
        CHAPTERS, // Manga chapters

        // SY -->
        SYNC_FOLLOWS, // MangaDex specific, pull mangadex manga in reading, rereading

        PUSH_FAVORITES, // MangaDex specific, push mangadex manga to mangadex
        // SY <--
    }

    companion object {
        private const val TAG = "LibraryUpdate"
        private const val WORK_NAME_AUTO = "LibraryUpdate-auto"
        private const val WORK_NAME_MANUAL = "LibraryUpdate-manual"

        private const val ERROR_LOG_HELP_URL = "https://komikku-app.github.io/docs/guides/troubleshooting/"

        /**
         * Key for category to update.
         */
        private const val KEY_CATEGORY = "category"

        /**
         * Key that defines what should be updated.
         */
        private const val KEY_TARGET = "target"

        // SY -->
        /**
         * Key for group to update.
         */
        const val KEY_GROUP = "group"
        const val KEY_GROUP_EXTRA = "group_extra"
        // SY <--

        // KMK -->
        /**
         * Key for specific manga IDs to update.
         */
        private const val KEY_MANGA_IDS = "manga_ids"
        // KMK <--

        fun setupTask(
            context: Context,
            prefInterval: Int? = null,
        ) {
            val preferences = context.appGraph.libraryPreferences
            val interval = prefInterval ?: preferences.autoUpdateInterval.get()
            if (interval > 0) {
                val restrictions = preferences.autoUpdateDeviceRestrictions.get()
                val networkType = if (DEVICE_NETWORK_NOT_METERED in restrictions) {
                    NetworkType.UNMETERED
                } else {
                    NetworkType.CONNECTED
                }
                val networkRequest = NetworkRequest.Builder().apply {
                    removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    if (DEVICE_ONLY_ON_WIFI in restrictions) {
                        addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    }
                    if (DEVICE_NETWORK_NOT_METERED in restrictions) {
                        addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    }
                }
                    .build()
                val constraints = Constraints.Builder()
                    // 'networkRequest' only applies to Android 9+, otherwise 'networkType' is used
                    .setRequiredNetworkRequest(networkRequest, networkType)
                    .setRequiresCharging(DEVICE_CHARGING in restrictions)
                    .setRequiresBatteryNotLow(true)
                    .build()

                val request = PeriodicWorkRequestBuilder<LibraryUpdateWorker>(
                    interval.toLong(),
                    TimeUnit.HOURS,
                    10,
                    TimeUnit.MINUTES,
                )
                    .addTag(TAG)
                    .addTag(WORK_NAME_AUTO)
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES)
                    .build()

                context.workManager.enqueueUniquePeriodicWork(
                    WORK_NAME_AUTO,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request,
                )
            } else {
                context.workManager.cancelUniqueWork(WORK_NAME_AUTO)
            }
        }

        suspend fun startNow(
            context: Context,
            category: Category? = null,
            target: Target = Target.CHAPTERS,
            // SY -->
            group: Int = LibraryGroup.BY_DEFAULT,
            groupExtra: String? = null,
            // SY <--
            // KMK -->
            mangaIds: List<Long>? = null,
            // KMK <--
        ): Boolean {
            val workManager = context.workManager
            // Check if the LibraryUpdateWorker is already running
            if (workManager.isRunning(TAG)) {
                // Already running either as a scheduled or manual job
                return false
            }

            val inputData = workDataOf(
                KEY_CATEGORY to category?.id,
                KEY_TARGET to target.name,
                // SY -->
                KEY_GROUP to group,
                KEY_GROUP_EXTRA to groupExtra,
                // SY <--
                // KMK -->
                KEY_MANGA_IDS to mangaIds?.toLongArray(),
                // KMK <--
            )

            val syncPreferences: SyncPreferences = context.appGraph.syncPreferences

            // Always sync the data before library update if syncing is enabled.
            if (syncPreferences.isSyncEnabled()) {
                // Check if SyncDataJob is already running
                if (SyncDataJob.isRunning(workManager)) {
                    // SyncDataJob is already running
                    return false
                }

                // Define the SyncDataJob
                val syncDataJob = OneTimeWorkRequestBuilder<SyncDataJob>()
                    .addTag(SyncDataJob.TAG_MANUAL)
                    .build()

                // Chain SyncDataJob to run before LibraryUpdateWorker
                val libraryUpdateJob = OneTimeWorkRequestBuilder<LibraryUpdateWorker>()
                    .addTag(TAG)
                    .addTag(WORK_NAME_MANUAL)
                    .setInputData(inputData)
                    .build()

                workManager.beginUniqueWork(WORK_NAME_MANUAL, ExistingWorkPolicy.KEEP, syncDataJob)
                    .then(libraryUpdateJob)
                    .enqueue()
            } else {
                val request = OneTimeWorkRequestBuilder<LibraryUpdateWorker>()
                    .addTag(TAG)
                    .addTag(WORK_NAME_MANUAL)
                    .setInputData(inputData)
                    .build()

                workManager.enqueueUniqueWork(WORK_NAME_MANUAL, ExistingWorkPolicy.KEEP, request)
            }

            return true
        }

        suspend fun stop(context: Context) {
            val workManager = context.workManager
            val workQuery = WorkQuery.Builder.fromTags(listOf(TAG))
                .addStates(listOf(WorkInfo.State.RUNNING))
                .build()
            workManager.getWorkInfosFlow(workQuery).first()
                // Should only return one work but just in case
                .forEach {
                    workManager.cancelWorkById(it.id)
                    // KMK -->
                    val libraryUpdateStatus: LibraryUpdateStatus = context.appGraph.libraryUpdateStatus
                    runBlocking { libraryUpdateStatus.stop() }
                    // KMK <--

                    // Re-enqueue cancelled scheduled work
                    if (it.tags.contains(WORK_NAME_AUTO)) {
                        setupTask(context)
                    }
                }
        }

        // KMK -->
        /**
         * Returns true if a periodic job is currently scheduled.
         * @param context The application context.
         * @return True if a periodic job is scheduled, false otherwise.
         * @throws Exception If there is an error retrieving the work info.
         */
        suspend fun isPeriodicUpdateScheduled(context: Context): Boolean {
            return WorkerUtil.isPeriodicJobScheduled(context, WORK_NAME_AUTO)
        }
        // KMK <--
    }
}

// KUN -->
/**
 * Whether a library-update failure means this worker was actually cancelled (treated as success)
 * instead of an error. A CancellationException an extension throws while the worker is still active
 * is an error, not cancellation.
 */
internal fun isLibraryUpdateCancellation(e: Throwable, isActive: Boolean): Boolean =
    e is CancellationException && !isActive

/**
 * Folds only MangaDex's `followStatus` into the stored SY metadata. The follows list builds a bare
 * [exh.metadata.metadata.MangaDexSearchMetadata] whose serialization also carries empty tags/titles
 * and version 0, so folding that whole object would drop the metadata the details parse just stored.
 */
internal fun JsonObject.withFollowStatus(followStatus: Int?): JsonObject {
    if (followStatus == null) return this
    val current = syMetadata()?.json
    if (current?.get("followStatus") == JsonPrimitive(followStatus)) return this
    val merged = JsonObject((current ?: JsonObject(emptyMap())) + ("followStatus" to JsonPrimitive(followStatus)))
    return withSyMetadata(merged)
}
// KUN <--
