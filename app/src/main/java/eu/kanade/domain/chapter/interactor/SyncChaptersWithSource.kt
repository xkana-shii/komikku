package eu.kanade.domain.chapter.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.chapter.model.copyFromSChapter
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.GetIncludedLanguages
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.sync.LiveTombstoneKey
import eu.kanade.tachiyomi.data.sync.PendingChapterDeletion
import eu.kanade.tachiyomi.data.sync.chapterTombstoneKey
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.source.isEhBasedManga
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import tachiyomi.data.chapter.ChapterSanitizer
import tachiyomi.domain.chapter.interactor.ShouldUpdateDbChapter
import tachiyomi.domain.chapter.model.BookmarkColor
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterRemoteUpdate
import tachiyomi.domain.chapter.model.ContentAccess
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.source.local.isLocal
import java.util.TreeSet
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

@Inject
class SyncChaptersWithSource(
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
    private val chapterRepository: ChapterRepository,
    private val shouldUpdateDbChapter: ShouldUpdateDbChapter,
    private val updateManga: UpdateManga,
    private val getExcludedScanlators: GetExcludedScanlators,
    private val getIncludedLanguages: GetIncludedLanguages,
    private val libraryPreferences: LibraryPreferences,
    // SY -->
    private val syncPreferences: SyncPreferences,
    private val mangaMergeRepository: MangaMergeRepository,
    private val upsertHistory: UpsertHistory,
    // SY <--
    // KNS -->
    private val downloadPreferences: DownloadPreferences,
    // KNS <--
) {

    /**
     * Method to synchronize db chapters with source ones
     *
     * @param rawSourceChapters the chapters from the source.
     * @param manga the manga the chapters belong to.
     * @param source the source the manga belongs to.
     * @return Newly added chapters, and chapters that became free to read
     */
    suspend fun await(
        rawSourceChapters: List<SChapter>,
        manga: Manga,
        source: Source,
        manualFetch: Boolean = false,
        fetchWindow: ClosedRange<LocalDate>? = null,
    ): List<Chapter> {
        if (rawSourceChapters.isEmpty() && !source.isLocal()) {
            throw NoChaptersException()
        }

        val timeZone = TimeZoneContext.System.currentTimeZone()
        val now = Clock.System.now().toLocalDateTime(timeZone)
        val nowInstant = now.toInstant(timeZone)

        val sourceChapters = rawSourceChapters
            .distinctBy { it.url }
            .mapIndexed { i, sChapter ->
                Chapter.create()
                    .copyFromSChapter(sChapter)
                    .copy(name = with(ChapterSanitizer) { sChapter.name.sanitize(manga.title) })
                    .copy(
                        mangaId = manga.id,
                        sourceOrder = i.toLong(),
                        language = sChapter.language?.ifEmpty { null }?.lowercase() ?: manga.language,
                    )
            }

        val dbChapters = chapterRepository.getChapterByMangaId(manga.id)
        val dbChaptersByUrl = dbChapters.associateBy { it.url }

        val newChapters = mutableListOf<Chapter>()
        val updatedChapters = mutableListOf<ChapterRemoteUpdate>()
        val unlockedChapters = mutableListOf<Chapter>()
        val sourceUrls = mutableSetOf<String>()

        // Used to not set upload date of older chapters
        // to a higher value than newer chapters
        var maxSeenUploadDate: Instant? = null

        // Update metadata from source if necessary.
        val preparedChapters = if (source is HttpSource) {
            val sManga = manga.toSManga()
            sourceChapters.map { chapter ->
                val sChapter = chapter.toSChapter()
                @Suppress("DEPRECATION")
                source.prepareNewChapter(sChapter, sManga)
                chapter.copyFromSChapter(sChapter)
            }
        } else {
            sourceChapters
        }

        // Recognize chapter numbers, from the whole list since names alone don't always tell.
        val recognizedChapters = preparedChapters
            .zip(ChapterRecognition.parseChapterNumbers(manga.title, preparedChapters)) { chapter, numbering ->
                // Only "nan" is recognized; a null number or volume stays unnumbered
                chapter.copy(
                    volume = chapter.volume?.let { numbering.volume },
                    number = chapter.number?.let { numbering.chapter },
                )
            }

        // KNS -->
        val triggerChapterRename = downloadPreferences.triggerChapterRename.get()
        // KNS <--

        for (chapter in recognizedChapters) {
            if (!sourceUrls.add(chapter.url)) continue

            val dbChapter = dbChaptersByUrl[chapter.url]

            if (dbChapter == null) {
                val toAddChapter = if (chapter.dateUpload == null) {
                    chapter.copy(dateUpload = maxSeenUploadDate ?: nowInstant)
                } else {
                    maxSeenUploadDate = listOfNotNull(maxSeenUploadDate, chapter.dateUpload).maxOrNull()
                    chapter
                }
                newChapters.add(toAddChapter)
            } else {
                if (shouldUpdateDbChapter.await(dbChapter, chapter)) {
                    // KNS --> only with "Trigger chapter rename" (on by default)
                    val shouldRenameChapter = triggerChapterRename &&
                        // KNS <--
                        downloadProvider.isChapterDirNameChanged(dbChapter, chapter) &&
                        downloadManager.isChapterDownloaded(
                            dbChapter.name,
                            dbChapter.scanlator,
                            dbChapter.url,
                            // SY -->
                            // manga.title,
                            manga.ogTitle,
                            // SY <--
                            manga.source,
                        )

                    if (shouldRenameChapter) {
                        downloadManager.renameChapter(source, manga, dbChapter, chapter)
                    }

                    // A scheduled chapter whose time passed counts once the source marks it free
                    val wasLocked = dbChapter.contentAccess.let {
                        it is ContentAccess.Locked ||
                            it is ContentAccess.Scheduled
                    }
                    val isFree = chapter.contentAccess.let { it is ContentAccess.Open || it is ContentAccess.Unlocked }
                    val unlockedAt = nowInstant.takeIf { wasLocked && isFree }
                    if (unlockedAt != null) {
                        unlockedChapters.add(
                            dbChapter.copy(contentAccess = chapter.contentAccess, dateFetch = unlockedAt),
                        )
                    }

                    updatedChapters.add(
                        ChapterRemoteUpdate(
                            id = dbChapter.id,
                            name = chapter.name,
                            volume = chapter.volume,
                            number = chapter.number,
                            scanlators = chapter.scanlators,
                            language = chapter.language,
                            contentAccess = chapter.contentAccess,
                            note = chapter.note,
                            thumbnail = chapter.thumbnail,
                            stats = chapter.stats,
                            hasMusic = chapter.hasMusic,
                            sourceOrder = chapter.sourceOrder,
                            dateUpload = chapter.dateUpload,
                            memo = chapter.memo,
                            dateFetch = unlockedAt,
                        ),
                    )
                }
            }
        }

        val removedChapters = dbChapters.filterNot { it.url in sourceUrls }

        // The source no longer lists these, so their queued downloads could only fail
        removedChapters.mapNotNull { downloadManager.getQueuedDownloadOrNull(it.id) }
            .takeIf { it.isNotEmpty() }
            ?.let { downloadManager.cancelQueuedDownloads(it) }

        // Return if there's nothing to add, delete, or update to avoid unnecessary db transactions.
        if (newChapters.isEmpty() && removedChapters.isEmpty() && updatedChapters.isEmpty()) {
            val isNextUpdateBeforeWindow = fetchWindow != null &&
                manga.nextUpdate.let { it == null || it < fetchWindow.start }
            if (manualFetch || manga.fetchInterval == 0 || isNextUpdateBeforeWindow) {
                updateManga.awaitUpdateFetchInterval(
                    manga,
                    timeZone,
                    now,
                    fetchWindow,
                )
            }
            return emptyList()
        }

        val changedOrDuplicateReadUrls = mutableSetOf<String>()

        val deletedChapterNumbers = TreeSet<Double>()
        val deletedReadChapterNumbers = TreeSet<Double>()
        val deletedBookmarkedChapterNumbers = TreeSet<Double>()

        val readChapterNumbers = dbChapters
            .asSequence()
            .filter { it.read && it.isRecognizedNumber }
            .map { it.chapterNumber }
            .toSet()

        removedChapters.forEach { chapter ->
            if (chapter.read) deletedReadChapterNumbers.add(chapter.chapterNumber)
            if (chapter.bookmark) deletedBookmarkedChapterNumbers.add(chapter.chapterNumber)
            deletedChapterNumbers.add(chapter.chapterNumber)
        }

        // KNS -->
        // A re-uploaded chapter takes over the bookmark color along with the bookmark.
        val deletedBookmarkColors = removedChapters
            .filter { it.bookmark && it.bookmarkColor != BookmarkColor.DEFAULT_ID }
            .associate { it.chapterNumber to it.bookmarkColor }
        // KNS <--

        val deletedChapterNumberDateFetchMap = removedChapters.sortedByDescending { it.dateFetch }
            .associate { it.chapterNumber to it.dateFetch }

        val markDuplicateAsRead = libraryPreferences.markDuplicateReadChapterAsRead.get()
            .contains(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_NEW)

        // Date fetch is set in such a way that the upper ones will have bigger value than the lower ones
        // Sources MUST return the chapters from most to less recent, which is common.
        var itemCount = newChapters.size
        val toAdd = newChapters.map { toAddItem ->
            var chapter = toAddItem.copy(dateFetch = nowInstant + (itemCount--).milliseconds)

            if (chapter.chapterNumber in readChapterNumbers && markDuplicateAsRead) {
                changedOrDuplicateReadUrls.add(chapter.url)
                chapter = chapter.copy(read = true)
            }

            if (!chapter.isRecognizedNumber || chapter.chapterNumber !in deletedChapterNumbers) return@map chapter

            chapter = chapter.copy(
                read = chapter.chapterNumber in deletedReadChapterNumbers,
                bookmark = chapter.chapterNumber in deletedBookmarkedChapterNumbers,
                // KNS -->
                bookmarkColor = deletedBookmarkColors[chapter.chapterNumber] ?: BookmarkColor.DEFAULT_ID,
                // KNS <--
            )

            // Try to use the fetch date of the original entry to not pollute 'Updates' tab
            deletedChapterNumberDateFetchMap[chapter.chapterNumber]?.let {
                chapter = chapter.copy(dateFetch = it)
            }

            changedOrDuplicateReadUrls.add(chapter.url)

            chapter
        }

        // SY --> (carry read state over from another entry's read chapter)
        val mergeReadStates = mangaMergeRepository.getMergeSettingsByEntry(manga.id)
            ?.takeIf { it.copyReadState }
            ?.let { settings ->
                mangaMergeRepository.getMergeReadStates(settings.mangaId).associateBy { it.chapterNumber }
            }
            .orEmpty()
        val inheritedReadUrls = mutableSetOf<String>()
        var chaptersToAdd = toAdd.map { chapter ->
            if (chapter.read || !chapter.isRecognizedNumber || chapter.chapterNumber !in mergeReadStates) {
                chapter
            } else {
                inheritedReadUrls.add(chapter.url)
                changedOrDuplicateReadUrls.add(chapter.url)
                chapter.copy(read = true)
            }
        }
        // SY <--

        // --> EXH (carry over reading progress)
        val toAddWithProgress = if (manga.isEhBasedManga()) {
            val hasNewChapters = chaptersToAdd.any { it.url !in changedOrDuplicateReadUrls }
            val max = dbChapters.maxOfOrNull { it.lastPageRead }
            if (hasNewChapters && max != null && max > 0) {
                chaptersToAdd.map {
                    if (it.url !in changedOrDuplicateReadUrls) {
                        it.copy(lastPageRead = max)
                    } else {
                        it
                    }
                }
            } else {
                chaptersToAdd
            }
        } else {
            chaptersToAdd
        }
        // <-- EXH

        // SY -->
        val tombstoneKey = { chapter: Chapter -> chapterTombstoneKey(manga.source, manga.url, chapter.url) }
        // KUN -->
        // A chapter the source dropped must be tombstoned on the server; one it re-added must not.
        // The row's own modification time rides along so a peer can tell whether its copy is newer,
        // and legacy Hitomi rows queue both their raw key and canonical alias.
        //
        // The tombstone is queued before the delete so the removed row's own time is still known.
        // That ordering is safe against the per-sync live-row sweep: the sweep only cancels a
        // tombstone the live row is strictly newer than, and a snapshot taken before the delete
        // carries the same time the tombstone does, so it leaves the fresh tombstone queued.
        syncPreferences.rememberDeletedChapters(
            removedChapters.map { chapter ->
                PendingChapterDeletion(tombstoneKey(chapter), chapter.lastModifiedAt.takeIf { it > 0 })
            },
        )
        // KUN <--
        // SY <--
        val added = chapterRepository.updateFromRemote(
            removedIds = removedChapters.map { it.id },
            added = toAddWithProgress,
            updated = updatedChapters,
        )
        // SY -->
        // KUN -->
        // A re-added local row cancels both its raw and canonical pending aliases, but only a
        // tombstone the row is strictly newer than: a deletion queued concurrently with this update
        // carries the row's own (now equal) time and must not be lost. The rows are read back after
        // the commit so the comparison uses the database's `last_modified_at`, which the insert
        // query stamps and the returned copy does not carry.
        if (added.isNotEmpty()) {
            val addedIds = added.mapTo(HashSet()) { it.id }
            val liveAddedRows = chapterRepository.getChapterByMangaId(manga.id)
                .filter { it.id in addedIds }
            syncPreferences.cancelDeletedChaptersForNewerRows(
                liveAddedRows.map { LiveTombstoneKey(tombstoneKey(it), it.lastModifiedAt) },
            )
        }
        // KUN <--
        if (inheritedReadUrls.isNotEmpty()) {
            val inheritedHistory = added.mapNotNull { chapter ->
                if (chapter.url in inheritedReadUrls) {
                    mergeReadStates[chapter.chapterNumber]?.readAt?.let { readAt ->
                        HistoryUpdate(
                            chapterId = chapter.id,
                            readAt = readAt,
                            sessionReadDuration = 0,
                        )
                    }
                } else {
                    null
                }
            }
            if (inheritedHistory.isNotEmpty()) {
                upsertHistory.awaitAll(inheritedHistory)
            }
        }
        // SY <--
        val excludedScanlators = getExcludedScanlators.await(manga.id).toHashSet()
        val includedLanguages = getIncludedLanguages.await(manga.id)
        fun Chapter.isExcluded(): Boolean {
            val scanlatorExcluded = scanlators.isNotEmpty() && scanlators.all { it in excludedScanlators }
            val languageExcluded = language != null && includedLanguages.isNotEmpty() && language !in includedLanguages
            return scanlatorExcluded || languageExcluded
        }

        // A first fetch lists the back catalogue, and chapters coming back under a deleted number were out already
        val foundRelease = dbChapters.isNotEmpty() &&
            toAdd.any { chapter ->
                !chapter.isExcluded() &&
                    !(chapter.isRecognizedNumber && chapter.chapterNumber in deletedChapterNumbers)
            }

        // Set this manga as updated since chapters were changed
        // Note that last_update actually represents last time the chapter list changed at all
        updateManga.awaitUpdateFetchIntervalAndLastUpdate(manga, timeZone, now, fetchWindow, foundRelease)

        val releasedChapters = added.filterNot { it.url in changedOrDuplicateReadUrls || it.isExcluded() }
        return releasedChapters + unlockedChapters.filterNot { it.read || it.isExcluded() }
    }
}
